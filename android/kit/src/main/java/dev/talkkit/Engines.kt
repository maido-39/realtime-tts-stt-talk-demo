package dev.talkkit

/** 16 kHz mono speech to text. Calls block; run them off the main thread. */
interface SttEngine : AutoCloseable {
    val backend: String
    fun load()
    fun transcribe(samples: FloatArray): String
}

interface LlmEngine : AutoCloseable {
    val backend: String
    fun load(systemPrompt: String)
    /** Streams the reply; [onPiece] gets each new piece. Returns false if cancelled. */
    suspend fun reply(text: String, onPiece: (String) -> Unit): Boolean
    fun cancel()
    /** Forgets the conversation. */
    fun reset(systemPrompt: String)
}

class Speech(val samples: FloatArray, val sampleRate: Int)

interface TtsEngine : AutoCloseable {
    val backend: String
    /** Slow engines report what they are doing; may be called off the main thread. */
    var onStep: (String) -> Unit
    suspend fun load()
    suspend fun synthesize(text: String): Speech
}
