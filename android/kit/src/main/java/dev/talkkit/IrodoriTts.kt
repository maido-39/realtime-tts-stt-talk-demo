package dev.talkkit

import dev.talkkit.irodori.Irodori
import dev.talkkit.irodori.Voice
import dev.talkkit.irodori.encodeVoice
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Speaks Japanese in the voice of a preset (Irodori-TTS v4.1 Small-MF on the CPU). */
class IrodoriTts(private val modelDir: File, private var preset: VoicePresets.Preset) : TtsEngine {
    private var model: Irodori? = null
    private var voice: Voice? = null
    override val backend = "Irodori CPU"
    override var onStep: (String) -> Unit = {}

    override suspend fun load() = runInterruptible(Dispatchers.Default) {
        voice = voiceOf(preset)
        onStep("음성 모델 올리는 중")
        model = Irodori(modelDir)
    }

    /** Switches to another preset; the models stay loaded. */
    suspend fun use(next: VoicePresets.Preset) = runInterruptible(Dispatchers.Default) {
        voice = voiceOf(next)
        preset = next
    }

    /** The saved voice of [preset], or else its files analysed now (30 s of them at most). */
    private fun voiceOf(preset: VoicePresets.Preset): Voice {
        if (preset.voice.exists()) return Voice.load(preset.voice)
        val made = encodeVoice(
            modelDir,
            preset.files.map { file -> { decodeAudio(file, REFERENCE_SECONDS) } },
            REFERENCE_SECONDS,
            onStep = { onStep(it) },
        )
        val part = File(preset.dir, "voice.part")
        made.save(part)
        check(part.renameTo(preset.voice)) { "목소리를 저장하지 못했습니다." }
        return made
    }

    override suspend fun synthesize(text: String): Speech = runInterruptible(Dispatchers.Default) {
        val audio = model!!.synthesize(text, voice!!, onStep = onStep)
        Speech(audio, 24000)
    }

    override fun close() {
        model?.close()
        model = null
    }

    private companion object {
        const val REFERENCE_SECONDS = 30
    }
}
