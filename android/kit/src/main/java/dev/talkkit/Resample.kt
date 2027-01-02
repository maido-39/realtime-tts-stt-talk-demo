package dev.talkkit

import kotlin.math.*

const val RATE = 48000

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
