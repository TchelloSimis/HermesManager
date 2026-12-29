package br.com.tchello.pace

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Native layouts shared by the session summary and its drill-downs. */
object SessionViews {
    @JvmStatic fun action(target: View) {
        target.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(v: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(v, info)
                info.className = Button::class.java.name
            }
        }
    }

    class Fold(a: Main) : View(a) {
        private var showingLess = false

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundResource(R.drawable.ic_expand_more)
            backgroundTintList = ColorStateList.valueOf(a.fg)
        }

        fun expanded(button: View, open: Boolean) {
            button.stateDescription = if (open) "Expandido" else "Recolhido"
            if (showingLess == open) return
            showingLess = open
            animate().cancel()
            // The optical centres differ. Land on the actual up/down artwork,
            // retaining the current angle if the user reverses mid-turn.
            setBackgroundResource(if (open) R.drawable.ic_expand_less else R.drawable.ic_expand_more)
            if (isLaidOut && ValueAnimator.areAnimatorsEnabled()) {
                rotation += if (open) -180f else 180f
                animate().rotation(0f).setDuration(180).start()
            } else rotation = 0f
        }
    }

    private fun TextView.textWidth() = paint.measureText(text.toString())

    // A long title wraps in the space left by the number. Move only wide
    // values below it, using the list's actual width rather than the screen.
    internal fun rankLine(a: Main, title: TextView, value: TextView): LinearLayout {
        val line = object : LinearLayout(a) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val room = MeasureSpec.getSize(widthMeasureSpec)
                val stack = value.textWidth() + a.dp(12) > room * .4f
                orientation = if (stack) VERTICAL else HORIZONTAL
                val params = title.layoutParams as LinearLayout.LayoutParams
                params.width = if (stack) MATCH_PARENT else 0
                params.weight = if (stack) 0f else 1f
                params.marginEnd = if (stack) 0 else a.dp(12)
                params.resolveLayoutDirection(layoutDirection)
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        line.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        line.isBaselineAligned = false
        line.addView(title, MATCH_PARENT, WRAP_CONTENT)
        line.addView(value, WRAP_CONTENT, WRAP_CONTENT)
        return line
    }

    // Measure at the actual font scale and final weights. Stack rather than truncate.
    @JvmStatic fun pair(a: Main, label: TextView, value: TextView): LinearLayout {
        val line = object : LinearLayout(a) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
                val stack = label.textWidth() + value.textWidth() + a.dp(14) > available
                orientation = if (stack) VERTICAL else HORIZONTAL
                value.gravity = (if (stack) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        line.isScreenReaderFocusable = true
        line.isBaselineAligned = false
        line.gravity = Gravity.CENTER_VERTICAL
        line.addView(label, WRAP_CONTENT, WRAP_CONTENT)
        line.addView(value, MATCH_PARENT, WRAP_CONTENT)
        return line
    }

    @JvmStatic fun switcher(a: Main, left: TextView, right: TextView): LinearLayout {
        val options = arrayOf(left, right)
        val group = object : LinearLayout(a) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val room = MeasureSpec.getSize(widthMeasureSpec) - a.dp(40)
                val stack = left.textWidth() + right.textWidth() > room
                val equal = 2 * maxOf(left.textWidth(), right.textWidth()) <= room
                orientation = if (stack) VERTICAL else HORIZONTAL
                for (option in options) {
                    val params = option.layoutParams as LinearLayout.LayoutParams
                    params.width = if (stack) MATCH_PARENT else 0
                    params.weight = when {
                        stack -> 0f
                        equal -> 1f
                        else -> option.textWidth() + a.dp(20)
                    }
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }
        group.isBaselineAligned = false
        for (option in options) {
            option.gravity = Gravity.CENTER
            action(option)
            group.addView(option, MATCH_PARENT, WRAP_CONTENT)
        }
        return group
    }

    @JvmStatic fun surface(a: Main, color: Int, first: Boolean, last: Boolean): GradientDrawable {
        val top = a.dp(if (first) 20 else 4).toFloat()
        val base = a.dp(if (last) 20 else 4).toFloat()
        return a.shape(color, 4).apply {
            cornerRadii = floatArrayOf(top, top, top, top, base, base, base, base)
        }
    }

    // Fraction of the displayed session total, not a second plan percentage.
    @JvmStatic fun bar(a: Main, value: Double, max: Double): View = object : View(a) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            if (!(value > 0 && max > 0)) return
            fill.color = a.accent
            val end = (width * (value / max).coerceAtMost(1.0)).toFloat()
            val r = height / 2f
            canvas.drawRoundRect(0f, 0f, end, height.toFloat(), r, r, fill)
        }
    }
}
