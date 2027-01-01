package dev.talkkit

import android.content.res.AssetManager
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

private fun now() = SystemClock.elapsedRealtime()

/** What is running right now, and how long each stage of the last turn took (ms). */
data class Progress(
    val state: State = State.IDLE,
    val level: Float = 0f,
    val heardMs: Int = 0,
    val sttMs: Long? = null,
    val firstTokenMs: Long? = null,
    val pieces: Int = 0,
    val llmMs: Long? = null,
    val ttsMs: Long? = null,
    val spoken: Int = 0,
    val queued: Int = 0,
    val totalMs: Long? = null,
    val ttsStep: String = "",
) {
    enum class State { IDLE, LISTENING, TRANSCRIBING, THINKING, SPEAKING }
}

/**
 * Mic -> voice activity detection -> STT -> LLM -> TTS -> speaker.
 * The microphone is ignored while a reply is produced, so the phone does not answer itself.
 * Call everything from the main thread.
 */
class Conversation(
    assets: AssetManager,
    private val stt: SttEngine,
    private val llm: LlmEngine?,
    private val tts: TtsEngine,
    private val onProgress: (Progress) -> Unit,
    private val onLine: (who: String, text: String, final: Boolean) -> Unit,
    private val onTurn: (String) -> Unit,
    private val onError: (Throwable) -> Unit,
) {
    // A turn is at most 10 s: the window of the SenseVoice context binary.
    private val vad = Vad(
        assets,
        VadModelConfig(SileroVadModelConfig("silero_vad.onnx", 0.5f, 0.6f, 0.25f, 512, 9f), sampleRate = 16000),
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val mic = Mic()
    private val player = Player()
    private var turn: Job? = null
    private var progress = Progress()
    var listening = false
        private set

    private fun update(change: Progress.() -> Progress) {
        progress = progress.change()
        onProgress(progress)
    }

    fun start() {
        if (listening) return
        var buffer = FloatArray(0)
        var speaking = 0
        var frames = 0
        vad.reset()
        mic.start { frame ->
            // The mic thread owns the detector.
            if (turn?.isActive == true) {
                buffer = FloatArray(0)
                if (speaking >= 0) {
                    vad.reset()
                    vad.clear()
                    speaking = -1
                }
                return@start
            }
            if (speaking < 0) speaking = 0
            buffer += frame
            while (buffer.size >= 512) {
                vad.acceptWaveform(buffer.copyOfRange(0, 512))
                buffer = buffer.copyOfRange(512, buffer.size)
            }
            speaking = if (vad.isSpeechDetected()) speaking + frame.size else 0
            var peak = 0f
            for (s in frame) peak = maxOf(peak, kotlin.math.abs(s))
            val segment = if (vad.empty()) null else vad.front().samples.also { vad.pop() }
            if (segment != null || ++frames % 3 == 0) {
                val heard = speaking / 16
                scope.launch {
                    if (turn?.isActive == true || !listening) return@launch
                    update { copy(level = peak, heardMs = heard) }
                    if (segment != null) answer(segment)
                }
            }
        }
        listening = true
        update { Progress(Progress.State.LISTENING) }
    }

    fun stop() {
        listening = false
        mic.stop()
        interrupt()
        update { copy(state = Progress.State.IDLE, level = 0f, heardMs = 0) }
    }

    /** Stops the reply that is being produced or spoken. */
    fun interrupt() {
        llm?.cancel()
        player.stop()
        turn?.cancel()
    }

    private fun answer(samples: FloatArray) {
        val ended = now()
        turn = scope.launch {
            try {
                update { Progress(Progress.State.TRANSCRIBING, heardMs = samples.size / 16) }
                val text = withContext(Dispatchers.Default) { stt.transcribe(samples) }
                update { copy(sttMs = now() - ended) }
                if (text.none { it.isLetterOrDigit() }) return@launch
                onLine("나", text, true)
                respond(text, ended)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onError(e)
            } finally {
                if (listening) update { copy(state = Progress.State.LISTENING) }
                else update { copy(state = Progress.State.IDLE) }
            }
        }
    }

    /** A typed message, answered like a spoken one. */
    fun send(text: String) {
        interrupt()
        onLine("나", text, true)
        turn = scope.launch {
            try {
                update { Progress() }
                respond(text, now())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onError(e)
            } finally {
                update { copy(state = if (listening) Progress.State.LISTENING else Progress.State.IDLE) }
            }
        }
    }

    private suspend fun respond(text: String, ended: Long) = coroutineScope {
        val queue = Channel<String>(Channel.UNLIMITED)
        // Synthesis runs ahead of playback, so a slow voice leaves shorter gaps between sentences.
        val ready = Channel<Speech>(2)
        tts.onStep = { step -> scope.launch { update { copy(ttsStep = step) } } }
        launch {
            for (piece in queue) {
                val before = now()
                val speech = tts.synthesize(piece)
                if (progress.ttsMs == null) update { copy(ttsMs = now() - before) }
                ready.send(speech)
            }
            ready.close()
            update { copy(ttsStep = "") }
        }
        val speaker = launch {
            for (speech in ready) {
                if (progress.totalMs == null) update { copy(totalMs = now() - ended) }
                update { copy(state = Progress.State.SPEAKING) }
                player.play(speech)
                update { copy(spoken = spoken + 1) }
            }
        }
        val chunker = Chunker { piece ->
            queue.trySend(piece)
            scope.launch { update { copy(queued = queued + 1) } }
        }
        val reply = StringBuilder()
        val started = now()
        update { copy(state = Progress.State.THINKING) }
        if (llm == null) {
            reply.append(text)
            chunker.push(text)
        } else {
            llm.reply(text) { piece ->
                // Called off the main thread, in order.
                reply.append(piece)
                chunker.push(piece)
                val sofar = reply.toString()
                scope.launch {
                    update { copy(pieces = pieces + 1, firstTokenMs = firstTokenMs ?: (now() - started)) }
                    onLine("상대", sofar, false)
                }
            }
        }
        chunker.flush()
        queue.close()
        update { copy(llmMs = now() - started) }
        onLine("상대", reply.toString(), true)
        speaker.join()
        onTurn(
            "나: $text\n상대: $reply\n" +
                "STT ${progress.sttMs ?: "-"}ms · 첫 조각 ${progress.firstTokenMs ?: "-"}ms · " +
                "생성 ${progress.llmMs}ms/${progress.pieces}조각 · TTS ${progress.ttsMs ?: "-"}ms · 말끝→소리 ${progress.totalMs ?: "-"}ms",
        )
    }

    fun close() {
        stop()
        scope.cancel()
        vad.release()
    }
}
