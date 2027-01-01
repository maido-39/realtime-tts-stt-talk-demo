package dev.talkdemo

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.Button
import android.widget.RadioButton
import android.widget.TextView
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild
import org.robolectric.util.ReflectionHelpers

/** The setup screen: what it says before anything is downloaded. With SCREENSHOT set, draws it to a file. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi")
class ScreenTest {
    @Test fun setupShowsSizesForEachChoice() {
        ReflectionHelpers.setStaticField(android.os.Build::class.java, "SOC_MODEL", "SM8650")
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        fun text(id: Int) = activity.findViewById<TextView>(id).text.toString()
        assertTrue(text(R.id.soc).contains("NPU 모델을 쓸 수 있습니다"))
        assertEquals("2721.7 MB 내려받고 시작", activity.findViewById<Button>(R.id.load).text.toString())
        activity.findViewById<RadioButton>(R.id.llmNone).isChecked = true
        assertEquals("162.3 MB 내려받고 시작", activity.findViewById<Button>(R.id.load).text.toString())
        activity.findViewById<RadioButton>(R.id.llmCpu).isChecked = true
        assertTrue(text(R.id.plan).contains("대답 생성 (CPU)"))
        activity.findViewById<RadioButton>(R.id.llmNpu).isChecked = true
        val checked = listOf(R.id.llmNpu, R.id.llmBig, R.id.llmCpu, R.id.llmNone).filter { activity.findViewById<RadioButton>(it).isChecked }
        assertEquals(listOf(R.id.llmNpu), checked)
        assertEquals("2721.7 MB 내려받고 시작", activity.findViewById<Button>(R.id.load).text.toString())

        val path = System.getenv("SCREENSHOT") ?: return
        val root = activity.window.decorView
        // The radio buttons animate; draw where they end up.
        root.jumpDrawablesToCurrentState()
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        File(path).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun presetsAreListedWithBuiltInVoiceAndRememberedWithTheirDownload() {
        ReflectionHelpers.setStaticField(android.os.Build::class.java, "SOC_MODEL", "SM8650")
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val presets = dev.talkkit.VoicePresets(File(app.filesDir, "voices"))
        val preset = presets.create("", listOf("할머니.m4a" to { ByteArray(1_500_000).inputStream() }, "b.wav" to { ByteArray(500_000).inputStream() }))
        assertEquals("할머니", preset.name)
        app.getSharedPreferences("choices", 0).edit().putString("voice", preset.id).commit()

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val voices = activity.findViewById<android.widget.RadioGroup>(R.id.voices)
        assertEquals(2, voices.childCount)
        val checked = voices.findViewById<RadioButton>(voices.checkedRadioButtonId)
        assertTrue(checked.text.toString(), checked.text.startsWith("할머니 — 프리셋, 파일 2개"))
        val info = activity.findViewById<TextView>(R.id.voiceInfo).text.toString()
        val rows = activity.findViewById<android.widget.LinearLayout>(R.id.files)
        assertEquals(2, rows.childCount)
        val first = (rows.getChildAt(0) as android.widget.LinearLayout)
        assertTrue((first.getChildAt(0) as TextView).text.toString().startsWith("할머니.m4a  1.5 MB"))
        assertTrue(info, info.contains("처음 불러올 때"))
        val total = 2721.7 + dev.talkkit.Models.irodori.sumOf { it.size } / 1e6
        assertEquals("%.1f MB 내려받고 시작".format(total), activity.findViewById<Button>(R.id.load).text.toString())

        System.getenv("SCREENSHOT2")?.let { path ->
            val root = activity.window.decorView
            root.jumpDrawablesToCurrentState()
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File(path).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }

        voices.check(voices.getChildAt(0).id)
        assertEquals("2721.7 MB 내려받고 시작", activity.findViewById<Button>(R.id.load).text.toString())
        presets.add(preset, listOf("c.wav" to { ByteArray(1).inputStream() }))
        assertEquals(3, preset.files.size)
        presets.delete(preset)
        assertTrue(presets.list().isEmpty())
    }

    @Test fun editorCutsByDraggingAndByTextAndSaves() {
        ReflectionHelpers.setStaticField(android.os.Build::class.java, "SOC_MODEL", "SM8650")
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val presets = dev.talkkit.VoicePresets(File(app.filesDir, "voices"))
        val preset = presets.create("목소리", listOf("a.wav" to { ByteArray(1000).inputStream() }))
        app.getSharedPreferences("choices", 0).edit().putString("voice", preset.id).commit()
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()

        val editor = activity.editor
        // 12 s: bursts of tone with pauses, standing in for speech.
        editor.decode = { FloatArray(12 * 48000) { i -> if ((i / 48000.0) % 2.0 < 1.6) (0.5 * Math.sin(i * 0.03) * Math.abs(Math.sin(i * 0.0004))).toFloat() else 0f } }
        editor.recognizerReady = { true }
        editor.transcribe = { _, _ ->
            listOf("▁오늘", "▁날씨", "가", "▁정말", "▁좋네", "요", ".").zip(listOf(0.2, 2.1, 2.3, 4.1, 8.1, 8.3, 8.5)) { t, at -> dev.talkkit.Token(t, at) }
        }
        val rows = activity.findViewById<android.widget.LinearLayout>(R.id.files)
        ((rows.getChildAt(0) as android.widget.LinearLayout).getChildAt(1) as Button).performClick()
        assertTrue(editor.isOpen)

        val body = activity.findViewById<android.widget.LinearLayout>(R.id.editorBody)
        fun all(view: View): List<View> =
            listOf(view) + if (view is android.view.ViewGroup) (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
        fun texts() = all(body).filterIsInstance<TextView>().map { it.text.toString() }
        fun press(label: String) = all(body).filterIsInstance<Button>().first { it.text.toString() == label }.performClick()
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        for (attempt in 0 until 200) {
            looper.idle()
            if (texts().any { it == "정말" }) break
            Thread.sleep(20)
        }
        assertTrue(texts().toString(), texts().containsAll(listOf("오늘", "날씨가", "정말", "좋네요.")))

        // A text unit is removed by pressing it.
        press("정말")
        assertTrue(texts().toString(), texts().any { it.contains("이 파일에서 남김") && !it.contains("남김 12.0") })
        // Drag over the last quarter of the waveform and cut it.
        val wave = all(body).filterIsInstance<WaveView>().first()
        fun touch(action: Int, x: Float) = wave.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, action, x, 20f, 0))
        looper.idle()
        touch(android.view.MotionEvent.ACTION_DOWN, wave.width * 0.75f)
        touch(android.view.MotionEvent.ACTION_MOVE, wave.width.toFloat())
        touch(android.view.MotionEvent.ACTION_UP, wave.width.toFloat())
        press("고른 구간 빼기")
        looper.idle()

        System.getenv("SCREENSHOT3")?.let { path ->
            val root = activity.window.decorView
            root.jumpDrawablesToCurrentState()
            root.measure(View.MeasureSpec.makeMeasureSpec(root.width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(root.height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, root.width, root.height)
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            File(path).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }

        press("저장")
        val saved = presets.keep(preset, preset.files[0])!!
        val kept = saved.sumOf { it.end - it.start }
        assertTrue(saved.toString(), kept > 5 && kept < 8 && saved.last().end <= 9.01)
        press("닫기")
        assertFalse(editor.isOpen)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.setup).visibility)
    }
}
