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

    override fun close() {
        recognizer?.release()
        recognizer = null
    }
}
