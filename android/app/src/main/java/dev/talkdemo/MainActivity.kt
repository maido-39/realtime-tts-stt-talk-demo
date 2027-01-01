package dev.talkdemo

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.*
import dev.talkkit.*
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread
import kotlinx.coroutines.*

private fun mb(bytes: Long) = "%.1f MB".format(Locale.ROOT, bytes / 1e6)
private fun clock() = SystemClock.elapsedRealtime()
private fun secs(ms: Long) = "%.1f초".format(Locale.ROOT, ms / 1000.0)

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val dir by lazy { File(filesDir, "models") }
    private var downloading: Thread? = null
    private var stt: SttEngine? = null
    private var llm: LlmEngine? = null
    private var tts: TtsEngine? = null
    private var conversation: Conversation? = null

    /** Finished lines, and the reply that is still streaming. */
    private val lines = mutableListOf<String>()
    private var streaming: String? = null
    private val records = mutableListOf<String>()
    private val rows = linkedMapOf<String, String>()

    private fun <T : View> view(id: Int): T = findViewById(id)
    private fun text(id: Int) = view<TextView>(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.main)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val soc = Build.SOC_MODEL
        text(R.id.soc).text = if (soc == Models.NPU_SOC) {
            "칩 $soc · NPU 모델을 쓸 수 있습니다."
        } else {
            "칩 $soc · NPU 모델은 ${Models.NPU_SOC}(Snapdragon 8 Gen 3)용입니다. 이 기기에서는 음성 인식이 동작하지 않을 수 있습니다."
        }
        view<RadioGroup>(R.id.llm).setOnCheckedChangeListener { _, _ -> showPlan() }
        view<Button>(R.id.load).setOnClickListener { if (downloading == null) start() else downloading?.interrupt() }
        view<Button>(R.id.wipe).setOnClickListener {
            dir.deleteRecursively()
            showPlan()
        }
        showPlan()
    }

    private fun llmAsset(): Asset? = when (view<RadioGroup>(R.id.llm).checkedRadioButtonId) {
        R.id.llmNpu -> Models.gemmaNpu
        R.id.llmBig -> Models.gemmaBigNpu
        R.id.llmCpu -> Models.lfmCpu
        else -> null
    }

    private fun assets() = listOfNotNull(Models.senseVoice, llmAsset())

    private fun showPlan() {
        rows.clear()
        fun state(a: Asset) = when {
            a.installed(dir) -> "저장됨"
            a.partial(dir) > 0 -> "받다가 멈춤 ${mb(a.partial(dir))}"
            else -> "받기 전"
        }
        rows["음성 인식 (NPU)"] = "${mb(Models.senseVoice.size)}  ${state(Models.senseVoice)}"
        llmAsset()?.let {
            rows[if (it != Models.lfmCpu) "대답 생성 (NPU)" else "대답 생성 (CPU)"] = "${mb(it.size)}  ${state(it)}"
        }
        rows["음성 합성 (CPU)"] = "앱에 포함"
        drawRows()
        val left = assets().filter { !it.installed(dir) }.sumOf { it.size - it.partial(dir) }
        view<Button>(R.id.load).text = if (left > 0) "${mb(left)} 내려받고 시작" else "불러오기"
        view<ProgressBar>(R.id.bar).progress = 0
        text(R.id.bytes).text = "남은 저장 공간 ${mb(filesDir.usableSpace)}"
    }

    private fun drawRows() {
        text(R.id.plan).text = rows.entries.joinToString("\n") { "${it.key}\n    ${it.value}" }
    }

    private fun lock(on: Boolean) {
        view<RadioGroup>(R.id.llm).let { g -> for (i in 0 until g.childCount) g.getChildAt(i).isEnabled = !on }
        view<Button>(R.id.wipe).isEnabled = !on
    }

    private fun start() {
        text(R.id.error).text = ""
        val wanted = assets()
        val missing = wanted.filter { !it.installed(dir) }
        // Room for what is still to come, plus unpacking the speech model.
        val need = missing.sumOf { it.size - it.partial(dir) } + if (Models.senseVoice in missing) 300_000_000L else 0L
        if (need > filesDir.usableSpace) {
            text(R.id.error).text = "저장 공간이 부족합니다. ${mb(need)} 필요, ${mb(filesDir.usableSpace)} 남음."
            return
        }
        val llmChoice = llmAsset()
        lock(true)
        view<Button>(R.id.load).text = "취소"
        val bar = view<ProgressBar>(R.id.bar)
        val total = missing.sumOf { it.size }.coerceAtLeast(1)
        downloading = thread(name = "download") {
            try {
                var before = 0L
                for ((i, asset) in missing.withIndex()) {
                    var last = 0L
                    var mark = clock()
                    var markBytes = asset.partial(dir)
                    var speed = 0.0
                    Downloader.fetch(asset, dir) { step, done, size ->
                        val t = clock()
                        if (t - last < 200 && done < size) return@fetch
                        last = t
                        if (t - mark >= 1000) {
                            speed = (done - markBytes) * 1000.0 / (t - mark)
                            mark = t
                            markBytes = done
                        }
                        val overall = before + done
                        runOnUiThread {
                            bar.progress = (overall * 1000 / total).toInt()
                            val eta = if (speed > 0 && step == "받는 중") " · 남은 시간 약 ${((total - overall) / speed).toInt()}초" else ""
                            text(R.id.bytes).text = "파일 ${i + 1}/${missing.size} $step ${mb(done)} / ${mb(size)}\n" +
                                "전체 ${mb(overall)} / ${mb(total)} (${overall * 100 / total}%) · " +
                                "%.1f MB/s".format(Locale.ROOT, speed / 1e6) + eta
                        }
                    }
                    before += asset.size
                }
                runOnUiThread {
                    downloading = null
                    view<Button>(R.id.load).isEnabled = false
                    view<Button>(R.id.load).text = "불러오는 중"
                    initialise(llmChoice)
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    downloading = null
                    lock(false)
                    showPlan()
                    if (e !is InterruptedException) text(R.id.error).text = e.message ?: e.toString()
                }
            }
        }
    }

    private fun initialise(llmChoice: Asset?) = scope.launch {
        val engines = listOf(
            "음성 인식 (NPU)" to SenseVoiceStt(this@MainActivity, dir),
            llmChoice?.let {
                val npu = it != Models.lfmCpu
                (if (npu) "대답 생성 (NPU)" else "대답 생성 (CPU)") to LiteRtLlm(this@MainActivity, File(dir, it.name), npu)
            },
            "음성 합성 (CPU)" to KoyoriTts(this@MainActivity),
        ).filterNotNull()
        try {
            for ((i, pair) in engines.withIndex()) {
                val (name, engine) = pair
                val began = clock()
                val ticker = launch {
                    while (true) {
                        rows[name] = "초기화 중 ${secs(clock() - began)}"
                        text(R.id.bytes).text = "초기화 ${i + 1}/${engines.size}: $name · ${secs(clock() - began)}"
                        view<ProgressBar>(R.id.bar).progress = i * 1000 / engines.size
                        drawRows()
                        delay(100)
                    }
                }
                try {
                    // Remember each one at once, so that a later failure still frees it.
                    when (engine) {
                        is SttEngine -> withContext(Dispatchers.Default) { engine.load(); stt = engine }
                        is LlmEngine -> withContext(Dispatchers.Default) { engine.load(getString(R.string.prompt)); llm = engine }
                        is TtsEngine -> { engine.load(); tts = engine }
                    }
                } finally {
                    ticker.cancel()
                }
                rows[name] = "준비됨 (${secs(clock() - began)})"
                records += "$name 초기화 ${secs(clock() - began)}"
                drawRows()
            }
            openTalk()
        } catch (e: Throwable) {
            release()
            lock(false)
            view<Button>(R.id.load).isEnabled = true
            showPlan()
            text(R.id.error).text = "초기화 실패: ${e.message ?: e}\n앱을 완전히 닫았다가 다시 열어 주세요."
        }
    }

    private fun drawLog() {
        text(R.id.log).text = (lines + listOfNotNull(streaming)).joinToString("\n\n")
        val scroll = view<ScrollView>(R.id.scroll)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun draw(p: Progress) {
        val state = when (p.state) {
            Progress.State.IDLE -> "대기"
            Progress.State.LISTENING -> "듣는 중"
            Progress.State.TRANSCRIBING -> "받아쓰는 중"
            Progress.State.THINKING -> "대답 만드는 중"
            Progress.State.SPEAKING -> "말하는 중"
        }
        fun ms(v: Long?) = v?.let { "$it ms" } ?: "-"
        view<ProgressBar>(R.id.level).progress = (p.level * 100).toInt()
        text(R.id.stages).text = listOf(
            "상태       $state",
            "듣기       ${"%.1f".format(Locale.ROOT, p.heardMs / 1000.0)}초 (최대 9초)",
            "받아쓰기   ${ms(p.sttMs)}",
            "대답 생성  첫 조각 ${ms(p.firstTokenMs)} · ${p.pieces}조각 · ${ms(p.llmMs)}",
            "음성 합성  첫 문장 ${ms(p.ttsMs)}",
            "재생       ${p.spoken}/${p.queued} 문장",
            "말끝→소리  ${ms(p.totalMs)}",
        ).joinToString("\n")
    }

    private fun openTalk() {
        view<View>(R.id.setup).visibility = View.GONE
        view<View>(R.id.talk).visibility = View.VISIBLE
        text(R.id.env).text = "칩 ${Build.SOC_MODEL} · STT ${stt!!.backend} · LLM ${llm?.backend ?: "없음"} · TTS ${tts!!.backend}"
        val c = Conversation(
            assets, stt!!, llm, tts!!,
            onProgress = ::draw,
            onLine = { who, line, final ->
                if (final) {
                    streaming = null
                    lines += "$who  $line"
                } else streaming = "$who  $line"
                drawLog()
            },
            onTurn = { records += it },
            onError = { fail(it) },
        )
        conversation = c
        draw(Progress())
        val mic = view<Button>(R.id.mic)
        fun label() { mic.text = if (c.listening) "듣기 끄기" else "듣기 켜기" }
        label()
        mic.setOnClickListener {
            if (c.listening) c.stop()
            else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            } else runCatching { c.start() }.onFailure(::fail)
            label()
        }
        view<Button>(R.id.interrupt).setOnClickListener { c.interrupt() }
        view<Button>(R.id.clear).setOnClickListener {
            c.interrupt()
            runCatching { llm?.reset(getString(R.string.prompt)) }.onFailure(::fail)
            lines.clear()
            streaming = null
            drawLog()
        }
        view<Button>(R.id.copy).setOnClickListener {
            val report = "${Build.MANUFACTURER} ${Build.MODEL} · ${text(R.id.env).text}\n" + records.joinToString("\n")
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("talk log", report))
            Toast.makeText(this, "복사했습니다 (${records.size}건)", Toast.LENGTH_SHORT).show()
        }
        view<Button>(R.id.send).setOnClickListener {
            val input = view<EditText>(R.id.text)
            val typed = input.text.toString().trim()
            if (typed.isNotEmpty()) {
                input.setText("")
                text(R.id.talkError).text = ""
                c.send(typed)
            }
        }
    }

    private fun fail(e: Throwable) {
        val message = e.message ?: e.toString()
        records += "오류: $message"
        text(R.id.talkError).text = message
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) view<Button>(R.id.mic).performClick()
        else text(R.id.talkError).text = "마이크 권한이 필요합니다."
    }

    override fun onStop() {
        super.onStop()
        conversation?.let {
            if (it.listening) it.stop()
            view<Button>(R.id.mic).text = "듣기 켜기"
        }
    }

    private fun release() {
        stt?.close()
        llm?.close()
        tts?.close()
        stt = null
        llm = null
        tts = null
    }

    override fun onDestroy() {
        downloading?.interrupt()
        conversation?.close()
        release()
        scope.cancel()
        super.onDestroy()
    }
}
