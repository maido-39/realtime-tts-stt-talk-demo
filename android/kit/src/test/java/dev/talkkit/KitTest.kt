package dev.talkkit

import java.io.File
import java.net.ServerSocket
import kotlin.concurrent.thread
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KitTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun chunksAtSentencesAndTheFirstClause() {
        val out = mutableListOf<String>()
        val chunker = Chunker { out += it }
        "こんにちは、元気ですか。今日は、いい天気ですね😊。はい".forEach { chunker.push(it.toString()) }
        chunker.flush()
        assertEquals(listOf("こんにちは、", "元気ですか。", "今日は、いい天気ですね。", "はい"), out)
    }

    /** Every response is cut after 300 kB: the file must still arrive whole, by resuming. */
    @Test fun resumesAfterCutsAndRejectsDamage() {
        val data = ByteArray(2_000_000) { (it * 31 % 251).toByte() }
        var requests = 0
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { socket ->
                    requests++
                    val input = socket.getInputStream().bufferedReader()
                    var from = 0
                    while (true) {
                        val line = input.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Range: bytes=")) from = line.substringAfter("=").removeSuffix("-").toInt()
                    }
                    // Promise the whole rest, send 300 kB of it, hang up.
                    val out = socket.getOutputStream()
                    out.write("HTTP/1.1 ${if (from > 0) "206 Partial Content" else "200 OK"}\r\nContent-Length: ${data.size - from}\r\nConnection: close\r\n\r\n".toByteArray())
                    out.write(data, from, minOf(300_000, data.size - from))
                    out.flush()
                }
            }
        }
        val url = "http://127.0.0.1:${server.localPort}/f"
        val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
        val dir = folder.newFolder()
        Downloader.fetch(Asset("ok", url, data.size.toLong(), hash), dir) { _, _, _ -> }
        assertArrayEquals(data, File(dir, "ok").readBytes())
        assertTrue("several requests, got $requests", requests >= 7)

        val bad = Asset("bad", url, data.size.toLong(), "0".repeat(64))
        assertThrows(java.io.IOException::class.java) { Downloader.fetch(bad, dir) { _, _, _ -> } }
        assertFalse(bad.installed(dir))
        assertEquals(0, bad.partial(dir))
        server.close()
    }

    /** With SENSE_VOICE_ARCHIVE set, unpacks the real release archive. */
    @Test fun unpacksTheSpeechModel() {
        val archive = System.getenv("SENSE_VOICE_ARCHIVE") ?: return
        val dir = folder.newFolder()
        File(archive).copyTo(File(dir, "${Models.senseVoice.name}.part"))
        Downloader.fetch(Models.senseVoice, dir) { _, _, _ -> }
        assertTrue(File(dir, "model.bin").length() > 100_000_000)
        assertTrue(File(dir, "tokens.txt").length() > 100_000)
        assertTrue(Models.senseVoice.installed(dir))
    }

    @Test fun speechIsSplitAtPausesAndKeptPartsAreJoined() {
        val rate = 1000
        // Speech at 0.5-1.5 s, 1.6-2 s (a short gap), 3-4 s, then 10 s without a pause.
        val audio = FloatArray(16000) { i ->
            if (i in 500 until 1500 || i in 1600 until 2000 || i in 3000 until 4000 || i in 5000 until 15000) 0.5f else 0f
        }
        val found = speechSegments(audio, rate)
        assertEquals(found.toString(), 4, found.size)
        assertEquals(0.42, found[0].start, 0.03)
        assertEquals(2.08, found[0].end, 0.03)
        assertTrue(found.all { it.length <= 8.3 })
        assertEquals(2000, applyKeep(audio, rate, listOf(Span(0.0, 1.0), Span(2.0, 3.0))).size)
    }

    @Test fun cutsAreKeptWithThePresetAndDropTheSavedVoice() {
        val root = java.nio.file.Files.createTempDirectory("voices").toFile()
        val presets = VoicePresets(root)
        val preset = presets.create("a", listOf("x.wav" to { ByteArray(4).inputStream() }))
        preset.voice.writeText("old")
        val file = preset.files[0]
        assertNull(presets.keep(preset, file))
        val segments = listOf(Segment(Span(0.5, 1.5)), Segment(Span(2.0, 2.25), on = false))
        presets.setSegments(preset, file, segments)
        assertEquals(segments, VoicePresets(root).segments(preset, file))
        assertEquals(listOf(Span(0.5, 1.5)), presets.keep(preset, file))
        assertFalse(preset.voice.exists())
        assertEquals(1, preset.files.size)
        root.deleteRecursively()
    }

    @Test fun tuningKeepsTheBestSoundThatKeepsUp() {
        fun run(speeds: Map<String, Double?>) = tune(listOf("gpu", "cpu")) { speeds["${it.device}/${it.decoder}"] }
        // The GPU keeps up only with the light decoder, the CPU with the middle one: the middle one wins.
        val (chosen, all) = run(mapOf("gpu/original" to 0.4, "gpu/w768-48k" to 0.8, "gpu/w384-48k" to 2.0,
            "cpu/original" to 0.5, "cpu/w768-48k" to 1.2))
        assertEquals(VoiceSetting("cpu", "w768-48k"), chosen.setting)
        assertEquals(5, all.size)
        // A failing GPU is left; without a setting that keeps up, the fastest is taken.
        val (slow, timed) = run(mapOf("gpu/original" to null, "cpu/original" to 0.3, "cpu/w768-48k" to 0.5, "cpu/w384-48k" to 0.9))
        assertEquals(VoiceSetting("cpu", "w384-48k"), slow.setting)
        assertEquals(3, timed.size)
        // Both keep up with the best: only one setting each is timed, and the faster device wins.
        val (fast, two) = run(mapOf("gpu/original" to 3.0, "cpu/original" to 1.5))
        assertEquals(VoiceSetting("gpu", "original"), fast.setting)
        assertEquals(2, two.size)
    }

    /** With SPEECH_JNI (a host build) and IRODORI_MODEL: the whole engine on this PC. */
    @Test fun voiceEngineOnThisPc() {
        val jni = System.getenv("SPEECH_JNI")
        val model = System.getenv("IRODORI_MODEL")
        org.junit.Assume.assumeTrue(jni != null && model != null)
        System.setProperty("talkkit.speechjni", jni!!)
        val voice = java.nio.file.Files.createTempDirectory("voice").toFile()
        val bytes = { text: String -> text.toByteArray() }
        val out = java.io.File(voice, "v.gguf")
        SpeechCpp.makeVoice(bytes(model!!), bytes(System.getenv("IRODORI_REF")), bytes(out.path))
        val handle = SpeechCpp.load(bytes(model), bytes("cpu"), 4)
        SpeechCpp.addVoice(handle, bytes("preset"), bytes(out.path))
        val audio = SpeechCpp.speak(handle, bytes("こんにちは、今日はいい天気ですね。😊"), bytes("preset"), bytes("w384-48k"), 1)
        println("speech ${audio.size / 48000.0} s, GPU ${SpeechCpp.gpu()}")
        assertTrue(audio.size in 48000..48000 * 8)
        SpeechCpp.free(handle)
    }
}
