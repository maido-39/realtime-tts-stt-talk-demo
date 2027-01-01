package dev.talkkit

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.utils.CountingInputStream

/** A file to fetch once. [unpack] names the files to take out of a .tar.bz2. */
class Asset(
    val name: String,
    val url: String,
    val size: Long,
    val sha256: String,
    val unpack: List<String> = emptyList(),
) {
    fun installed(dir: File) = File(dir, "$name.ok").exists()
    fun partial(dir: File): Long = File(dir, "$name.part").length()
}

/** Resumable download with a size and hash check. Blocking; interrupt the thread to stop it. */
object Downloader {
    fun fetch(asset: Asset, dir: File, onStep: (step: String, done: Long, total: Long) -> Unit) {
        dir.mkdirs()
        if (asset.installed(dir)) return
        val part = File(dir, "${asset.name}.part")
        var failures = 0
        while (part.length() < asset.size) {
            val before = part.length()
            try {
                read(asset, part) { onStep("받는 중", it, asset.size) }
            } catch (e: IOException) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                // Progress resets the count, so a flaky link can still finish.
                failures = if (part.length() > before) 0 else failures + 1
                if (failures >= 5) throw IOException("${asset.name} 다운로드 실패: ${e.message}", e)
                onStep("재시도 $failures/4 (${e.message})", part.length(), asset.size)
                Thread.sleep(1000L shl failures)
            }
        }
        verify(asset, part) { onStep("검사 중", it, asset.size) }
        if (asset.unpack.isEmpty()) {
            check(part.renameTo(File(dir, asset.name))) { "${asset.name} 저장 실패" }
        } else {
            unpack(asset, part, dir) { onStep("압축 푸는 중", it, asset.size) }
            part.delete()
        }
        File(dir, "${asset.name}.ok").createNewFile()
    }

    private fun read(asset: Asset, part: File, onBytes: (Long) -> Unit) {
        val from = part.length()
        val connection = URL(asset.url).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        if (from > 0) connection.setRequestProperty("Range", "bytes=$from-")
        try {
            val code = connection.responseCode
            if (code != 200 && code != 206) throw IOException("HTTP $code")
            RandomAccessFile(part, "rw").use { out ->
                // A 200 means the server ignored the range: start over.
                if (code == 200) out.setLength(0)
                out.seek(out.length())
                connection.inputStream.use { input ->
                    val buffer = ByteArray(1 shl 16)
                    var reported = 0L
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        if (out.filePointer - reported >= 1 shl 20) {
                            reported = out.filePointer
                            onBytes(reported)
                        }
                    }
                    onBytes(out.filePointer)
                }
            }
            if (part.length() > asset.size) {
                part.delete()
                throw IOException("크기가 다릅니다")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun verify(asset: Asset, file: File, onBytes: (Long) -> Unit) {
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        var reported = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
                done += n
                if (done - reported >= 16 shl 20 || done == asset.size) {
                    reported = done
                    onBytes(done)
                }
            }
        }
        if (digest.digest().joinToString("") { "%02x".format(it) } != asset.sha256) {
            file.delete()
            throw IOException("${asset.name}: 파일이 손상되어 지웠습니다. 다시 받아 주세요.")
        }
    }

    private fun unpack(asset: Asset, archive: File, dir: File, onBytes: (Long) -> Unit) {
        val counting = CountingInputStream(archive.inputStream().buffered())
        var found = 0
        TarArchiveInputStream(BZip2CompressorInputStream(counting)).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val name = entry.name.substringAfterLast('/')
                if (entry.isDirectory || name !in asset.unpack) continue
                File(dir, name).outputStream().use { out ->
                    val buffer = ByteArray(1 shl 20)
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val n = tar.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        onBytes(counting.bytesRead)
                    }
                }
                found++
            }
        }
        check(found == asset.unpack.size) { "${asset.name}: 압축 안에 필요한 파일이 없습니다." }
    }
}
