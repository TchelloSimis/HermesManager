package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TabWidget
import androidx.appcompat.widget.AppCompatTextView

/** As listas compartilham o ScrollView vertical da Atividade e o reconhecedor do Dock. */
class ActivityPager(
    @JvmField val a: Main,
    multiple: Boolean,
    @JvmField val from: Long,
    @JvmField val until: Long
) : LinearLayout(a) {
    private companion object {
        val LABELS = arrayOf("Conversas", "Agentes", "Rotinas", "Modelos")
    }

    @JvmField val ids = if (multiple) intArrayOf(0, 1, 2, 3) else intArrayOf(0, 2, 3)
    @JvmField val summary: LinearLayout = a.box(false)
    @JvmField val strip: Strip
    @JvmField val pages = FrameLayout(a)
    @JvmField var index = ids.indexOf(a.group).coerceAtLeast(0)
    @JvmField var other = -1
    @JvmField var fraction = 0f
    private var shift = 0
    private val candidates = arrayOfNulls<Page>(ids.size)

    init {
        orientation = VERTICAL
        tag = "activity-pager"
        addView(summary, -1, -2)
        strip = Strip()
        addView(strip, LayoutParams(-1, -2).apply { topMargin = a.dp(12) })
        addView(pages, -1, -2)
        val first = Page(index)
        pages.addView(first, -1, -2)
        bind(first)
    }

    private inner class Page(i: Int) : LinearLayout(a) {
        val selection: ActivityRows.Selection?

        init {
            orientation = VERTICAL
            // O vizinho recebe seu próprio grupo. Só finish(commit) efetiva a troca.
            selection = if (a.scope == Screen.CYCLE && a.p.t == 0L) null
                else ActivityRows.Selection.forGroup(a, from, until, ids[i])
            val body = a.body
            try {
                a.body = this
                if (selection != null) ActivityRows.show(a, selection)
            } finally {
                a.body = body
            }
        }
    }

    private fun bind(page: Page) {
        summary.removeAllViews()
        Screen.summary(a, summary, page.selection, from, until)
        for (i in ids.indices) strip.getChildAt(i).isSelected = i == index
        strip.refresh()
    }

    fun hit(dock: Dock, x: Float, y: Float): Boolean = contains(dock, x, y, strip.top)
    fun inList(dock: Dock, x: Float, y: Float): Boolean = contains(dock, x, y, pages.top)

    private fun contains(dock: Dock, x: Float, y: Float, top: Int): Boolean {
        val bounds = Rect(0, top, width, height)
        dock.offsetDescendantRectToMyCoords(this, bounds)
        return bounds.contains(x.toInt(), y.toInt())
    }

    fun slide(next: Int, progress: Float, width: Int) {
        if (next != other) {
            if (other >= 0) pages.removeView(candidates[other])
            other = next
            if (next >= 0) {
                val incoming = candidates[next] ?: Page(next).also { candidates[next] = it }
                incoming.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                incoming.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
                // Mesmo no fundo de uma lista paginada, revelar as primeiras
                // linhas de um vizinho curto e não uma área vazia.
                val r = Rect()
                a.scroll.offsetDescendantRectToMyCoords(strip, r)
                shift = maxOf(0, a.scroll.scrollY - r.top)
                incoming.translationY = shift.toFloat()
                pages.addView(incoming, -1, -2)
            }
        }
        fraction = progress
        val stride = minOf(width, pages.width + a.dp(40))
        val step = if (next < 0) 0 else Integer.signum(next - index) * stride
        pages.getChildAt(0).translationX = -step * progress
        if (next >= 0) checkNotNull(candidates[next]).translationX = step * (1 - progress)
        strip.refresh()
    }

    fun finish(commit: Boolean) {
        if (commit && other >= 0) {
            val page = checkNotNull(candidates[other])
            val scroll = a.scroll
            val anchor = scroll.scrollY - shift - strip.top
            pages.removeViewAt(0)
            page.translationX = 0f
            page.translationY = 0f
            page.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO
            page.descendantFocusability = FOCUS_AFTER_DESCENDANTS
            index = other
            a.group = ids[index]
            bind(page)
            // O resumo pode mudar de altura ou perder o gráfico. Reposicionar
            // as abas pela âncora visual, respeitando o novo limite de rolagem.
            scroll.addOnLayoutChangeListener(object : OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                                            ol: Int, ot: Int, or: Int, ob: Int) {
                    v.removeOnLayoutChangeListener(this)
                    scroll.scrollTo(0, anchor + strip.top)
                }
            })
        } else {
            if (other >= 0) pages.removeView(candidates[other])
            pages.getChildAt(0).translationX = 0f
        }
        candidates.fill(null)
        fraction = 0f
        other = -1
        strip.refresh()
    }

    /** Uma pílula contínua. O texto não se desloca e só muda de cor dentro dela. */
    inner class Strip : ViewGroup(a) {
        @JvmField val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = a.accent }
        @JvmField val pill = Path()
        @JvmField var columns = 0

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            for (at in ids.indices) {
                val label = object : AppCompatTextView(a) {
                    override fun onDraw(c: Canvas) {
                        val x = left.toFloat()
                        val y = top.toFloat()
                        c.save()
                        c.translate(-x, -y)
                        c.clipOutPath(pill)
                        c.translate(x, y)
                        super.onDraw(c)
                        c.restore()
                        c.save()
                        c.translate(-x, -y)
                        c.clipPath(pill)
                        c.translate(x + totalPaddingLeft, y + totalPaddingTop)
                        val ink = paint.color
                        paint.color = a.bg
                        layout.draw(c)
                        paint.color = ink
                        c.restore()
                    }

                    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(info)
                        info.extras.putCharSequence("AccessibilityNodeInfo.roleDescription", "Aba")
                        val cols = maxOf(1, columns)
                        info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(
                            at / cols, 1, at % cols, 1, false, isSelected
                        )
                    }
                }
                label.text = LABELS[ids[at]]
                label.gravity = Gravity.CENTER
                label.setTextColor(a.fg)
                label.textSize = if (a.narrow()) 13f else 14f
                label.includeFontPadding = false
                label.typeface = Typeface.create(Typeface.DEFAULT, 570, false)
                label.minimumWidth = a.dp(48)
                label.setPadding(a.dp(5), a.dp(4), a.dp(5), a.dp(4))
                a.touch(label, Color.TRANSPARENT, 26) {
                    a.dock.selectGroup(this@ActivityPager, at)
                }
                addView(label)
            }
        }

        fun refresh() {
            invalidate()
            for (i in ids.indices) getChildAt(i).invalidate()
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = TabWidget::class.java.name
            val cols = maxOf(1, columns)
            info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(
                (ids.size + cols - 1) / cols, cols, false, AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE
            )
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            var need = 0
            var widest = 0
            for (i in ids.indices) {
                val v = getChildAt(i)
                v.measure(0, 0)
                need += v.measuredWidth
                widest = maxOf(widest, v.measuredWidth)
            }
            columns = when {
                need <= width -> ids.size
                2 * widest <= width -> 2
                else -> 1
            }
            var height = 0
            for (start in ids.indices step columns) {
                val n = minOf(columns, ids.size - start)
                var row = 0
                var remaining = if (columns == ids.size) width - need else width
                for (j in 0 until n) {
                    val v = getChildAt(start + j)
                    val extra = remaining / (n - j)
                    remaining -= extra
                    val size = if (columns == ids.size) v.measuredWidth + extra else extra
                    v.measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), 0)
                    row = maxOf(row, v.measuredHeight)
                }
                height += row
            }
            setMeasuredDimension(width, height)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            var x = 0
            var y = 0
            var bottom = 0
            for (i in ids.indices) {
                if (i % columns == 0) {
                    x = 0
                    y = bottom
                }
                val v = getChildAt(i)
                v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
                x = v.right
                bottom = maxOf(bottom, v.bottom)
            }
        }

        override fun dispatchDraw(c: Canvas) {
            val start = getChildAt(index)
            val end = if (other < 0) start else getChildAt(other)
            val p = fraction
            val q = 1 - p
            val inset = a.dp(3)
            val stretch = if (start.top == end.top) a.dp(6) * 4 * p * q else 0f
            val left = q * start.left + p * end.left - stretch
            val right = q * start.right + p * end.right + stretch
            val top = q * start.top + p * end.top + inset
            val bottom = q * start.bottom + p * end.bottom - inset
            val radius = (bottom - top) / 2
            pill.rewind()
            pill.addRoundRect(left, top, right, bottom, radius, radius, Path.Direction.CW)
            c.drawPath(pill, fill)
            super.dispatchDraw(c)
        }
    }
}
