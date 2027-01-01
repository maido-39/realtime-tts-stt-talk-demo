package dev.talkkit

// Cutting recordings without touching the files: a recording keeps a list of the parts to use, in seconds.
// Text units come from speech recognition; each owns the audio up to the next one, cut at a quiet point.
// The same rules as the web version (src/kit/audio/trim.ts).

data class Span(val start: Double, val end: Double) {
    val length get() = end - start
}

data class Token(val text: String, val time: Double)

data class TextUnit(val start: Double, val end: Double, val text: String)

/** Reference audio beyond this is not used. */
const val MAX_REFERENCE_SECONDS = 30

private const val MIN_SPAN = 0.02

private fun merge(spans: List<Span>): List<Span> {
    val out = ArrayList<Span>()
    for (span in spans.sortedBy { it.start }) {
        val last = out.lastOrNull()
        if (last != null && span.start <= last.end + 1e-3) out[out.lastIndex] = Span(last.start, maxOf(last.end, span.end))
        else out.add(span)
    }
    return out.filter { it.length >= MIN_SPAN }
}

fun List<Span>.adding(a: Double, b: Double) = merge(this + Span(a, b))
fun List<Span>.removing(a: Double, b: Double) =
    merge(flatMap { listOf(Span(it.start, minOf(it.end, a)), Span(maxOf(it.start, b), it.end)) })
fun List<Span>.only(a: Double, b: Double) = merge(map { Span(maxOf(it.start, a), minOf(it.end, b)) })
fun List<Span>.seconds() = sumOf { it.length }
/** How much of a to b is kept, 0 to 1. */
fun List<Span>.share(a: Double, b: Double) = only(a, b).seconds() / maxOf(b - a, 1e-6)

/** The kept parts joined, with 5 ms fades at the joins so that they do not click. */
fun applyKeep(samples: FloatArray, rate: Int, keep: List<Span>?): FloatArray {
    if (keep == null) return samples
    val parts = keep.map { maxOf(0, Math.round(it.start * rate).toInt()) to minOf(samples.size, Math.round(it.end * rate).toInt()) }
        .filter { it.second > it.first }
    val out = FloatArray(parts.sumOf { it.second - it.first })
    var at = 0
    for ((a, b) in parts) {
        val fade = minOf(rate / 200, (b - a) / 2)
        for (i in a until b) {
            val edge = minOf(if (a > 0) i - a else fade, if (b < samples.size) b - 1 - i else fade)
            out[at++] = samples[i] * (if (fade > 0) minOf(1f, edge.toFloat() / fade) else 1f)
        }
    }
    return out
}

/** The middle of the quietest 20 ms between two times. */
fun quietestAt(samples: FloatArray, rate: Int, from: Double, to: Double): Double {
    val window = rate / 50
    val step = maxOf(1, window / 4)
    var best = (from + to) / 2
    var least = Double.MAX_VALUE
    var at = maxOf(0, Math.round(from * rate).toInt())
    while (at + window <= minOf(samples.size, Math.round(to * rate).toInt())) {
        var energy = 0.0
        for (i in at until at + window) energy += samples[i] * samples[i]
        if (energy < least) {
            least = energy
            best = (at + window / 2).toDouble() / rate
        }
        at += step
    }
    return best
}

private const val PUNCTUATION = "。、．，.,!?！？…"
private const val PAUSE = 0.35
private const val LONGEST = 1.2

/** Words (or, where the script has no spaces, short phrases) that together cover the whole recording. */
fun textUnits(tokens: List<Token>, samples: FloatArray, rate: Int): List<TextUnit> {
    // A word marker recognised on its own belongs to the token after it.
    var marked = false
    val words = tokens.mapNotNull { t ->
        if (t.text.replace("▁", "").isEmpty()) {
            marked = true
            null
        } else {
            val out = if (marked && !t.text.startsWith("▁")) t.copy(text = "▁" + t.text) else t
            marked = false
            out
        }
    }
    val groups = ArrayList<ArrayList<Token>>()
    for ((i, token) in words.withIndex()) {
        val previous = words.getOrNull(i - 1)
        val punctuation = token.text.length == 1 && token.text[0] in PUNCTUATION
        val starts = previous == null || (!punctuation &&
            (token.text.startsWith("▁") || previous.text.last() in PUNCTUATION || token.time - previous.time >= PAUSE))
        if (starts) groups.add(ArrayList())
        groups.last().add(token)
    }
    // Long runs (Japanese has no spaces) are split at their widest gap until each is short enough to pick.
    fun split(group: List<Token>): List<List<Token>> {
        if (group.size < 4 || group.last().time - group[0].time <= LONGEST) return listOf(group)
        fun score(i: Int) = group[i].time - group[i - 1].time - Math.abs(i - group.size / 2.0) * 1e-3
        var at = 2
        for (i in 3..group.size - 2) if (score(i) > score(at)) at = i
        return split(group.subList(0, at)) + split(group.subList(at, group.size))
    }
    val parts = groups.flatMap { split(it) }
    val duration = samples.size.toDouble() / rate
    val cuts = parts.mapIndexed { i, part ->
        if (i == 0) 0.0 else quietestAt(samples, rate, parts[i - 1].last().time + 0.04, part[0].time + 0.04)
    }
    return parts.mapIndexed { i, part ->
        TextUnit(cuts[i], cuts.getOrNull(i + 1) ?: duration, part.joinToString("") { it.text }.replace("▁", " ").trim())
    }
}
