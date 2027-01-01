package dev.talkkit.irodori

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.Random
import kotlin.math.expm1
import kotlin.math.roundToInt

/** The encoded reference voice: what the model is conditioned on instead of the audio. */
class Voice(val state: FloatArray, val tokens: Int, val seconds: Float) {
    fun save(file: File) = DataOutputStream(file.outputStream().buffered()).use { out ->
        out.writeInt(tokens)
        out.writeInt(state.size)
        out.writeFloat(seconds)
        val bytes = ByteBuffer.allocate(state.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asFloatBuffer().put(state)
        out.write(bytes.array())
    }

    companion object {
        fun load(file: File): Voice = DataInputStream(file.inputStream().buffered()).use { input ->
            val tokens = input.readInt()
            val size = input.readInt()
            val seconds = input.readFloat()
            val bytes = ByteArray(size * 4).also(input::readFully)
            val state = FloatArray(size)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(state)
            Voice(state, tokens, seconds)
        }
    }
}

private val env: OrtEnvironment get() = OrtEnvironment.getEnvironment()

/**
 * ONNX Runtime 1.17 reads model format (IR) up to 9. An export marked 10 that uses none of the new types
 * loads once the mark says 9: the version is the first field of the file (bytes 08 0A).
 */
fun lowerIrVersion(file: File) = RandomAccessFile(file, "rw").use {
    if (it.read() == 0x08 && it.read() == 0x0A) {
        it.seek(1)
        it.write(0x09)
    }
}

private fun open(file: File, threads: Int): OrtSession = OrtSession.SessionOptions().use { options ->
    lowerIrVersion(file)
    options.setIntraOpNumThreads(threads)
    env.createSession(file.path, options)
}

private fun floats(data: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
private fun longs(data: LongArray, vararg shape: Long) = OnnxTensor.createTensor(env, LongBuffer.wrap(data), shape)

private fun OrtSession.Result.floats(name: String): Pair<FloatArray, LongArray> {
    val tensor = get(name).get() as OnnxTensor
    val buffer = tensor.floatBuffer
    return FloatArray(buffer.remaining()).also { buffer.get(it) } to tensor.info.shape
}

/** Runs [session] and closes the inputs that only this call uses. */
private fun <T> OrtSession.call(inputs: Map<String, OnnxTensor>, keep: Collection<OnnxTensor> = emptyList(), read: (OrtSession.Result) -> T): T =
    try {
        run(inputs).use(read)
    } finally {
        inputs.values.filter { it !in keep }.forEach { it.close() }
    }

/**
 * Turns reference recordings into a [Voice], the way upstream does for several files: each is normalised
 * and encoded on its own, the latents are joined in order and cut at [maxSeconds].
 * The two networks are only loaded while this runs.
 */
fun encodeVoice(
    dir: File,
    clips: List<() -> FloatArray>,
    maxSeconds: Int,
    threads: Int = 4,
    onStep: (String) -> Unit = {},
): Voice {
    val maxFrames = maxSeconds * RATE / HOP
    val latents = ArrayList<FloatArray>()
    var frames = 0
    open(File(dir, "dac_encoder.onnx"), threads).use { encoder ->
        for ((i, clip) in clips.withIndex()) {
            if (frames >= maxFrames) break
            onStep("파일 ${i + 1}/${clips.size} 읽는 중")
            var audio = clip()
            val room = (maxFrames - frames) * HOP
            if (audio.size > room) audio = audio.copyOf(room)
            // A clip that is silent or shorter than a quarter second says nothing about the voice.
            if (audio.size < RATE / 4) continue
            val wav = prepareReference(audio) ?: continue
            // The codec is run in pieces of at most 10 s, which keeps its memory use flat.
            var at = 0
            while (at < wav.size) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val piece = wav.copyOfRange(at, minOf(wav.size, at + 250 * HOP))
                onStep("파일 ${i + 1}/${clips.size} 인코딩 ${(at + piece.size) / RATE}/${wav.size / RATE}초 · 모두 ${(frames + piece.size / HOP) / 25}초")
                encoder.call(mapOf("wav" to floats(piece, 1, 1, piece.size.toLong()))) { out ->
                    val (latent, _) = out.floats("latent")
                    latents.add(latent)
                    frames += latent.size / LATENT
                }
                at += piece.size
            }
        }
    }
    // The speaker encoder groups four frames into one token.
    val used = minOf(frames, maxFrames) / 4 * 4
    require(used >= 25) { "레퍼런스 음성이 너무 짧거나 소리가 없습니다. 1초 이상 말한 파일을 넣어 주세요." }
    val joined = FloatArray(used * LATENT)
    var at = 0
    for (latent in latents) {
        val n = minOf(latent.size, joined.size - at)
        latent.copyInto(joined, at, 0, n)
        at += n
    }
    onStep("화자 특징 계산 중 (${used / 25}초 분량)")
    return open(File(dir, "speaker_encoder.onnx"), threads).use { speaker ->
        speaker.call(
            mapOf(
                "ref_latent" to floats(joined, 1, used.toLong(), LATENT.toLong()),
                "mask" to floats(FloatArray(used) { 1f }, 1, used.toLong()),
            ),
        ) { out ->
            val (state, shape) = out.floats("speaker_state")
            Voice(state, shape[1].toInt(), used / 25f)
        }
    }
}

/** Irodori-TTS v4.1 Small-MF (int8 text encoder and DiT) with the 24 kHz fast decoder, on the CPU. */
class Irodori(dir: File, threads: Int = 4) : Closeable {
    private val tokenizer = Tokenizer(File(dir, "tokenizer.json").readText(), File(dir, "forced_splits.json").readText())
    private val opened = ArrayList<OrtSession>()
    private fun load(dir: File, name: String, threads: Int) = open(File(dir, name), threads).also { opened.add(it) }
    private val encoder: OrtSession
    private val duration: OrtSession
    private val context: OrtSession
    private val dit: OrtSession
    private val decoder: OrtSession
    private val noCaption: FloatArray
    private val captionDim: Long

