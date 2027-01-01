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
}
