package dev.talkkit

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import dev.talkkit.irodori.RATE
import dev.talkkit.irodori.resample
import java.io.File
import java.nio.ByteOrder

/** Length in seconds as the file declares it, or null when it cannot be read. */
fun audioSeconds(file: File): Double? = runCatching {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.path)
        (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            .first { it.getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
            .getLong(MediaFormat.KEY_DURATION) / 1e6
    } finally {
        extractor.release()
    }
}.getOrNull()

/** Any audio (or video) file that Android can decode, as 48 kHz mono, at most [maxSeconds]. */
fun decodeAudio(file: File, maxSeconds: Int): FloatArray {
    val label = file.name.substringAfter('-')
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: error("$label: 소리가 든 파일이 아닙니다.")
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var encoding = AudioFormat.ENCODING_PCM_16BIT
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        var mono = FloatArray(1 shl 16)
        var count = 0
        val info = MediaCodec.BufferInfo()
        var fed = false
        var idle = 0
        while (count < maxSeconds * rate) {
            if (!fed) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val size = extractor.readSampleData(codec.getInputBuffer(index)!!, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        fed = true
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val out = codec.outputFormat
                rate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (out.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = out.getInteger(MediaFormat.KEY_PCM_ENCODING)
            }
            if (index < 0) {
                // Never wait for ever on a file the decoder cannot finish.
                check(++idle < 500) { "$label: 디코더가 멈췄습니다." }
                continue
            }
            idle = 0
            val buffer = codec.getOutputBuffer(index)!!.order(ByteOrder.nativeOrder())
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            val float = encoding == AudioFormat.ENCODING_PCM_FLOAT
            check(float || encoding == AudioFormat.ENCODING_PCM_16BIT) { "$label: 지원하지 않는 샘플 형식입니다. wav 16비트나 m4a로 바꿔 주세요." }
            val frames = info.size / (if (float) 4 else 2) / channels
            if (count + frames > mono.size) mono = mono.copyOf(maxOf(mono.size * 2, count + frames))
            repeat(frames) {
                var sum = 0f
                repeat(channels) { sum += if (float) buffer.float else buffer.short / 32768f }
                mono[count++] = sum / channels
            }
            codec.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        return resample(mono.copyOf(minOf(count, maxSeconds * rate)), rate, RATE)
    } catch (e: IllegalStateException) {
        throw e
    } catch (e: Exception) {
        throw IllegalStateException("$label: 읽지 못했습니다. wav, m4a, mp3를 써 보세요. (${e.message})", e)
    } finally {
        runCatching { codec?.stop() }
        codec?.release()
        extractor.release()
    }
}