    init {
        try {
            encoder = load(dir, "text_encoder_int8.onnx", threads)
            duration = load(dir, "duration.onnx", threads)
            context = load(dir, "context_kv.onnx", threads)
            dit = load(dir, "dit_step_int8.onnx", threads)
            decoder = load(dir, "fast_decoder_24k.onnx", threads)
            // There is never a caption (a description of the voice), so its one masked token is computed once.
            val (state, shape) = encoder.call(
                mapOf("input_ids" to longs(longArrayOf(1), 1, 1), "mask" to floats(floatArrayOf(0f), 1, 1)),
            ) { it.floats("caption_state") }
            noCaption = state
            captionDim = shape[2]
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** 24 kHz audio of [text] in [voice]. */
    fun synthesize(text: String, voice: Voice, random: Random = Random(), onStep: (String) -> Unit = {}): FloatArray {
        val normalized = normalizeText(text)
        val ids = tokenizer.encode(normalized)
        val n = ids.size.toLong()
        val spk = voice.tokens.toLong()
        val speakerDim = voice.state.size / voice.tokens.toLong()

        onStep("문장 분석")
        val (textState, textShape) = encoder.call(
            mapOf("input_ids" to longs(ids, 1, n), "mask" to floats(FloatArray(ids.size) { 1f }, 1, n)),
        ) { it.floats("text_state") }

        val text3 = floats(textState, 1, n, textShape[2])
        val speaker = floats(voice.state, 1, spk, speakerDim)
        val caption = floats(noCaption, 1, 1, captionDim)
        val textMask = floats(FloatArray(ids.size) { 1f }, 1, n)
        val speakerMask = floats(FloatArray(voice.tokens) { 1f }, 1, spk)
        val captionMask = floats(floatArrayOf(0f), 1, 1)
        val shared = listOf(text3, speaker, caption, textMask, speakerMask, captionMask)
        try {
            onStep("길이 예측")
            val logFrames = duration.call(
                mapOf(
                    "text_state" to text3, "text_mask" to textMask, "speaker_state" to speaker,
                    "has_speaker" to floats(floatArrayOf(1f), 1), "caption_state" to caption,
                    "caption_mask" to captionMask, "has_caption" to floats(floatArrayOf(0f), 1),
                ),
                shared,
            ) { it.floats("log_frames").first[0] }
            // The model overestimates short lines and fills the extra time with made-up words (the original
            // implementation does the same), so the length is capped by what the text can take to say.
            val frames = minOf(expm1(logFrames.toDouble()), longestFrames(normalized)).coerceIn(12.5, 750.0).roundToInt()

            context.run(mapOf("text_state" to text3, "speaker_state" to speaker, "caption_state" to caption)).use { kv ->
                val keys = kv.associate { it.key to it.value as OnnxTensor }
                var x = FloatArray(frames * LATENT) { random.nextGaussian().toFloat() }
                val scales = floats(FloatArray(12) { 1f }, 12)
                scales.use {
                    for (step in 0 until STEPS) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        onStep("음성 생성 ${step + 1}/$STEPS")
                        val t = 1f - step.toFloat() / STEPS
                        val next = 1f - (step + 1f) / STEPS
                        val own = mapOf(
                            "x_t" to floats(x, 1, frames.toLong(), LATENT.toLong()),
                            "t" to floats(floatArrayOf(t), 1),
                            "delta_t" to floats(floatArrayOf(t - next), 1),
                        )
                        val all = own + keys + mapOf(
                            "text_mask" to textMask, "speaker_mask" to speakerMask,
                            "caption_mask" to captionMask, "speaker_kv_scales" to scales,
                        )
                        val velocity = dit.call(all, keys.values + shared + scales) { it.floats("v_pred").first }
                        x = FloatArray(x.size) { x[it] + velocity[it] * (next - t) }
                    }
                }
                onStep("파형 복원")
                val audio = decoder.call(mapOf("latent" to floats(x, 1, frames.toLong(), LATENT.toLong()))) { it.floats("audio").first }
                // 960 samples of 24 kHz audio per frame.
                return audio.copyOf(minOf(audio.size, trimFrames(x, frames) * 960))
            }
        } finally {
            shared.forEach { it.close() }
        }
    }

    override fun close() {
        opened.forEach { it.close() }
        opened.clear()
    }

    private companion object {
        const val STEPS = 4 // MeanFlow
    }
}
