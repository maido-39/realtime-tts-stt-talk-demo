package dev.talkkit

import android.content.Context
import android.system.Os
import com.k2fsa.sherpa.onnx.*
import java.io.File

/** SenseVoice on the Hexagon NPU through sherpa-onnx and QNN. [dir] holds model.bin and tokens.txt. */
class SenseVoiceStt(private val context: Context, private val dir: File) : SttEngine {
    override val backend = "NPU (QNN HTP)"
    private var recognizer: OfflineRecognizer? = null

    override fun load() {
        val native = context.applicationInfo.nativeLibraryDir
        Os.setenv("ADSP_LIBRARY_PATH", "$native;/system/lib/rfsa/adsp;/system/vendor/lib/rfsa/adsp;/vendor/lib/rfsa/adsp;/dsp", true)
        recognizer = OfflineRecognizer(
            config = OfflineRecognizerConfig(
                modelConfig = OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(
                        language = "auto",
                        useInverseTextNormalization = true,
                        qnnConfig = QnnConfig(
                            backendLib = "libQnnHtp.so",
                            systemLib = "libQnnSystem.so",
                            contextBinary = File(dir, "model.bin").path,
                        ),
                    ),
                    tokens = File(dir, "tokens.txt").path,
                    provider = "qnn",
                ),
            ),
        )
    }

    override fun transcribe(samples: FloatArray): String {
        val r = checkNotNull(recognizer) { "STT is not loaded" }
        val stream = r.createStream()
        try {
            stream.acceptWaveform(samples, 16000)
            r.decode(stream)
            return r.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    /**
     * Timed tokens of a whole recording (16 kHz), for cutting it by its text. The NPU model takes 10 s at a
     * time, so it is read in pieces of at most 9 s, split at a quiet point.
     */
    fun timedTokens(samples: FloatArray, onProgress: (Int, Int) -> Unit = { _, _ -> }): List<Token> {
        val r = checkNotNull(recognizer) { "STT is not loaded" }
        val out = ArrayList<Token>()
        var at = 0
        while (at < samples.size) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            var end = samples.size
            if (end - at > PIECE) end = at + (quietestAt(samples.copyOfRange(at, at + PIECE), 16000, 6.0, 9.0) * 16000).toInt()
            onProgress(at / 16000, samples.size / 16000)
            val stream = r.createStream()
            try {
                stream.acceptWaveform(samples.copyOfRange(at, end), 16000)
                r.decode(stream)
                val result = r.getResult(stream)
                result.tokens.forEachIndexed { i, token ->
                    val time = at / 16000.0 + (result.timestamps.getOrNull(i) ?: 0f)
                    // A leading space marks the start of a word, as "▁" does.
                    if (!token.startsWith("<|")) out.add(Token(token.replaceFirst(Regex("^ "), "▁"), time))
                }
            } finally {
                stream.release()
            }
            at = end
        }
        return out
    }

    private companion object {
        const val PIECE = 9 * 16000
    }

    override fun close() {
        recognizer?.release()
        recognizer = null
    }
}
