package dev.talkdemo

import android.app.Activity
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.*
import dev.talkkit.*
import dev.talkkit.irodori.RATE
import dev.talkkit.irodori.resample
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

private const val COLUMNS = 600
private const val NUDGE = 0.1
private const val NONE = -2
private const val ALL = -1

/**
 * Chooses which pieces of one recording are used for a voice. The recording is split at its pauses; each
 * piece can be heard, switched off, and its ends moved. Nothing moves on screen: the length is shown at
 * the top, the pieces scroll in the middle, and the buttons stay at the bottom.
 */
class EditorScreen(
    private val activity: Activity,
    private val root: LinearLayout,
    private val presets: VoicePresets,
    private val modelDir: File,
    private val onClose: () -> Unit,
) {
    private val density = activity.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val name = line(16f)
    private val meterText = line(13f)
    private val meter = MeterView(activity)
    private val wave = WaveView(activity)
    private val state = line(12f)
    private val fetch = button("글자 받기") { download() }
    private val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
    private val chosen = line(13f)
    private val startEarlier = button("시작 −0.1") { nudge(-NUDGE, 0.0) }
    private val startLater = button("시작 +0.1") { nudge(NUDGE, 0.0) }
    private val endEarlier = button("끝 −0.1") { nudge(0.0, -NUDGE) }
    private val endLater = button("끝 +0.1") { nudge(0.0, NUDGE) }
    private val playOne = button("구간 듣기") { play(selected) }
    private val playAll = button("쓸 것 모두 듣기") { play(ALL) }
    private val save = button("저장") { save() }
    private val close = button("닫기") { close() }

    private class Row(val box: LinearLayout, val use: CheckBox, val listen: Button, val label: TextView)

    private val rows = ArrayList<Row>()
    private var preset: VoicePresets.Preset? = null
    private lateinit var file: File
    private var audio = FloatArray(0)
    private var segments = mutableListOf<Segment>()
    private var texts = arrayOf<String>()
    private var selected = 0
    private var others = 0.0
    private val duration get() = audio.size.toDouble() / RATE
    /** Tells late results of an earlier file apart. */
    @Volatile private var opened = 0
    @Volatile private var playing: AudioTrack? = null
    private var playingWhat = NONE
    private var downloading: Thread? = null

    // The recogniser is loaded, used and freed on one thread, so it is never freed while in use.
    private val worker = Executors.newSingleThreadExecutor()
    private var stt: SenseVoiceStt? = null
    private var job: java.util.concurrent.Future<*>? = null

    val isOpen get() = preset != null

    // Replaced in tests, where there is neither a media decoder nor an NPU.
    internal var decode: (File) -> FloatArray = { decodeAudio(it, 600) }
    internal var recognizerReady: () -> Boolean = { Models.senseVoice.installed(modelDir) }
    /** The words of one piece (16 kHz). */
    internal var transcribe: (FloatArray) -> String = { samples ->
        val engine = stt ?: SenseVoiceStt(activity, modelDir).also {
            it.load()
            stt = it
        }
        engine.transcribe(samples)
    }

    init {
        fun full(height: Int = WRAP_CONTENT) = LinearLayout.LayoutParams(MATCH_PARENT, height)
        root.addView(name, full())
        root.addView(meterText, full())
        root.addView(meter, full())
        root.addView(wave, full(dp(72)))
        val bar = LinearLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        bar.addView(state, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        bar.addView(fetch)
        root.addView(bar, full(dp(48)))
        root.addView(ScrollView(activity).apply { addView(list) }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(chosen, full())
        root.addView(evenly(startEarlier, startLater, endEarlier, endLater), full())
        root.addView(evenly(playOne, playAll), full())
        root.addView(evenly(save, close), full())
    }

    private fun line(size: Float) = TextView(activity).apply {
        textSize = size
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun button(label: String, click: () -> Unit) = Button(activity).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        minWidth = 0
        minimumWidth = 0
        setOnClickListener { click() }
    }

    /** A row of buttons of equal width, so that none of them ever moves. */
    private fun evenly(vararg views: View) = LinearLayout(activity).apply {
        for (v in views) addView(v, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun ui(mine: Int, block: () -> Unit) = activity.runOnUiThread { if (mine == opened) block() }

    fun open(next: VoicePresets.Preset, index: Int) {
        stop()
        val mine = ++opened
        preset = next
        file = next.files[index]
        audio = FloatArray(0)
        segments = mutableListOf()
        rows.clear()
        list.removeAllViews()
        wave.peaks = FloatArray(0)
        wave.segments = segments
        wave.invalidate()
        name.text = file.name.substringAfter('-')
        state.text = "파일 읽는 중"
        chosen.text = ""
        meterText.text = ""
        fetch.visibility = View.INVISIBLE
        enable()
        others = next.files.filter { it != file }.sumOf { presets.keep(next, it)?.seconds() ?: audioSeconds(it) ?: 0.0 }
        thread {
            try {
                val decoded = decode(file)
                val size = maxOf(1, decoded.size / COLUMNS)
                val peaks = FloatArray(COLUMNS) { c ->
                    var peak = 0f
                    for (i in c * size until minOf(decoded.size, (c + 1) * size)) peak = maxOf(peak, Math.abs(decoded[i]))
                    peak
                }
                val found = presets.segments(next, file) ?: speechSegments(decoded, RATE).map { Segment(it) }
                ui(mine) {
                    audio = decoded
                    segments = found.toMutableList()
                    texts = Array(segments.size) { "" }
                    selected = 0
                    wave.peaks = peaks
                    wave.duration = duration
                    state.text = if (segments.isEmpty()) "말소리를 찾지 못했습니다." else "구간 ${segments.size}개"
                    buildRows()
                    refresh()
                    if (segments.isNotEmpty()) {
                        if (recognizerReady()) recognise(mine) else fetch.visibility = View.VISIBLE
                    }
                }
            } catch (e: Throwable) {
                ui(mine) { state.text = e.message ?: e.toString() }
            }
        }
    }

    private fun buildRows() {
        for (i in segments.indices) {
            val use = CheckBox(activity).apply {
                isChecked = segments[i].on
                setOnCheckedChangeListener { _, on ->
                    segments[i] = segments[i].copy(on = on)
                    selected = i
                    refresh()
                }
            }
            val listen = button("▶") { selected = i; refresh(); play(i) }
            val label = TextView(activity).apply {
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(8), 0, 0, 0)
            }
            val box = LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(use)
                addView(listen, LinearLayout.LayoutParams(dp(56), WRAP_CONTENT))
                addView(label, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                setOnClickListener { selected = i; refresh() }
            }
            rows.add(Row(box, use, listen, label))
            list.addView(box, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)))
        }
    }

    /** Puts the current state into the views that are already there. */
    private fun refresh() {
        for ((i, row) in rows.withIndex()) {
            val span = segments[i].span
            row.label.text = "%d. %.1f–%.1f초 (%.1f초)\n%s".format(i + 1, span.start, span.end, span.length, texts[i])
            row.label.alpha = if (segments[i].on) 1f else 0.4f
            row.box.setBackgroundColor(if (i == selected) 0x261746C7 else 0)
        }
        val span = segments.getOrNull(selected)?.span
        chosen.text = span?.let { "고른 구간 ${selected + 1}번 · %.2f–%.2f초".format(it.start, it.end) } ?: ""
        wave.segments = segments
        wave.selected = selected
        wave.invalidate()
        meter.total = others + segments.filter { it.on }.sumOf { it.span.length }
        meterText.text = MeterView.describe(meter.total)
        enable()
    }

    private fun enable() {
        val any = segments.isNotEmpty()
        for (b in listOf(startEarlier, startLater, endEarlier, endLater, playOne, playAll, save)) b.isEnabled = any
    }

    private fun nudge(start: Double, end: Double) {
        val segment = segments.getOrNull(selected) ?: return
        val from = (segment.span.start + start).coerceIn(0.0, segment.span.end - NUDGE)
        val to = (segment.span.end + end).coerceIn(from + NUDGE, duration)
        segments[selected] = segment.copy(span = Span(from, to))
        stop()
        refresh()
    }

    private fun download() {
        val mine = opened
        fetch.visibility = View.INVISIBLE
        downloading = thread {
            try {
                var last = 0L
                Downloader.fetch(Models.senseVoice, modelDir) { step, done, size ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - last < 200 && done < size) return@fetch
                    last = now
                    ui(mine) { state.text = "인식 모델 $step %.0f / %.0f MB".format(done / 1e6, size / 1e6) }
                }
                ui(mine) { recognise(mine) }
            } catch (e: Throwable) {
                ui(mine) {
                    state.text = e.message ?: e.toString()
                    fetch.visibility = View.VISIBLE
                }
            }
        }
    }

    private fun recognise(mine: Int) {
        val samples = audio
        val spans = segments.map { it.span }
        state.text = "인식 모델 올리는 중"
        job = worker.submit {
            try {
                for ((i, span) in spans.withIndex()) {
                    if (mine != opened) return@submit
                    val from = (span.start * RATE).toInt()
                    val to = minOf(samples.size, (minOf(span.end, span.start + 9.0) * RATE).toInt())
                    val words = transcribe(resample(samples.copyOfRange(from, to), RATE, 16000))
                    ui(mine) {
                        texts[i] = words
                        state.text = "받아쓰는 중 ${i + 1} / ${spans.size}"
                        if (i == spans.lastIndex) state.text = "구간 ${spans.size}개"
                        refresh()
                    }
                }
            } catch (e: Throwable) {
                ui(mine) { state.text = "받아쓰기를 못 했습니다: ${e.message ?: e}" }
            }
        }
    }

    /** Plays piece [what], or every used piece; pressing again stops. */
    private fun play(what: Int) {
        val was = playingWhat
        stop()
        if (was == what) return
        val spans = if (what == ALL) segments.filter { it.on }.map { it.span } else listOfNotNull(segments.getOrNull(what)?.span)
        val part = applyKeep(audio, RATE, spans)
        if (part.isEmpty()) return
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(RATE)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        playing = track
        playingWhat = what
        showPlaying()
        track.play()
        thread {
            var at = 0
            while (playing === track && at < part.size) {
                val n = track.write(part, at, minOf(RATE / 10, part.size - at), AudioTrack.WRITE_BLOCKING)
                if (n <= 0) break
                at += n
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
        val track = playing
        playing = null
        playingWhat = NONE
        if (track != null) runCatching { track.pause(); track.flush() }
        showPlaying()
    }

    private fun showPlaying() {
        for ((i, row) in rows.withIndex()) row.listen.text = if (playingWhat == i) "■" else "▶"
        playOne.text = if (playingWhat >= 0) "정지" else "구간 듣기"
        playAll.text = if (playingWhat == ALL) "정지" else "쓸 것 모두 듣기"
    }

    private fun save() {
        val current = preset ?: return
        if (segments.none { it.on }) {
            state.text = "쓸 구간을 하나 이상 켜 주세요."
            return
        }
        presets.setSegments(current, file, segments)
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
