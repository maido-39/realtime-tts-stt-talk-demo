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
        assertTrue(info, info.contains("할머니.m4a  1.5 MB") && info.contains("처음 불러올 때"))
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
}
