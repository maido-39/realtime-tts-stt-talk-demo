package dev.talkkit

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * Speaks Japanese in the voice of a preset (Irodori-TTS v5, 4 steps, through speech.cpp). The first load
 * times the GPU and the CPU with each decoder and keeps the best-sounding one that keeps up with playback.
 */
class IrodoriTts(
    private val modelDir: File,
    private val presets: VoicePresets,
    private var preset: VoicePresets.Preset,
) : TtsEngine {
    private var model = 0L
    private var setting = VoiceSetting("cpu", DECODERS.last())
    private var speed = 0.0
    override var backend = "Irodori v5"
        private set
    override var onStep: (String) -> Unit = {}

    private val file get() = File(modelDir, Models.irodori[0].name)
    private val choice get() = File(modelDir, "setting.txt")
    /** Present while the GPU is being tried: if the app died there, it is not tried again. */
    private val trying get() = File(modelDir, "gpu.trying")
    private val threads = Runtime.getRuntime().availableProcessors().let { maxOf(minOf(it, 4), it * 5 / 8) }

    override suspend fun load() = runInterruptible(Dispatchers.Default) {
        val saved = runCatching { choice.readLines() }.getOrNull()
        prepareVoice(preset)
        if (saved != null && saved.size == 3) {
            setting = VoiceSetting(saved[0], saved[1])
            speed = saved[2].toDouble()
            onStep("음성 모델 올리는 중 (${setting.label})")
            guarded(setting.device) { open(setting.device) }
        } else {
            measure()
        }
        backend = "Irodori v5 %s · %.2f배".format(Locale.ROOT, setting.label, speed)
    }

    private fun <T> guarded(device: String, work: () -> T): T {
        if (device == "cpu") return work()
        trying.createNewFile()
        // A caught failure removes the mark too; only a crash leaves it behind.
        return try { work() } finally { trying.delete() }
    }

    private fun measure() {
        val gpu = SpeechCpp.gpu().takeUnless { trying.exists() }
        var loaded: String? = null
        val (chosen, all) = tune(listOfNotNull(gpu, "cpu")) { candidate ->
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            try {
                guarded(candidate.device) {
                    if (loaded != candidate.device) {
                        onStep("속도 측정: ${candidate.label} 모델 올리는 중")
                        loaded = null
                        open(candidate.device)
                        loaded = candidate.device
                    }
                    onStep("속도 측정: ${candidate.label}")
                    speak("はい。", candidate) // the first run of a decoder also prepares it
                    val began = System.nanoTime()
                    val samples = speak(MEASURED_TEXT, candidate)
                    val rate = samples.size / RATE.toDouble() / ((System.nanoTime() - began) / 1e9)
                    onStep("속도 측정: %s %.2f배".format(Locale.ROOT, candidate.label, rate))
                    rate
                }
            } catch (e: RuntimeException) {
                onStep("${candidate.label} 실패: ${e.message}")
                null
            }
        }
        setting = chosen.setting
        speed = chosen.speed
        if (loaded != setting.device) open(setting.device)
        choice.writeText("${setting.device}\n${setting.decoder}\n$speed")
        report = all.joinToString(", ") { "%s %.2f배".format(Locale.ROOT, it.setting.label, it.speed) }
    }

    /** What was timed, when it was. */
    var report: String? = null
        private set

    /** Forgets the chosen setting, so that the next load times them again. */
    fun remeasure() {
        choice.delete()
        trying.delete()
    }

    private fun open(device: String) {
        close()
        model = SpeechCpp.load(file.path.toByteArray(), device.toByteArray(), threads)
        SpeechCpp.addVoice(model, VOICE.toByteArray(), preset.voice.path.toByteArray())
    }

    /** Switches to another preset. */
    suspend fun use(next: VoicePresets.Preset) = runInterruptible(Dispatchers.Default) {
        prepareVoice(next)
        preset = next
        // A voice name cannot be taken twice, so the model is loaded afresh.
        onStep("음성 모델 다시 올리는 중")
        open(setting.device)
    }

    /** Analyses the kept parts of the files (30 s of them at most) once; the result stays with the preset. */
    private fun prepareVoice(preset: VoicePresets.Preset) {
        if (preset.voice.exists()) return
        onStep("레퍼런스 읽는 중")
        val limit = MAX_REFERENCE_SECONDS * RATE
        var audio = FloatArray(0)
        for (source in preset.files) {
            if (audio.size >= limit) break
            audio += applyKeep(decodeAudio(source, MAX_FILE_SECONDS), RATE, presets.keep(preset, source))
        }
        require(audio.any { it != 0f }) { "레퍼런스에 소리가 없습니다." }
        val wav = File(preset.dir, "reference.wav")
        val part = File(preset.dir, "voice.part")
        try {
            writeWav(wav, audio.copyOf(minOf(audio.size, limit)), RATE)
            onStep("목소리 분석 중")
            SpeechCpp.makeVoice(file.path.toByteArray(), wav.path.toByteArray(), part.path.toByteArray())
            check(part.renameTo(preset.voice)) { "목소리를 저장하지 못했습니다." }
        } finally {
            wav.delete()
            part.delete()
        }
    }

    private fun speak(text: String, with: VoiceSetting = setting): FloatArray =
        SpeechCpp.speak(model, text.toByteArray(), VOICE.toByteArray(), with.decoder.toByteArray(), SEED)

    override suspend fun synthesize(text: String): Speech = runInterruptible(Dispatchers.Default) {
        val began = System.nanoTime()
        val samples = speak(text)
        val seconds = (System.nanoTime() - began) / 1e9
        onStep("%.2f배".format(Locale.ROOT, samples.size / RATE.toDouble() / seconds))
        Speech(samples, RATE)
    }

    override fun close() {
        if (model != 0L) SpeechCpp.free(model)
        model = 0L
    }

    private companion object {
        const val VOICE = "preset"
        const val SEED = 1L
        const val MEASURED_TEXT = "こんにちは、今日はいい天気ですね。"
        /** Longest file that is read; only the kept 30 seconds are used. */
        const val MAX_FILE_SECONDS = 600
    }
}

internal fun writeWav(file: File, samples: FloatArray, rate: Int) {
    val out = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    out.put("RIFF".toByteArray()).putInt(36 + samples.size * 2).put("WAVEfmt ".toByteArray())
    out.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
    out.put("data".toByteArray()).putInt(samples.size * 2)
    for (s in samples) out.putShort((s.coerceIn(-1f, 1f) * 32767).toInt().toShort())
    file.writeBytes(out.array())
}
