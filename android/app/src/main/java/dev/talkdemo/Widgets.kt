package dev.talkdemo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.talkkit.MAX_REFERENCE_SECONDS
import dev.talkkit.Span

private fun Context.dp(v: Float) = v * resources.displayMetrics.density

private fun Context.ink(): Int {
    val value = android.util.TypedValue()
    theme.resolveAttribute(android.R.attr.textColorPrimary, value, true)
    return getColor(value.resourceId.takeIf { it != 0 } ?: android.R.color.darker_gray)
}

/** The waveform; kept parts are dark, the rest is faded. Dragging across it selects a part. */
class WaveView(context: Context) : View(context) {
    var peaks = FloatArray(0)
    var duration = 0.0
    var keep: List<Span> = emptyList()
    var selection: Span? = null
    var onSelect: (Span?) -> Unit = {}
    private val paint = Paint()
    private var from = 0.0

    override fun onDraw(canvas: Canvas) {
        if (peaks.isEmpty() || duration <= 0) return
        val w = width.toFloat()
        val h = height.toFloat()
        fun x(t: Double) = (t / duration * w).toFloat()
        selection?.let {
            paint.color = 0x401746C7
            canvas.drawRect(x(it.start), 0f, x(it.end), h, paint)
        }
        val top = maxOf(0.01f, peaks.max())
        val ink = context.ink()
        for ((i, peak) in peaks.withIndex()) {
            val t = (i + 0.5) / peaks.size * duration
            paint.color = if (keep.any { t >= it.start && t <= it.end }) ink else 0x40808080
            val half = maxOf(0.5f, peak / top * (h - 4) / 2)
            canvas.drawRect(i * w / peaks.size, h / 2 - half, i * w / peaks.size + maxOf(1f, w / peaks.size - 0.5f), h / 2 + half, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (duration <= 0 || width == 0) return false
        val t = (event.x / width).coerceIn(0f, 1f) * duration
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // The page must not scroll while a part is being dragged out.
                parent.requestDisallowInterceptTouchEvent(true)
                from = t
                selection = null
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP ->
                if (Math.abs(t - from) > 0.05) selection = Span(minOf(from, t), maxOf(from, t))
        }
        invalidate()
        onSelect(selection)
        return true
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
                total < 3 -> "너무 짧음 · 3초 넘게 남기세요"
                total < 10 -> "짧음 · 10초 넘으면 더 안정적"
                total <= MAX_REFERENCE_SECONDS -> "적정"
                else -> "넘침 · 앞에서부터 ${MAX_REFERENCE_SECONDS}초만 씀"
            }
            return "프리셋 전체에서 쓸 길이 %.1f초 · 적정 10~30초 · %s".format(total, note)
        }
    }
}

/** Lays its children out left to right, wrapping like words. */
class FlowLayout(context: Context) : ViewGroup(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        var x = 0
        var y = 0
        var line = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            if (x + child.measuredWidth > width && x > 0) {
                x = 0
                y += line
                line = 0
            }
            x += child.measuredWidth
            line = maxOf(line, child.measuredHeight)
        }
        setMeasuredDimension(width, y + line)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        var x = 0
        var y = 0
        var line = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (x + child.measuredWidth > right - left && x > 0) {
                x = 0
                y += line
                line = 0
            }
            child.layout(x, y, x + child.measuredWidth, y + child.measuredHeight)
            x += child.measuredWidth
            line = maxOf(line, child.measuredHeight)
        }
    }
}
