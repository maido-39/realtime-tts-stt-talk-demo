package dev.talkkit

import android.content.Context
import com.google.ai.edge.litertlm.*
import com.google.ai.edge.litertlm.Conversation as LmConversation
import java.io.File
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A .litertlm model. With [npu] the model must have been compiled for this phone's chip. */
class LiteRtLlm(private val context: Context, private val model: File, private val npu: Boolean) : LlmEngine {
    override val backend = if (npu) "NPU (LiteRT-LM)" else "CPU (LiteRT-LM)"
    private var engine: Engine? = null
    private var conversation: LmConversation? = null
    private var prompt = ""
    private var turns = 0
    @Volatile private var cancelled = false

    override fun load(systemPrompt: String) {
        val where = if (npu) Backend.NPU(context.applicationInfo.nativeLibraryDir) else Backend.CPU()
        engine = Engine(EngineConfig(modelPath = model.path, backend = where, cacheDir = context.cacheDir.path))
            .also { it.initialize() }
        reset(systemPrompt)
    }

    override fun reset(systemPrompt: String) {
        prompt = systemPrompt
        turns = 0
        conversation?.close()
        conversation = checkNotNull(engine) { "LLM is not loaded" }
            .createConversation(ConversationConfig(systemInstruction = Contents.of(systemPrompt)))
    }

    override suspend fun reply(text: String, onPiece: (String) -> Unit): Boolean = withContext(Dispatchers.Default) {
        // The context window is small; start over rather than run into its end.
        if (++turns > MAX_TURNS) {
            reset(prompt)
            turns = 1
        }
        cancelled = false
        try {
            checkNotNull(conversation).sendMessageAsync(text).collect { message ->
                onPiece(message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text })
            }
            !cancelled
        } catch (e: CancellationException) {
            if (!cancelled) throw e
            false
        }
    }

    override fun cancel() {
        cancelled = true
        conversation?.cancelProcess()
    }

    override fun close() {
        conversation?.close()
        engine?.close()
        conversation = null
        engine = null
    }

    private companion object {
        const val MAX_TURNS = 8
    }
}
