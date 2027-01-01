package dev.talkkit.irodori

import java.text.Normalizer
import kotlin.math.*

// Pre- and post-processing of Aratako/Irodori-TTS (MIT); the same steps as the web app's core.ts.

const val RATE = 48000
const val HOP = 1920 // samples of 48 kHz audio per latent frame
const val LATENT = 32

fun normalizeText(text: String): String {
    var t = text.replace('\t', ' ').replace("[n]", "").replace('　', ' ').replace('？', '?').replace('！', '!')
        .replace('♥', '♡').replace(Regex("[●◯〇]"), "○").replace(Regex("[▼♀♂《》≪≫①②③④⑤⑥]"), "")
        .replace(Regex("[\\u02d7\\u2010-\\u2012\\u2043\\u2212]"), "-").replace(Regex("[\\u2015\\u2e3a\\u2e3b]"), "—")
        .replace(Regex("[\\u23af\\u23e4\\u2500\\u2501]"), "").replace(Regex("[\\uff5e\\u301c]"), "ー")
        .replace(Regex("…{3,}"), "……")
    val pairs = mapOf('「' to '」', '『' to '』', '（' to '）', '【' to '】', '(' to ')')
    while (t.length >= 2 && pairs[t.first()] == t.last()) {
        var depth = 0
        var all = true
        for (i in 0 until t.length - 1) {
            if (t[i] == t[0]) depth++ else if (t[i] == pairs[t[0]]) depth--
            if (depth == 0) {
                all = false
                break
            }
        }
        if (!all) break
        t = t.substring(1, t.length - 1)
    }
    return Normalizer.normalize(t, Normalizer.Form.NFKC).replace("...", "…").replace("..", "…").trim()
}

/** Integrated loudness (ITU-R BS.1770) of mono audio at 48 kHz. */
fun loudness(audio: FloatArray): Double {
    fun biquad(input: DoubleArray, b: DoubleArray, a: DoubleArray): DoubleArray {
        val out = DoubleArray(input.size)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in input.indices) {
            val x = input[i]
            val y = b[0] * x + b[1] * x1 + b[2] * x2 - a[0] * y1 - a[1] * y2
            x2 = x1; x1 = x; y2 = y1; y1 = y
            out[i] = y
        }
        return out
    }
    val shelf = biquad(
        DoubleArray(audio.size) { audio[it].toDouble() },
        doubleArrayOf(1.53512485958697, -2.69169618940638, 1.19839281085285), doubleArrayOf(-1.69065929318241, 0.73248077421585),
    )
    val weighted = biquad(shelf, doubleArrayOf(1.0, -2.0, 1.0), doubleArrayOf(-1.99004745483398, 0.99007225036621))
    val block = RATE * 4 / 10
    val step = RATE / 10
    val powers = ArrayList<Double>()
    var at = 0
    while (at == 0 || at + block <= weighted.size) {
        val end = min(at + block, weighted.size)
        var sum = 0.0
        for (i in at until end) sum += weighted[i] * weighted[i]
        powers.add(sum / max(1, end - at))
        at += step
    }
    fun lufs(p: Double) = -0.691 + 10 * log10(p)
    val audible = powers.filter { lufs(it) > -70 }
    if (audible.isEmpty()) return Double.NEGATIVE_INFINITY
    val gate = lufs(audible.average()) - 10
    return lufs(audible.filter { lufs(it) > gate }.average())
}

/** -16 LUFS, peak at most 1, reflect-padded to whole latent frames. Null for silence. */
fun prepareReference(audio: FloatArray): FloatArray? {
    val level = loudness(audio)
    if (!level.isFinite()) return null
    var gain = 10.0.pow((-16 - level) / 20)
    var peak = 0f
    for (s in audio) peak = max(peak, abs(s))
    if (peak * gain > 1) gain = 1.0 / peak
    val size = (audio.size + HOP - 1) / HOP * HOP
    return FloatArray(size) { i ->
        val from = if (i < audio.size) i else max(0, 2 * audio.size - 2 - i)
        (audio[from] * gain).toFloat()
    }
}

/** Band-limited resampling (windowed sinc, 16 zero crossings). */
fun resample(input: FloatArray, from: Int, to: Int = RATE): FloatArray {
    if (from == to || input.isEmpty()) return input
    val ratio = to.toDouble() / from
    val cutoff = min(1.0, ratio)
    val half = 16 / cutoff
    return FloatArray((input.size * ratio).toInt()) { i ->
        val center = i / ratio
        var sum = 0.0
        var j = max(0, ceil(center - half).toInt())
        while (j <= min(input.size - 1, floor(center + half).toInt())) {
            val x = (j - center) * cutoff
            val sinc = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
            sum += input[j] * sinc * cutoff * (0.5 + 0.5 * cos(PI * (j - center) / half))
            j++
        }
        sum.toFloat()
    }
}

/** Where the latent turns flat: the model's way of saying the speech is over. */
fun trimFrames(latent: FloatArray, frames: Int): Int {
    val window = 20
    for (i in 0 until frames) {
        var sum = 0.0
        var squares = 0.0
        for (j in i * LATENT until (i + window) * LATENT) {
            val v = if (j < latent.size) latent[j].toDouble() else 0.0
            sum += v
            squares += v * v
        }
        val n = window * LATENT
        val mean = sum / n
        if (sqrt(max(0.0, squares / n - mean * mean)) < 0.05 && abs(mean) < 0.1) return i
    }
    return frames
}

/**
 * The most latent frames (25 a second) that [text] plausibly needs: a kana counts 1, a kanji or a digit 2,
 * a Latin letter 0.5, each 0.19 s, plus 0.3 s for every pause mark and 0.5 s of room.
 */
fun longestFrames(text: String): Double {
    var units = 0.0
    var pauses = 0
    for (c in text) {
        units += when {
            Character.UnicodeScript.of(c.code) == Character.UnicodeScript.HAN || c.isDigit() -> 2.0
            c.code < 128 && c.isLetter() -> 0.5
            c.isLetter() -> 1.0
            else -> 0.0
        }
        if (c in "、。,.!?…") pauses++
    }
    return (0.5 + 0.19 * units + 0.3 * pauses) * 25
}
