package dev.talkdemo

import android.app.Activity
import android.graphics.Paint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.view.View
import android.widget.*
import dev.talkkit.*
import dev.talkkit.irodori.RATE
import dev.talkkit.irodori.resample
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

private const val COLUMNS = 600

/**
 * Cuts one file of a voice preset: drag on the waveform, or switch text units off. The file is not
 * changed; only the list of parts to use is saved.
 */
class EditorScreen(
    private val activity: Activity,
    private val root: LinearLayout,
    private val presets: VoicePresets,
    private val modelDir: File,
    private val onClose: () -> Unit,
) {
    private val name = TextView(activity).apply { textSize = 16f }
    private val wave = WaveView(activity)
    private val selected = TextView(activity).apply { textSize = 13f }
    private val play = button("재생") { playOrStop() }
    private val keepOnly = button("고른 구간만 남기기") { wave.selection?.let { change(keep.only(it.start, it.end)) } }
    private val cut = button("고른 구간 빼기") { wave.selection?.let { change(keep.removing(it.start, it.end)) } }
    private val all = button("전부 되살리기") { change(listOf(Span(0.0, duration))) }
    private val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
    private val state = TextView(activity).apply { textSize = 13f }
    private val fetch = button("") { download() }
    private val units = FlowLayout(activity)
    private val meter = MeterView(activity)
    private val meterText = TextView(activity).apply { textSize = 12f }
    private val save = button("저장") { save() }
    private val close = button("닫기") { close() }

    private var preset: VoicePresets.Preset? = null
    private lateinit var file: File
    private var audio = FloatArray(0)
    private var keep: List<Span> = emptyList()
    private var found: List<TextUnit> = emptyList()
    private val duration get() = audio.size.toDouble() / RATE
    /** Tells late results of an earlier file apart. */
    @Volatile private var opened = 0
    @Volatile private var playing: AudioTrack? = null
    private var downloading: Thread? = null

    // The recogniser is loaded, used and freed on one thread, so it is never freed while in use.
    private val worker = Executors.newSingleThreadExecutor()
    private var stt: SenseVoiceStt? = null
    private var job: java.util.concurrent.Future<*>? = null

    val isOpen get() = preset != null

    // Replaced in tests, where there is neither a media decoder nor an NPU.
    internal var decode: (File) -> FloatArray = { decodeAudio(it, 600) }
    internal var recognizerReady: () -> Boolean = { Models.senseVoice.installed(modelDir) }
    internal var transcribe: (FloatArray, (Int, Int) -> Unit) -> List<Token> = { samples, progress ->
        val engine = stt ?: SenseVoiceStt(activity, modelDir).also {
            it.load()
            stt = it
        }
        engine.timedTokens(samples, progress)
    }

    init {
        fun row(vararg views: View) = FlowLayout(activity).also { flow -> views.forEach(flow::addView) }
        wave.onSelect = { describe() }
        root.addView(name)
        root.addView(wave, LinearLayout.LayoutParams.MATCH_PARENT, (110 * activity.resources.displayMetrics.density).toInt())
        root.addView(selected)
        root.addView(row(play, keepOnly, cut, all))
        root.addView(bar)
        root.addView(state)
        root.addView(fetch)
        root.addView(units)
        root.addView(meter)
        root.addView(meterText)
        root.addView(row(save, close))
    }

    private fun button(label: String, click: () -> Unit) = Button(activity).apply {
        text = label
        isAllCaps = false
        setOnClickListener { click() }
    }

    private fun ui(mine: Int, block: () -> Unit) = activity.runOnUiThread { if (mine == opened) block() }

    fun open(next: VoicePresets.Preset, index: Int) {
        stop()
        val mine = ++opened
        preset = next
        file = next.files[index]
        audio = FloatArray(0)
        found = emptyList()
        keep = emptyList()
        wave.peaks = FloatArray(0)
        wave.duration = 0.0
        wave.selection = null
        wave.invalidate()
        name.text = file.name.substringAfter('-')
        units.removeAllViews()
        fetch.visibility = View.GONE
        bar.visibility = View.VISIBLE
        bar.isIndeterminate = true
        state.text = "파일 읽는 중"
        selected.text = ""
        for (b in listOf(play, keepOnly, cut, all, save)) b.isEnabled = false
        thread {
            try {
                val decoded = decode(file)
                val size = maxOf(1, decoded.size / COLUMNS)
                val peaks = FloatArray(COLUMNS) { c ->
                    var peak = 0f
                    for (i in c * size until minOf(decoded.size, (c + 1) * size)) peak = maxOf(peak, Math.abs(decoded[i]))
                    peak
                }
                ui(mine) {
                    audio = decoded
                    keep = presets.keep(next, file) ?: listOf(Span(0.0, duration))
                    wave.peaks = peaks
                    wave.duration = duration
                    for (b in listOf(play, all, save)) b.isEnabled = true
                    bar.visibility = View.GONE
                    state.text = ""
                    change(keep)
                    if (recognizerReady()) recognise(mine) else offerDownload()
                }
            } catch (e: Throwable) {
                ui(mine) {
                    bar.visibility = View.GONE
                    state.text = e.message ?: e.toString()
                }
            }
        }
    }

    private fun offerDownload() {
        val left = Models.senseVoice.size - Models.senseVoice.partial(modelDir)
        fetch.text = "글자로 자르기: 인식 모델 받기 (%.0f MB)".format(left / 1e6)
        fetch.visibility = View.VISIBLE
    }

    private fun download() {
        val mine = opened
        fetch.visibility = View.GONE
        bar.visibility = View.VISIBLE
        bar.isIndeterminate = false
        downloading = thread {
            try {
                var last = 0L
                Downloader.fetch(Models.senseVoice, modelDir) { step, done, size ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - last < 200 && done < size) return@fetch
                    last = now
                    ui(mine) {
                        bar.progress = (done * 1000 / size).toInt()
                        state.text = "인식 모델 $step %.1f / %.1f MB".format(done / 1e6, size / 1e6)
                    }
                }
                ui(mine) { recognise(mine) }
            } catch (e: Throwable) {
                ui(mine) {
                    bar.visibility = View.GONE
                    state.text = e.message ?: e.toString()
                    offerDownload()
                }
            }
        }
    }

    private fun recognise(mine: Int) {
        val samples = audio
        val began = SystemClock.elapsedRealtime()
        bar.visibility = View.VISIBLE
        bar.isIndeterminate = true
        state.text = "인식 모델 올리는 중"
        job = worker.submit {
            try {
                if (mine != opened) return@submit
                val tokens = transcribe(resample(samples, RATE, 16000)) { done, total ->
                    ui(mine) {
                        bar.isIndeterminate = false
                        bar.progress = if (total > 0) done * 1000 / total else 0
                        state.text = "받아쓰는 중 $done / ${total}초"
                    }
                }
                val made = textUnits(tokens, samples, RATE)
                ui(mine) {
                    bar.visibility = View.GONE
                    found = made
                    state.text = if (made.isEmpty()) {
                        "말소리를 알아듣지 못했습니다. 파형을 끌어서 고르세요."
                    } else {
                        "글자 ${made.size}묶음 · %.1f초 걸림 · 묶음을 누르면 빼거나 되살립니다".format((SystemClock.elapsedRealtime() - began) / 1000.0)
                    }
                    drawUnits()
                }
            } catch (e: Throwable) {
                ui(mine) {
                    bar.visibility = View.GONE
                    state.text = "받아쓰기를 못 했습니다: ${e.message ?: e}\n파형을 끌어서 자를 수 있습니다."
                }
            }
        }
    }

    private fun drawUnits() {
        units.removeAllViews()
        for (unit in found) {
            val on = keep.share(unit.start, unit.end) >= 0.5
            val view = button(unit.text.ifEmpty { "…" }) {
                wave.selection = Span(unit.start, unit.end)
                change(if (keep.share(unit.start, unit.end) >= 0.5) keep.removing(unit.start, unit.end) else keep.adding(unit.start, unit.end))
            }
            view.minWidth = 0
            view.minimumWidth = 0
            view.alpha = if (on) 1f else 0.4f
            view.paintFlags = if (on) view.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv() else view.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
            units.addView(view)
        }
    }

    private fun change(next: List<Span>) {
        keep = next
        wave.keep = next
        wave.invalidate()
        describe()
        if (found.isNotEmpty()) drawUnits()
    }

    private fun describe() {
        val part = wave.selection
        val head = part?.let { "고른 구간 %.2f–%.2f초 (%.2f초) · ".format(it.start, it.end, it.length) } ?: ""
        selected.text = head + "이 파일에서 남김 %.1f / %.1f초".format(keep.seconds(), duration)
        keepOnly.isEnabled = part != null
        cut.isEnabled = part != null
        val current = preset ?: return
        val others = current.files.filter { it != file }.sumOf { other ->
            presets.keep(current, other)?.seconds() ?: audioSeconds(other) ?: 0.0
        }
        meter.total = others + keep.seconds()
        meterText.text = MeterView.describe(meter.total)
    }

    /** Plays the selection, or else everything that is kept. */
    private fun playOrStop() {
        if (playing != null) return stop()
        val part = applyKeep(audio, RATE, wave.selection?.let { listOf(it) } ?: keep)
        if (part.isEmpty()) return
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(RATE)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        playing = track
        track.play()
        thread {
            var at = 0
            while (playing === track && at < part.size) {
                val n = track.write(part, at, minOf(RATE / 10, part.size - at), AudioTrack.WRITE_BLOCKING)
                if (n <= 0) break
                at += n
                activity.runOnUiThread { if (playing === track) play.text = "멈춤 %.1f/%.1f초".format(at.toDouble() / RATE, part.size.toDouble() / RATE) }
            }
            if (playing === track) {
                track.stop() // plays out what is buffered
                Thread.sleep(600)
                activity.runOnUiThread { if (playing === track) stop() }
            }
            synchronized(track) { track.release() }
        }
    }

    private fun stop() {
        val track = playing ?: return
        playing = null
        runCatching { track.pause(); track.flush() }
        play.text = "재생"
    }

    private fun save() {
        val current = preset ?: return
        if (keep.seconds() <= 0) {
            state.text = "남긴 구간이 없습니다."
            return
        }
        val whole = keep.size == 1 && keep[0].start < 0.01 && keep[0].end > duration - 0.01
        presets.setKeep(current, file, if (whole) null else keep)
        state.text = "저장했습니다."
    }

    /** Closes the screen and frees the recogniser, so that the conversation can load its own. */
    fun close() {
        if (!isOpen) return
        stop()
        opened++
        preset = null
        audio = FloatArray(0)
        downloading?.interrupt()
        job?.cancel(true)
        worker.submit {
            stt?.close()
            stt = null
        }
        onClose()
    }
}
