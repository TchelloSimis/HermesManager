package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToLong

/** One time transform for drawing, hit-testing and keyboard navigation. Epoch seconds. */
abstract class ChartGesture(private val host: Main) : View(host) {
    companion object {
        const val ZOOM_IN = 0x7f0f0101
        const val ZOOM_OUT = 0x7f0f0102
        const val RESTORE = 0x7f0f0103
    }

    internal class Range(val from: Long, val to: Long, val cycle: Long,
                         var start: Double, var span: Double, var cursor: Long = -1L, var point: Long = -1L) {
        fun coordinates() = doubleArrayOf(from.toDouble(), to.toDouble(), cycle.toDouble(), start, span,
            cursor.toDouble(), point.toDouble())
    }
    protected var savedCursor: Long
        get() = range.cursor
        set(value) {
            range.cursor = value
            if (value < 0) range.point = -1L
        }
    protected var savedPoint: Long
        get() = range.point
        set(value) { range.point = value }
    private lateinit var range: Range
    private var start = 0.0
    private var span = 1.0
    private var minimum = 1.0
    private var axis = 0f
    private var widthPx = 1f
    private val length get() = (range.to - range.from).toDouble()
    val windowStart get() = start.roundToLong()
    val windowEnd get() = (start + span).roundToLong()
    protected val zoomed get() = span < length

    protected fun domain(from: Long, to: Long, minSeconds: Long, cycle: Long = from) {
        val ranges = host.reading.charts
        val key = tag.toString()
        val end = maxOf(from + 1, to)
        range = ranges[key]?.takeIf {
            it.from == from && it.to == end && it.cycle == cycle && it.start >= from &&
                it.span >= minOf(minSeconds, end - from) && it.start + it.span <= end + .0001
        } ?: Range(from, end, cycle, from.toDouble(), (end-from).toDouble()).also { ranges[key] = it }
        minimum = minOf(minSeconds.toDouble(), length)
        start = range.start
        span = range.span
        isClickable = true
        isFocusable = true
    }

    protected fun bounds(left: Float, right: Float) {
        axis = left
        widthPx = maxOf(1f, right - left)
    }

    fun position(t: Long) = axis + widthPx * ((t - start) / span).toFloat()
    private fun fraction(x: Float) = ((x - axis) / widthPx).toDouble()
    protected fun timeAt(x: Float) = (start + span * fraction(x).coerceIn(0.0, 1.0)).roundToLong()
    protected fun reveal(t: Long) {
        if (t !in windowStart..windowEnd) {
            move(t - span/2, span)
            commit()
        }
    }

    // Keep the full 0–100 reference in overview. In detail, round outwards and
    // include the band and the reference lines, not just the observed balances.
    private var low = 0
    private var high = 100
    protected fun beginScale() {
        low = 100
        high = 0
    }

    protected fun include(balance: Double) {
        if (!balance.isFinite()) return
        val value = balance.coerceIn(0.0, 100.0)
        low = minOf(low, (value/5).toInt()*5)
        high = maxOf(high, kotlin.math.ceil(value/5).toInt()*5)
    }

    protected fun finishScale(room: Float, lineHeight: Float): IntProgression {
        if (!zoomed || low > high) {
            low = 0
            high = 100
        } else {
            low = maxOf(0, low - 5)
            high = minOf(100, high + 5)
        }
        val ticks = if (room >= 5*lineHeight) 4 else 2
        val step = listOf(5, 10, 20, 25, 50).first { it*ticks >= high - low }
        low = low / step * step
        high = minOf(100, (high + step - 1) / step * step)
        return low..high step step
    }

    protected fun fractionOfScale(value: Double) = ((value - low) / (high - low)).toFloat().coerceIn(0f, 1f)

    /** Fit both ends first; an interior tick must clear the two neighbouring labels. */
    protected fun labels(c: Canvas, pen: Paint, baseline: Float, times: List<Long>, label: (Long) -> String) {
        if (times.isEmpty()) return
        val gap = host.dp(6)
        pen.textAlign = Paint.Align.LEFT
        pen.color = host.muted
        val end = label(times.last())
        val endWidth = pen.measureText(end)
        val finalX = minOf(position(times.last()) - endWidth/2, axis + widthPx - endWidth).coerceAtLeast(0f)
        var next = 0f
        for (t in times.dropLast(1)) {
            val value = label(t)
            if (value == end) continue
            val size = pen.measureText(value)
            val x = maxOf(axis, position(t) - size/2)
            if (x < next || x + size + gap > finalX) continue
            c.drawText(value, x, baseline, pen)
            next = x + size + gap
        }
        c.drawText(end, finalX, baseline, pen)
    }

    private fun move(at: Double, seconds: Double) {
        span = seconds.coerceIn(minimum, length)
        start = at.coerceIn(range.from.toDouble(), range.to - span)
        invalidate()
    }

    private fun commit() {
        range.start = start
        range.span = span
    }

    protected abstract fun inspect(x: Float, y: Float): Boolean
    protected var pointClick = false
        private set

    private fun tap(x: Float, y: Float) {
        if (!inspect(x, y)) return
        pointClick = true
        try { performClick() } finally { pointClick = false }
    }

    override fun performClick(): Boolean = super.performClick()
    protected abstract fun resetReading()
    protected abstract fun focusTime(): Long

