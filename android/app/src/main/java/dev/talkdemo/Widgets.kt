package dev.talkdemo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import dev.talkkit.MAX_REFERENCE_SECONDS
import dev.talkkit.Segment

private fun Context.dp(v: Float) = v * resources.displayMetrics.density

private fun Context.ink(): Int {
    val value = android.util.TypedValue()
    theme.resolveAttribute(android.R.attr.textColorPrimary, value, true)
    return getColor(value.resourceId.takeIf { it != 0 } ?: android.R.color.darker_gray)
}

/** The waveform, for orientation only: used pieces are dark, and the chosen one is shaded. */
class WaveView(context: Context) : View(context) {
    var peaks = FloatArray(0)
    var duration = 0.0
    var segments: List<Segment> = emptyList()
    var selected = -1
    private val paint = Paint()

    override fun onDraw(canvas: Canvas) {
        if (peaks.isEmpty() || duration <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        segments.getOrNull(selected)?.span?.let {
            paint.color = 0x401746C7
            canvas.drawRect((it.start / duration * w).toFloat(), 0f, (it.end / duration * w).toFloat(), h, paint)
        }
        val top = maxOf(0.01f, peaks.max())
        val ink = context.ink()
        for ((i, peak) in peaks.withIndex()) {
            val t = (i + 0.5) / peaks.size * duration
            paint.color = if (segments.any { it.on && t >= it.span.start && t <= it.span.end }) ink else 0x40808080
            val half = maxOf(0.5f, peak / top * (h - 4) / 2)
            canvas.drawRect(i * w / peaks.size, h / 2 - half, i * w / peaks.size + maxOf(1f, w / peaks.size - 0.5f), h / 2 + half, paint)
        }
    }
}

/** A 0 to 45 s scale with the proper range (10 to 30 s) in green and a mark at the total. */
class MeterView(context: Context) : View(context) {
    var total = 0.0
        set(value) {
            field = value
            invalidate()
        }
    private val paint = Paint()

    override fun onMeasure(widthSpec: Int, heightSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthSpec), context.dp(16f).toInt())

    override fun onDraw(canvas: Canvas) {
        fun x(s: Double) = (minOf(s, SCALE) / SCALE * width).toFloat()
        val top = context.dp(4f)
        val bottom = height - context.dp(4f)
        paint.color = 0x30808080
        canvas.drawRect(0f, top, width.toFloat(), bottom, paint)
        paint.color = 0xFF7FB87F.toInt()
        canvas.drawRect(x(10.0), top, x(MAX_REFERENCE_SECONDS.toDouble()), bottom, paint)
        paint.color = context.ink()
        val at = x(total).coerceAtMost(width - context.dp(3f))
        canvas.drawRect(at, 0f, at + context.dp(3f), height.toFloat(), paint)
    }

    companion object {
        private const val SCALE = 45.0

        /** What a total means, in words. */
        fun describe(total: Double): String {
            val note = when {
                total < 3 -> "너무 짧음"
                total < 10 -> "짧음"
                total <= MAX_REFERENCE_SECONDS -> "적정"
                else -> "넘침, 앞 ${MAX_REFERENCE_SECONDS}초만 씀"
            }
            return "쓸 길이 %.1f초 (적정 10~30초) · %s".format(total, note)
        }
    }
}
