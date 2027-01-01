package dev.talkkit

import android.annotation.SuppressLint
import android.media.*
import kotlin.concurrent.thread
import kotlinx.coroutines.delay

/** 16 kHz mono frames from the microphone, on its own thread. Needs RECORD_AUDIO. */
class Mic {
    @Volatile private var running = false
    private var worker: Thread? = null

    @SuppressLint("MissingPermission")
    fun start(onFrame: (FloatArray) -> Unit) {
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, 16000),
        )
        check(record.state == AudioRecord.STATE_INITIALIZED) { "마이크를 열 수 없습니다." }
        record.startRecording()
        running = true
        worker = thread(name = "mic") {
            val frame = FloatArray(512)
            while (running) {
                val n = record.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING)
                if (n < 0) break
                if (n > 0) onFrame(frame.copyOf(n))
            }
            record.stop()
            record.release()
        }
    }

    fun stop() {
        running = false
        worker?.join()
        worker = null
    }
}

class Player {
    @Volatile private var track: AudioTrack? = null
    @Volatile private var stopped = false

    /** Returns when the clip has been heard, or at once after [stop]. */
    suspend fun play(speech: Speech) {
        if (speech.samples.isEmpty()) return
        stopped = false
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(speech.sampleRate)
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(speech.samples.size * 4)
            .build()
        track = t
        try {
            t.write(speech.samples, 0, speech.samples.size, AudioTrack.WRITE_BLOCKING)
            t.play()
            var waited = 0L
            val limit = speech.samples.size * 1000L / speech.sampleRate + 500
            while (!stopped && t.playbackHeadPosition < speech.samples.size && waited < limit) {
                delay(20)
                waited += 20
            }
        } finally {
            track = null
            t.release()
        }
    }

    fun stop() {
        stopped = true
        runCatching { track?.pause() }
    }
}
