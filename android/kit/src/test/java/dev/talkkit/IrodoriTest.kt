package dev.talkkit

import dev.talkkit.irodori.*
import java.io.File
import java.util.Random
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs the real models on the PC. Needs IRODORI_DIR (the model files), IRODORI_REFS (wav files, separated
 * by ':') and IRODORI_OUT (a folder for the results); skipped without them.
 */
class IrodoriTest {
    private fun wav(file: File): FloatArray {
        val bytes = java.nio.ByteBuffer.wrap(file.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val rate = bytes.getInt(24)
        bytes.position(44)
        val pcm = bytes.asShortBuffer()
        return resample(FloatArray(pcm.remaining()) { pcm.get(it) / 32768f }, rate)
    }

    private fun save(file: File, audio: FloatArray, rate: Int) {
        val out = java.nio.ByteBuffer.allocate(44 + audio.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + audio.size * 2).put("WAVEfmt ".toByteArray()).putInt(16)
        out.putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(audio.size * 2)
        for (s in audio) out.putShort((s * 32767).toInt().coerceIn(-32768, 32767).toShort())
        file.writeBytes(out.array())
    }

    @Test fun speaksInTheVoiceOfSeveralRecordings() {
        val dir = System.getenv("IRODORI_DIR")?.let(::File)
        assumeTrue(dir != null)
        val refs = System.getenv("IRODORI_REFS")!!.split(':').map(::File)
        val outDir = File(System.getenv("IRODORI_OUT")!!)

        val tokenizer = Tokenizer(File(dir, "tokenizer.json").readText(), File(dir, "forced_splits.json").readText())
        File(outDir, "ids.txt").writeText(SENTENCES.joinToString("\n") { tokenizer.encode(normalizeText(it)).joinToString(",") })

        var began = System.currentTimeMillis()
        val voice = encodeVoice(dir!!, refs.map { { wav(it) } }, System.getenv("IRODORI_MAX")?.toInt() ?: 30)
        println("voice: ${voice.seconds}s of audio, ${voice.tokens} tokens, ${System.currentTimeMillis() - began} ms")
        voice.save(File(outDir, "voice.bin"))
        val loaded = Voice.load(File(outDir, "voice.bin"))
        assertArrayEquals(voice.state, loaded.state, 0f)

        began = System.currentTimeMillis()
        Irodori(dir).use { model ->
            println("load ${System.currentTimeMillis() - began} ms")
            val chosen = System.getenv("IRODORI_TEXTS")?.let { File(it).readLines().filter(String::isNotBlank) } ?: SENTENCES.take(3)
            for ((i, sentence) in chosen.withIndex()) {
                began = System.currentTimeMillis()
                val steps = ArrayList<String>()
                var mark = began
                val audio = model.synthesize(sentence, loaded, Random(i.toLong())) {
                    val now = System.currentTimeMillis()
                    steps.add("${now - mark}|$it")
                    mark = now
                }
                println("$sentence -> ${"%.2f".format(audio.size / 24000.0)}s in ${System.currentTimeMillis() - began} ms $steps")
                assertTrue(audio.isNotEmpty())
                save(File(outDir, "out$i.wav"), audio, 24000)
            }
        }
    }

    private companion object {
        val SENTENCES = listOf(
            "こんにちは、今日はいい天気ですね。", "日本の首都は東京です。", "ねえ、昨日のラーメン、美味しかった？",
            "「Ｗｉ－Ｆｉ」の設定は 2026年 ですよ…！", "龘靐齉という難しい漢字😊",
        )
    }
}
