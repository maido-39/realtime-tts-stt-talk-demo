package dev.talkkit

/** speech.cpp through the app's small JNI library (speech/speech_jni.cpp). Calls block. Text is UTF-8. */
internal object SpeechCpp {
    init {
        // Unit tests on the PC point this at their own build.
        val path = System.getProperty("talkkit.speechjni")
        if (path != null) System.load(path) else System.loadLibrary("speechjni")
    }

    external fun gpu(): String?
    external fun load(model: ByteArray, device: ByteArray, threads: Int): Long
    external fun makeVoice(model: ByteArray, wav: ByteArray, out: ByteArray)
    external fun addVoice(model: Long, name: ByteArray, path: ByteArray)
    external fun speak(model: Long, text: ByteArray, voice: ByteArray, decoder: ByteArray, seed: Long): FloatArray
    external fun free(model: Long)
}
