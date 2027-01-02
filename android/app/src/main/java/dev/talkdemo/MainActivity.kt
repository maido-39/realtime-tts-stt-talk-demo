package dev.talkdemo

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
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
private const val KOYORI = "koyori"
private const val PICK_NEW = 2
private const val PICK_MORE = 3

private fun secs(ms: Long) = "%.1f초".format(Locale.ROOT, ms / 1000.0)

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val dir by lazy { File(filesDir, "models") }
    private var downloading: Thread? = null
    private var stt: SttEngine? = null
    private var llm: LlmEngine? = null
    private var tts: TtsEngine? = null
    private var conversation: Conversation? = null
    private val irodoriDir by lazy { File(dir, "irodori") }
    private val presets by lazy { VoicePresets(File(filesDir, "voices")) }
    private val choices by lazy { getSharedPreferences("choices", MODE_PRIVATE) }
    /** "koyori" or a preset's id. */
    private var voiceId = KOYORI
    private var newName = ""
    internal lateinit var editor: EditorScreen
    private var copying = false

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
        val llmGroup = view<RadioGroup>(R.id.llm)
        // What was chosen last time is chosen again.
        choices.getString("llm", null)?.let { saved ->
            (0 until llmGroup.childCount).map { llmGroup.getChildAt(it) }
                .firstOrNull { resources.getResourceEntryName(it.id) == saved }?.let { llmGroup.check(it.id) }
        }
        llmGroup.setOnCheckedChangeListener { _, id ->
            choices.edit().putString("llm", resources.getResourceEntryName(id)).apply()
            showPlan()
        }
        voiceId = choices.getString("voice", KOYORI)!!
        // Files of the voice model that earlier versions used (1.5 GB).
        irodoriDir.listFiles()?.filter { f -> listOf(".onnx", "tokenizer.json", "forced_splits.json").any { it in f.name } }
            ?.forEach { it.delete() }
        editor = EditorScreen(this, view(R.id.editorBody), presets, dir) {
            view<View>(R.id.editor).visibility = View.GONE
            view<View>(R.id.setup).visibility = View.VISIBLE
            showVoices()
        }
        view<Button>(R.id.newVoice).setOnClickListener { askForPreset() }
        view<Button>(R.id.addFiles).setOnClickListener { pick(PICK_MORE) }
        view<Button>(R.id.deleteVoice).setOnClickListener { askToDelete() }
        view<Button>(R.id.remeasure).setOnClickListener {
            presets.find(voiceId)?.let { IrodoriTts(irodoriDir, presets, it).remeasure() }
            text(R.id.voiceInfo).text = "  다음에 불러올 때 속도를 다시 잽니다."
        }
        view<Button>(R.id.load).setOnClickListener { if (downloading == null) start() else downloading?.interrupt() }
        view<Button>(R.id.wipe).setOnClickListener {
            dir.deleteRecursively()
            showPlan()
        }
        showVoices()
    }

    private fun llmAsset(): Asset? = when (view<RadioGroup>(R.id.llm).checkedRadioButtonId) {
        R.id.llmNpu -> Models.gemmaNpu
        R.id.llmBig -> Models.gemmaBigNpu
        R.id.llmCpu -> Models.lfmCpu
        else -> null
    }

    /** Every file this choice needs, with the folder it goes into. */
    private fun assets(): List<Pair<Asset, File>> =
        listOfNotNull(Models.senseVoice, llmAsset()).map { it to dir } +
            if (presets.find(voiceId) == null) emptyList() else Models.irodori.map { it to irodoriDir }

    // ---- voice presets ---------------------------------------------------------

    private fun choose(id: String) {
        voiceId = id
        choices.edit().putString("voice", id).apply()
    }

    private fun showVoices() {
        val group = view<RadioGroup>(R.id.voices)
        group.setOnCheckedChangeListener(null)
        group.removeAllViews()
        val list = presets.list()
        if (list.none { it.id == voiceId }) choose(KOYORI)
        val entries = listOf(KOYORI to "Koyori-TTS Nano (내장, 빠름)") +
            list.map { it.id to "${it.name} — 프리셋, 파일 ${it.files.size}개 (Irodori)" }
        for ((id, label) in entries) {
            val button = RadioButton(this)
            button.id = View.generateViewId()
            button.tag = id
            button.text = label
            group.addView(button)
            if (id == voiceId) group.check(button.id)
        }
        group.setOnCheckedChangeListener { _, checked ->
            choose(group.findViewById<View>(checked).tag as String)
            showPreset()
        }
        showPreset()
    }

    private fun showPreset() {
        val preset = presets.find(voiceId)
        view<View>(R.id.presetActions).visibility = if (preset == null) View.GONE else View.VISIBLE
        showFiles(preset)
        showPlan()
    }

    /** The preset's files, each with its editor button, and how much of them will be used. */
    private fun showFiles(preset: VoicePresets.Preset?) {
        val list = view<LinearLayout>(R.id.files)
        list.removeAllViews()
        view<View>(R.id.meterBox).visibility = if (preset == null) View.GONE else View.VISIBLE
        text(R.id.voiceInfo).text = preset?.let {
            if (it.voice.exists()) "  분석해 둔 목소리를 씁니다." else "  처음 불러올 때 한 번 분석합니다."
        } ?: ""
        if (preset == null) return
        var total = 0.0
        var unknown = false
        preset.files.forEachIndexed { i, file ->
            val length = audioSeconds(file)
            val kept = presets.keep(preset, file)?.seconds() ?: length
            if (kept == null) unknown = true else total += kept
            val row = LinearLayout(this)
            row.gravity = android.view.Gravity.CENTER_VERTICAL
            val label = TextView(this)
            label.textSize = 13f
            label.text = "${file.name.substringAfter('-')}  ${mb(file.length())}" +
                if (kept == null || length == null) "" else "  %.1f/%.1f초".format(Locale.ROOT, kept, length)
            row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val edit = Button(this)
            edit.text = "자르기"
            edit.setOnClickListener { openEditor(preset, i) }
            row.addView(edit)
            list.addView(row)
        }
        // A total with a length missing from it would mislead.
        view<View>(R.id.meterBox).visibility = if (unknown) View.GONE else View.VISIBLE
        view<FrameLayout>(R.id.meterBar).apply {
            removeAllViews()
            addView(MeterView(this@MainActivity).also { it.total = total })
        }
        text(R.id.meterText).text = MeterView.describe(total)
    }

    private fun openEditor(preset: VoicePresets.Preset, index: Int) {
        view<View>(R.id.setup).visibility = View.GONE
        view<View>(R.id.editor).visibility = View.VISIBLE
        editor.open(preset, index)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editor.isOpen) editor.close() else super.onBackPressed()
    }

    private fun askForPreset() {
        val name = EditText(this).apply { hint = "프리셋 이름 (비우면 첫 파일 이름)" }
        val box = LinearLayout(this).apply {
            setPadding(48, 16, 48, 0)
            addView(name, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        AlertDialog.Builder(this).setTitle("새 목소리 프리셋").setView(box)
            .setPositiveButton("녹음 파일 고르기") { _, _ ->
                newName = name.text.toString()
                pick(PICK_NEW)
            }
            .setNegativeButton("취소", null).show()
    }

    private fun pick(request: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*"))
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(intent, request)
    }

    private fun askToDelete() {
        val preset = presets.find(voiceId) ?: return
        AlertDialog.Builder(this).setMessage("\"${preset.name}\" 프리셋과 그 안의 파일 ${preset.files.size}개를 지울까요?")
            .setPositiveButton("삭제") { _, _ ->
                presets.delete(preset)
                showVoices()
            }
            .setNegativeButton("취소", null).show()
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        if (result != RESULT_OK || data == null) return
        val uris = data.clipData?.let { clip -> (0 until clip.itemCount).map { clip.getItemAt(it).uri } }
            ?: listOfNotNull(data.data)
        if (uris.isEmpty()) return
        val adding = presets.find(voiceId).takeIf { request == PICK_MORE }
        val before = adding?.files?.size ?: 0
        var opened: VoicePresets.Preset? = null
        copying = true
        lock(true)
        view<Button>(R.id.load).isEnabled = false
        scope.launch {
            try {
                val made = withContext(Dispatchers.IO) {
                    val recordings = uris.mapIndexed { i, uri ->
                        fileName(uri) to {
                            runOnUiThread { text(R.id.voiceInfo).text = "파일 ${i + 1}/${uris.size} 복사 중" }
                            checkNotNull(contentResolver.openInputStream(uri)) { "파일을 열 수 없습니다." }
                        }
                    }
                    if (adding == null) presets.create(newName, recordings) else adding.also { presets.add(it, recordings) }
                }
                choose(made.id)
                opened = made
            } catch (e: Exception) {
                this@MainActivity.text(R.id.error).text = e.message ?: e.toString()
            } finally {
                copying = false
                lock(false)
                view<Button>(R.id.load).isEnabled = true
                showVoices()
                // Straight to cutting the first file just added.
                opened?.let { openEditor(it, before) }
            }
        }
    }

    private fun fileName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment ?: "audio"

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
        rows["음성 합성"] = if (presets.find(voiceId) == null) "앱에 포함" else {
            val total = Models.irodori.sumOf { it.size }
            val have = Models.irodori.sumOf { if (it.installed(irodoriDir)) it.size else it.partial(irodoriDir) }
            "${mb(total)}  ${if (have == total) "저장됨" else "${mb(total - have)} 남음"}"
        }
        drawRows()
        val left = assets().filter { (a, folder) -> !a.installed(folder) }.sumOf { (a, folder) -> a.size - a.partial(folder) }
        view<Button>(R.id.load).text = if (left > 0) "${mb(left)} 내려받고 시작" else "불러오기"
        view<ProgressBar>(R.id.bar).progress = 0
        text(R.id.bytes).text = "남은 저장 공간 ${mb(filesDir.usableSpace)}"
    }

    private fun drawRows() {
        text(R.id.plan).text = rows.entries.joinToString("\n") { "${it.key}\n    ${it.value}" }
    }

    private fun lock(on: Boolean) {
        for (id in listOf(R.id.llm, R.id.voices)) {
            view<RadioGroup>(id).let { g -> for (i in 0 until g.childCount) g.getChildAt(i).isEnabled = !on }
        }
        for (id in listOf(R.id.wipe, R.id.newVoice, R.id.addFiles, R.id.deleteVoice, R.id.remeasure)) view<Button>(id).isEnabled = !on
        view<LinearLayout>(R.id.files).let { list ->
            for (i in 0 until list.childCount) (list.getChildAt(i) as LinearLayout).getChildAt(1).isEnabled = !on
        }
    }

    private fun start() {
        text(R.id.error).text = ""
        val wanted = assets()
        val missing = wanted.filter { (a, folder) -> !a.installed(folder) }
        // Room for what is still to come, plus unpacking the speech model.
        val need = missing.sumOf { (a, folder) -> a.size - a.partial(folder) } +
            if (missing.any { it.first == Models.senseVoice }) 300_000_000L else 0L
        if (need > filesDir.usableSpace) {
            text(R.id.error).text = "저장 공간이 부족합니다. ${mb(need)} 필요, ${mb(filesDir.usableSpace)} 남음."
            return
        }
        val llmChoice = llmAsset()
        lock(true)
        view<Button>(R.id.load).text = "취소"
        val bar = view<ProgressBar>(R.id.bar)
        val total = missing.sumOf { it.first.size }.coerceAtLeast(1)
        downloading = thread(name = "download") {
            try {
                var before = 0L
                for ((i, wantedFile) in missing.withIndex()) {
                    val (asset, folder) = wantedFile
                    var last = 0L
                    var mark = clock()
                    var markBytes = asset.partial(folder)
                    var speed = 0.0
                    Downloader.fetch(asset, folder) { step, done, size ->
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
            "음성 합성" to (presets.find(voiceId)?.let { IrodoriTts(irodoriDir, presets, it) } ?: KoyoriTts(this@MainActivity)),
        ).filterNotNull()
        try {
            for ((i, pair) in engines.withIndex()) {
                val (name, engine) = pair
                val began = clock()
                var note = "초기화 중"
                if (engine is TtsEngine) engine.onStep = { note = it }
                val ticker = launch {
                    while (true) {
                        rows[name] = "$note ${secs(clock() - began)}"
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
                (engine as? IrodoriTts)?.let { voice ->
                    voice.report?.let { records += "속도 측정: $it" }
                    rows[name] = "준비됨 (${secs(clock() - began)}) · ${voice.backend.removePrefix("Irodori v5 ")}"
                }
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
            "음성 합성  첫 문장 ${ms(p.ttsMs)} ${p.ttsStep}",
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
        val switcher = view<Button>(R.id.voice)
        switcher.visibility = if (tts is IrodoriTts) View.VISIBLE else View.GONE
        switcher.setOnClickListener { askForVoice(c) }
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

    /** Changes to another preset without loading the models again. */
    private fun askForVoice(c: Conversation) {
        val list = presets.list()
        AlertDialog.Builder(this).setTitle("목소리 프리셋").setItems(list.map { it.name }.toTypedArray()) { _, i ->
            val engine = tts as? IrodoriTts ?: return@setItems
            if (c.listening) c.stop() else c.interrupt()
            view<Button>(R.id.mic).text = "듣기 켜기"
            val buttons = listOf(R.id.mic, R.id.voice, R.id.send).map { view<Button>(it) }
            buttons.forEach { it.isEnabled = false }
            engine.onStep = { step -> runOnUiThread { text(R.id.talkError).text = step } }
            scope.launch {
                try {
                    engine.use(list[i])
                    choose(list[i].id)
                    text(R.id.talkError).text = "\"${list[i].name}\" 목소리로 바꿨습니다."
                } catch (e: Exception) {
                    fail(e)
                } finally {
                    buttons.forEach { it.isEnabled = true }
                }
            }
        }.show()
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
        editor.close()
        downloading?.interrupt()
        conversation?.close()
        release()
        scope.cancel()
        super.onDestroy()
    }
}
