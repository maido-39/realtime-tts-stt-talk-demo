package dev.talkkit

// Cutting recordings without touching the files: a recording keeps a list of the parts to use, in seconds.
// A recording is split at its pauses; the user switches the pieces on and off.
// The same rules as the web version (src/kit/audio/trim.ts).

data class Span(val start: Double, val end: Double) {
    val length get() = end - start
}

data class Token(val text: String, val time: Double)

/** One stretch of speech, and whether it is used for the voice. */
data class Segment(val span: Span, val on: Boolean = true)

/** Reference audio beyond this is not used. */
const val MAX_REFERENCE_SECONDS = 30

fun List<Span>.seconds() = sumOf { it.length }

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

private const val PAUSE = 0.3
private const val PAD = 0.08
private const val SHORTEST = 0.25
private const val LONGEST = 8.0

/** The stretches of speech in a recording, split at pauses of 0.3 s; none longer than 8 s. */
fun speechSegments(samples: FloatArray, rate: Int): List<Span> {
    val hop = rate / 50
    val levels = DoubleArray(samples.size / hop) { f ->
        var sum = 0.0
        for (i in f * hop until (f + 1) * hop) sum += samples[i] * samples[i]
        Math.sqrt(sum / hop)
    }
    // Speech is what comes within 26 dB of the loud parts.
    val loud = if (levels.isEmpty()) 0.0 else levels.sorted()[(levels.size * 95) / 100]
    val threshold = maxOf(loud * 0.05, 0.002)
    val runs = ArrayList<Span>()
    var start = -1
    for (f in 0..levels.size) {
        val speech = f < levels.size && levels[f] > threshold
        if (speech && start < 0) start = f
        if (!speech && start >= 0) {
            val span = Span(start * 0.02, f * 0.02)
            val last = runs.lastOrNull()
            if (last != null && span.start - last.end < PAUSE) runs[runs.lastIndex] = Span(last.start, span.end) else runs.add(span)
            start = -1
        }
    }
    val duration = samples.size.toDouble() / rate
    fun split(span: Span): List<Span> {
        if (span.length <= LONGEST) return listOf(span)
        val cut = quietestAt(samples, rate, span.start + 3.0, minOf(span.start + LONGEST, span.end - 1.0))
        return listOf(Span(span.start, cut)) + split(Span(cut, span.end))
    }
    val long = runs.filter { it.length >= SHORTEST }.flatMap(::split)
    return long.mapIndexed { i, span ->
        // A little room on both sides, never into the neighbour.
        val from = maxOf(span.start - PAD, if (i > 0) (long[i - 1].end + span.start) / 2 else 0.0)
        val to = minOf(span.end + PAD, if (i < long.lastIndex) (span.end + long[i + 1].start) / 2 else duration)
        Span(from, to)
    }
}
