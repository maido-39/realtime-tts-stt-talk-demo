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

    @Test fun cuttingRangesAndTextUnits() {
        val all = listOf(Span(0.0, 10.0))
        assertEquals(listOf(Span(0.0, 2.0), Span(3.0, 10.0)), all.removing(2.0, 3.0))
        assertEquals(all, all.removing(2.0, 3.0).adding(2.0, 3.0))
        assertEquals(listOf(Span(1.0, 2.0), Span(3.0, 5.0)), all.removing(2.0, 3.0).only(1.0, 5.0))
        val rate = 1000
        val audio = FloatArray(3000) { if (it in 900 until 1000) 0f else 0.5f }
        assertEquals(2000, applyKeep(audio, rate, listOf(Span(0.0, 1.0), Span(2.0, 3.0))).size)
        val units = textUnits(
            listOf(Token("▁안", 0.1), Token("녕", 0.3), Token("▁하", 1.2), Token("세", 1.4), Token(".", 1.6)), audio, rate,
        )
        assertEquals(listOf("안녕", "하세."), units.map { it.text })
        assertTrue(units[0].end > 0.9 && units[0].end < 1.0)
        assertEquals(units[0].end, units[1].start, 0.0)
        assertEquals(3.0, units[1].end, 0.0)
    }

    @Test fun cutsAreKeptWithThePresetAndDropTheSavedVoice() {
        val root = java.nio.file.Files.createTempDirectory("voices").toFile()
        val presets = VoicePresets(root)
        val preset = presets.create("a", listOf("x.wav" to { ByteArray(4).inputStream() }))
        preset.voice.writeText("old")
        val file = preset.files[0]
        assertNull(presets.keep(preset, file))
        presets.setKeep(preset, file, listOf(Span(0.5, 1.5), Span(2.0, 2.25)))
        assertEquals(listOf(Span(0.5, 1.5), Span(2.0, 2.25)), VoicePresets(root).keep(preset, file))
        assertFalse(preset.voice.exists())
        assertEquals(1, preset.files.size)
        presets.setKeep(preset, file, null)
        assertNull(presets.keep(preset, file))
        root.deleteRecursively()
    }
}