    private fun adjust(action: Int): Boolean {
        if (action == RESTORE) {
            move(range.from.toDouble(), length)
            commit()
            resetReading()
        } else {
            val next = (if (action == ZOOM_IN) span/2 else span*2).coerceIn(minimum, length)
            if (next == span) return false
            val focus = focusTime().takeIf { it in windowStart..windowEnd }?.toDouble() ?: (start + span/2)
            move(focus - next/2, next)
            commit()
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_ZOOM_IN -> adjust(ZOOM_IN)
        KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_ZOOM_OUT -> adjust(ZOOM_OUT)
        KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_0 -> adjust(RESTORE)
        else -> super.onKeyDown(keyCode, event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (span > minimum) info.addAction(AccessibilityNodeInfo.AccessibilityAction(ZOOM_IN, "Ampliar"))
        if (zoomed) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(ZOOM_OUT, "Reduzir"))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(RESTORE, "Mostrar período inteiro"))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        ZOOM_IN, ZOOM_OUT, RESTORE -> adjust(action)
        else -> super.performAccessibilityAction(action, arguments)
    }

    private val slop = ViewConfiguration.get(host).scaledTouchSlop
    @JvmField var downX = 0f
    @JvmField var downY = 0f
    @JvmField var drag = false
    @JvmField var cancelled = false
    private var finger = -1
    private var other = -1
    private var distance = 0f
    private var previousX = 0f
    private var previousTap = -1L
    private var tapX = 0f
    private var tapY = 0f
    private var doubleTap = false
    private val single = object : Runnable {
        override fun run() {
            val owner = host.dockOrNull()
            if (owner == null || owner.dead || owner.pendingTap !== this@ChartGesture ||
                !host.open || !isAttachedToWindow || host.dialog != null || host.prompt) return discardTap()
            // The outgoing page may still be shown, or hidden mid-swipe and
            // about to return. Only a committed change of page abandons the tap.
            if (owner.navigating()) {
                postDelayed(this, 50)
                return
            }
            discardTap()
            if (isShown) tap(tapX, tapY)
        }
    }

    internal fun discardTap() {
        removeCallbacks(single)
        previousTap = -1
        doubleTap = false
        val owner = host.dockOrNull() ?: return
        if (owner.pendingTap === this) {
            owner.pendingTap = null
            owner.invalidate() // wake a plan expiry waiting for this gesture
        }
    }

    private fun finish(cancel: Boolean) {
        if (cancel) {
            discardTap()
            move(range.start, range.span)
        } else commit()
        cancelled = cancel
        if (drag) parent?.requestDisallowInterceptTouchEvent(false)
        drag = false
        finger = -1
        other = -1
    }

    override fun onDetachedFromWindow() {
        finish(true)
        super.onDetachedFromWindow()
    }

    // Rebase on every change of contact, excluding the pointer that is lifting.
    // Pointer indices may be reordered at any MOVE. A pinch cannot finish as a tap.
    private fun rebase(e: MotionEvent, lifted: Int) {
        val remaining = (0 until e.pointerCount).filter { it != lifted }
        if (remaining.isEmpty()) return finish(true)
        val i = remaining.first()
        finger = e.getPointerId(i)
        other = -1
        previousX = e.getX(i)
        if (remaining.size > 1) {
            val j = remaining[1]
            other = e.getPointerId(j)
            previousX = (e.getX(i) + e.getX(j))/2
            distance = hypot(e.getX(i) - e.getX(j), e.getY(i) - e.getY(j))
        }
    }

    private fun track(e: MotionEvent) {
        val i = e.findPointerIndex(finger)
        val j = if (other < 0) -1 else e.findPointerIndex(other)
        if (i < 0 || (other >= 0 && j < 0)) return finish(true)
        var x = e.getX(i)
        if (!drag) {
            val dx = x - downX
            val dy = e.getY(i) - downY
            if (hypot(dx, dy) <= slop) return
            if (abs(dy) >= abs(dx)) return finish(true) // leave the ScrollView in control
            drag = true
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        var next = span
        if (j >= 0) {
            val d = hypot(x - e.getX(j), e.getY(i) - e.getY(j))
            if (distance >= slop && d >= slop) next = (span * distance / d).coerceIn(minimum, length)
            distance = d
            x = (x + e.getX(j))/2
        }
        // Keep the time below the old centroid fixed under the new centroid.
        move(start + fraction(previousX)*span - fraction(x)*next, next)
        previousX = x
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (finger >= 0) finish(true)
                downX = e.x
                downY = e.y
                cancelled = false
                val second = previousTap >= 0 && e.eventTime - previousTap in 0L..ViewConfiguration.getDoubleTapTimeout().toLong() &&
                    hypot(e.x - tapX, e.y - tapY) <= 2*slop
                discardTap()
                doubleTap = second
                rebase(e, -1)
            }
            MotionEvent.ACTION_CANCEL -> finish(true)
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> if (finger >= 0) {
                drag = true
                parent?.requestDisallowInterceptTouchEvent(true)
                rebase(e, if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) e.actionIndex else -1)
            }
            MotionEvent.ACTION_MOVE -> if (finger >= 0) track(e)
            MotionEvent.ACTION_UP -> if (finger >= 0) {
                // UP may be the first sample past slop, or reverse the last MOVE.
                track(e)
                if (finger < 0) return true // lost pointer or vertical scroll cancelled the gesture
                val isTap = !drag && e.getPointerId(0) == finger
                finish(false)
                if (isTap) {
                    when {
                        doubleTap -> adjust(RESTORE)
                        // A first click on a zoomed hour would replace this View before the second DOWN.
                        zoomed -> {
                            host.dock.pendingTap?.discardTap()
                            host.dock.pendingTap = this
                            previousTap = e.eventTime
                            tapX = e.x
                            tapY = e.y
                            postDelayed(single, ViewConfiguration.getDoubleTapTimeout().toLong())
                        }
                        else -> tap(e.x, e.y)
                    }
                }
            }
        }
        return true
    }
}
