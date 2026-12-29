package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.TypedValue
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import java.util.TreeMap
import kotlin.math.abs
import kotlin.math.roundToInt

/** Two independent allowances. Selecting a window affects only the Plan page. */
object FivePanel {
    private const val WINDOW = 18_000L
    private const val STEP = 300L
    private const val AGE = 15 * 60L

    private fun start(f: FiveHour.Result) = maxOf(f.cycleStart, f.reset - WINDOW)

    @JvmStatic fun present(a: Main): Boolean {
        val f = a.five ?: return false
        val now = a.now()
        return a.linked() && a.s.planProvider != "none" && f.at <= now && now < f.reset &&
            f.reset - f.at in 1..WINDOW
    }

    @JvmStatic fun draw(a: Main): Boolean {
        val f = a.five ?: return false
        if (!present(a)) return false
        val p = a.p
        val week = p.t > 0 && p.reset > a.now() && p.t <= a.now() && Screen.hasWeek(p)
        val short = a.shortSelected || !week
        val stale = f.stale || a.now() - f.at > AGE
        val compact = a.narrow() || a.large()
        val pad = a.dp(if (compact) 10 else 14)
        val room = a.dp(minOf(506, a.width() - if (a.narrow()) 32 else 40))
        val captionWidth = PaceUI.weight(a.label("Semana", 15, a.fg), 620).paint.measureText("Semana")
        val stack = week && (room - a.dp(4)) / 2 < captionWidth + a.dp(6) + 2 * pad
        a.space(10)
        val tabs = a.box(!stack).apply { tag = "allowances" }
        fun add(isShort: Boolean, caption: String, left: Double, at: Long, reset: Long, old: Boolean) {
            val selected = short == isShort
            val ink = if (old) a.muted else if (left <= 0.0) a.error else if (selected) a.accent else a.fg
            val tile = a.box(false).apply {
                tag = if (isShort) "five-limit" else "week-limit"
                setPadding(pad, a.dp(7), pad, a.dp(8))
                isSelected = selected
                gravity = Gravity.TOP
            }
            val radius = a.dp(24).toFloat()
            val near = if (selected || !week) radius else a.dp(8).toFloat()
            val start = if (isShort) radius else near
            val end = if (isShort) near else radius
            val surface = if (!selected) a.panel else if (week) a.soft else a.tint
            val shape = GradientDrawable().apply {
                setColor(surface)
                cornerRadii = if (stack) floatArrayOf(start,start,start,start,end,end,end,end)
                    else floatArrayOf(start,start,end,end,end,end,start,start)
            }
            tile.background = RippleDrawable(ColorStateList.valueOf((ink and 0xffffff) or 0x20000000),shape,null)
            tile.addView(PaceUI.weight(a.label(caption, 15, ink), 620), -1, -2)
            val amount = "${a.number(left)}%"
            val large = PaceUI.weight(a.label(amount, if (week && !stack) 38 else 44, ink), 660)
            large.letterSpacing = -.04f
            large.setSingleLine(true)
            large.setHorizontallyScrolling(false)
            large.setPadding(0, 0, 0, 0)
            large.setAutoSizeTextTypeUniformWithConfiguration(18, if (week && !stack) 40 else 46, 1, TypedValue.COMPLEX_UNIT_SP)
            tile.addView(large, -1, a.dp(if (a.large()) 58 else 50))
            tile.addView(object : View(a) {
                override fun onDraw(c: Canvas) {
                    val h = height.toFloat()
                    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Screen.blend(surface, ink, .22f) }
                    c.drawRoundRect(0f,0f,width.toFloat(),h,h,h,paint)
                    if (left > 0) {
                        paint.color = ink
                        c.drawRoundRect(0f,0f,(width*left/100).toFloat().coerceIn(1f,width.toFloat()),h,h,h,paint)
                    }
                }
            }, -1, a.dp(7))
            PaceUI.gap(a, tile, 4)
            val time = a.date(reset, if (Screen.day(a.now()) == Screen.day(reset)) "'hoje às' HH:mm" else "EEE, HH:mm")
            val whenRead = a.date(at, if (Screen.day(a.now()) == Screen.day(at)) "HH:mm" else "dd/MM HH:mm")
            val clock = if (Screen.day(a.now()) == Screen.day(reset)) a.date(reset, "'às' HH:mm") else time
            val separator = if (week && !stack && a.large()) "\n" else " "
            val note = if (old) "Leitura antiga · $whenRead" else "Renova$separator$clock"
            val stamp = a.label(note, 13, if (old) a.error else a.fg)
            tile.addView(stamp, -1, -2)
            tile.contentDescription = "$caption. $amount restantes às $whenRead. ${if (old) "Leitura desatualizada. " else ""}Renova $time."
            if (week) {
                tile.isFocusable = true
                tile.setOnClickListener {
                    if (!selected && present(a) && a.page == 0) {
                        // Main.show saves the old pane's scroll offset before rebuilding the Plan.
                        a.scroll.scrollTo(0, 0)
                        a.selectShort(isShort)
                    }
                }
            } else tile.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            // The parent wraps its height: MATCH_PARENT here would let the 1px spacer size both tiles.
            if (stack) tabs.addView(tile, -1, -2) else a.flex(tabs, tile)
        }
        add(true,"5 horas",f.left,f.at,f.reset,stale)
        if (week) {
            tabs.addView(View(a), if (stack) 1 else a.dp(4), if (stack) a.dp(4) else 1)
            add(false,"Semana",p.left,p.t,p.reset,a.stale())
        }
        a.body.addView(tabs,-1,-2)
        if (!short) return false
        val now = a.now()
        val forecast = TreeMap<Long, DoubleArray>()
        if (!stale && f.left > 0) forecast.putAll(f.future.subMap(now, false, f.reset, true))
        val last = forecast.lastEntry()
        val summary = when {
            stale -> "Renova às ${a.date(f.reset, "HH:mm")}"
            f.left <= 0 -> "Limite atingido"
            last == null -> "Sem previsão"
            last.value[1] <= 0 -> "Pode acabar antes da renovação"
            last.key == f.reset -> "Sobra prevista de ${a.number(last.value[1])}%"
            else -> "${a.number(last.value[1])}% previstos às ${a.date(last.key,"HH:mm")}"
        }
        val risk = !stale && (f.left <= 0 || last?.value?.get(1) == 0.0)
        val primary = a.label(summary, if (a.narrow()) 18 else 20, when {
            risk -> a.error
            stale || last == null -> a.muted
            else -> a.fg
        })
        primary.tag = "five-outlook"
        primary.setPadding(0, a.dp(12), 0, a.dp(2))
        a.body.addView(primary, -1, -2)
        val readout = a.label("", 14, a.fg).apply {
            tag = "five-reading"
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, a.dp(6), 0, a.dp(2))
        }
        val plot = ShortChart(a, f, forecast, readout, stale)
        a.body.addView(plot, -1, a.dp(if (a.large()) 188 else if (a.narrow()) 160 else 184))
        plot.legend(room)
        a.body.addView(readout, -1, -2)
        if (stale && !a.busy) Controls.command(a,"Sincronizar agora",false) { a.request("sync") }
        a.space(8)
        ActivityRows.shortRanking(a, start(f), f.at + 1)
        return true
    }

    private class ShortChart(
        val a: Main, val data: FiveHour.Result, val projected: TreeMap<Long, DoubleArray>,
        val note: TextView, val stale: Boolean
    ) : ChartGesture(a) {
        private val start = FivePanel.start(data)
        private val history = data.history.subMap(start, true, data.at, true)
        private val usual = data.usual.subMap(start, true, data.reset, false)
        // Only readings and actual targets are selectable. Never extend a forecast to the reference line.
        private val points = TreeMap(history).apply {
            for ((t, v) in projected) put(t, v[1])
        }
        private var cursor = data.at
        private var axis = 0f
        private var end = 0f
        private val d = resources.displayMetrics.density
        private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val dash = DashPathEffect(floatArrayOf(9*d, 5*d), 0f)
        private val forecastInk = if (projected.lastEntry()?.value?.get(1) == 0.0) a.error else PaceUI.hot(a)

        init {
            tag = "five-chart"
            domain(start, data.reset, 6 * STEP)
            pick(savedCursor.takeIf { it in points } ?: data.at)
        }

        override fun resetReading() = pick(data.at)
        override fun focusTime() = cursor

        override fun inspect(x: Float, y: Float): Boolean {
            val t = timeAt(x)
            val lo = points.floorKey(t) ?: return false
            val hi = points.ceilingKey(t) ?: return false
            val next = if (t - lo <= hi - t) lo else hi
            if (next !in windowStart..windowEnd || abs(next - t) > STEP / 2) return false
            pick(next)
            return true
        }

        private fun pick(next: Long) {
            if (next !in points) return
            if (contentDescription != null) reveal(next)
            if (cursor == next && contentDescription != null) return
            cursor = next
            savedCursor = if (next == data.at) -1L else next
            val balance = points.getValue(cursor)
            val type = if (cursor > data.at) "Previsão" else "Leitura"
            val stamp = a.date(cursor, "HH:mm")
            // The engine bins by elapsed phase, not by the nearest sample or by UTC bucket.
            val phase = start + (cursor - start) / STEP * STEP
            val reference = usual[phase]
            val habitual = when {
                reference != null -> "Habitual ${a.number(reference)}%"
                usual.isNotEmpty() -> "Sem habitual neste ponto"
                else -> null
            }
            val comparison = when {
                habitual == null -> ""
                reference == null -> "\n$habitual"
                else -> {
                    val diff = balance - reference
                    val delta = when {
                        abs(diff) < .05 -> "mesmo saldo"
                        diff > 0 -> "${a.number(diff)} p.p. acima"
                        else -> "${a.number(-diff)} p.p. abaixo"
                    }
                    "\n$habitual · $delta"
                }
            }
            val q = projected[cursor]
            val minutes = (cursor - data.at) / 60
            val range = q?.let { "${a.number(it[0])}%–${a.number(it[2])}%" }
            // Only a score for this exact lead describes the selected forecast.
            val score = if (q == null) null else data.scores.firstOrNull { it.minutes.toLong() == minutes }
            fun pp(v: Double) = if (v > 0 && v < .05) "<0,1" else a.fmt(v)
            val error = if (score == null) "" else "\nErro absoluto médio · ${pp(score.mae)} p.p."
            val detail = if (score == null) "" else {
                val count = if (score.count == 1) "1 comparação" else "${score.count} comparações"
                val cycles = if (score.cycles == 1) "1 ciclo" else "${score.cycles} ciclos"
                ". Linear ${pp(score.baseline)} p.p. · $count em $cycles"
            }
            val lead = if (q == null) "" else ". +$minutes min · ${data.sources[cursor] ?: data.source}"
            val reading = "$stamp · $type ${a.number(balance)}%"
            val full = reading + (range?.let { " · Faixa $it" } ?: "") + comparison + error
            contentDescription = "Saldo de 5 horas. $full$detail$lead"
            // The selected allowance already shows the last balance. Keep the full
            // comparison and the exact lead in the chart's accessible description.
            note.text = buildString {
                if (cursor == data.at) {
                    if (!stale) append("Leitura às $stamp")
                } else append(reading)
                if (range != null) append(" ($range)")
                if (habitual != null) {
                    if (isNotEmpty()) append(if (range == null && !a.large()) " · " else "\n")
                    append(habitual)
                }
                if (score != null) {
                    append(if (habitual == null || a.large()) "\n" else " · ")
                    append("Erro médio ${pp(score.mae)} p.p.")
                }
            }
            note.visibility = if (note.text.isEmpty()) GONE else VISIBLE
            invalidate()
        }

        private fun dots(canvas: Canvas, x0: Float, y0: Float, x1: Float, y1: Float) {
            pen.color = a.muted
            val count = maxOf(1, ((x1-x0) / (6*d)).roundToInt())
            for (i in 0..count) {
                val u = i.toFloat() / count
                canvas.drawCircle(x0 + u*(x1-x0), y0 + u*(y1-y0), 1.2f*d, pen)
            }
        }

        private fun ring(c: Canvas, x: Float, y: Float, radius: Float) {
            pen.color = forecastInk
            c.drawCircle(x, y, radius, pen)
            pen.color = a.bg
            c.drawCircle(x, y, radius*.48f, pen)
        }

        fun legend(room: Int) {
            val keys = mutableListOf<View>()
            fun key(name: String, description: String, swatch: (Canvas, Float, Float) -> Unit) {
                val item = a.box(true)
                item.contentDescription = "$name, $description"
                item.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
                item.addView(object : View(a) {
                    override fun onDraw(canvas: Canvas) {
                        pen.reset()
                        pen.isAntiAlias = true
                        pen.strokeCap = Paint.Cap.ROUND
                        swatch(canvas, width.toFloat(), height/2f)
                    }
                }, a.dp(20), a.dp(14))
                val label = a.label(name, 13, a.muted)
                label.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                label.setPadding(a.dp(4), a.dp(2), a.dp(6), a.dp(2))
                item.addView(label)
                item.measure(0, 0)
                keys.add(item)
            }
            key("Saldo", "leituras do ciclo, linha contínua") { c,w,y ->
                pen.color = a.accent
                pen.strokeWidth = 3*d
                c.drawLine(2*d,y,w-2*d,y,pen)
            }
            key("Ideal", "referência de ritmo uniforme, pontilhada") { c,w,y -> dots(c,2*d,y,w-2*d,y) }
            if (usual.isNotEmpty()) key("Habitual", "mediana de ciclos anteriores, tracejada") { c,w,y ->
                pen.color = a.muted
                pen.strokeWidth = 2*d
                c.drawLine(d,y,8*d,y,pen)
                c.drawLine(13*d,y,w-d,y,pen)
            }
            if (projected.isNotEmpty()) key("Previsão", "traços curtos com faixa de saldo") { c,w,y ->
                pen.color = forecastInk
                pen.strokeWidth = 2.5f*d
                pen.pathEffect = shortDash
                c.drawLine(d, y, w-d, y, pen)
                pen.pathEffect = null
            }
            val cols = when {
                keys.sumOf { it.measuredWidth } <= room -> keys.size
                keys.maxOf { it.measuredWidth } * 2 <= room -> 2
                else -> 1
            }
            for (group in keys.chunked(cols)) {
                val row = a.box(true)
                for (item in group) {
                    if (cols < keys.size) a.flex(row, item) else row.addView(item)
                }
                a.body.addView(row, -1, -2)
            }
        }

        private fun x(t: Long) = position(t)

        override fun onDraw(canvas: Canvas) {
            pen.reset()
            pen.isAntiAlias = true
            pen.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
            axis = pen.measureText("100%") + 9*d
            end = width - 7*d
            bounds(axis, end)
            val textHeight = pen.descent() - pen.ascent()
            val top = textHeight/2 + 2*d
            val bottom = height - textHeight*1.5f - 6*d
            if (end <= axis || bottom <= top) return
            fun y(v: Double) = bottom - (bottom-top)*fractionOfScale(v)
            fun ideal(t: Long) = 100.0 * (data.reset - t) / (data.reset - start)
            beginScale()
            if (zoomed) {
                include(ideal(windowStart))
                include(ideal(windowEnd))
                for ((t,v) in history) if (t in windowStart-AGE..windowEnd+AGE) include(v)
                for ((t,v) in usual) if (t in windowStart-STEP..windowEnd+STEP) include(v)
                for ((t,q) in projected) if (t in windowStart-STEP..windowEnd+STEP) {
                    include(q[0]); include(q[2])
                }
            }
            pen.textAlign = Paint.Align.RIGHT
            for (p in finishScale(bottom-top, textHeight)) {
                val py = y(p.toDouble())
                pen.color = a.muted
                canvas.drawText(if (p==100 || zoomed) "$p%" else "$p", axis-7*d, py-(pen.ascent()+pen.descent())/2, pen)
                pen.strokeWidth = d
                pen.color = Screen.blend(a.bg,a.muted,.20f)
                canvas.drawLine(axis,py,end,py,pen)
            }
            val duration = windowEnd - windowStart
            val ticks = if (duration >= WINDOW) 5 else if (duration >= 3600) 4 else 2
            val times = (0..ticks).map { windowStart + duration*it/ticks }
            labels(canvas, pen, height - pen.descent() - d, times) {
                a.date(it, if (duration < 300) "HH:mm:ss" else "HH:mm")
            }
            canvas.save()
            canvas.clipRect(axis - 2*d, 0f, end + 2*d, bottom + 7*d)
            dots(canvas, axis, y(ideal(windowStart)), end, y(ideal(windowEnd)))
            pen.strokeCap = Paint.Cap.ROUND
            pen.strokeJoin = Paint.Join.ROUND
            // One path per series keeps dash phase continuous across five-minute samples.
            fun curve(series: java.util.NavigableMap<Long, Double>, habitual: Boolean) {
                path.rewind()
                pen.color = if (habitual) a.muted else a.accent
                var prev = 0L
                for ((t,v) in series) {
                    val join = if (habitual) t-prev == STEP else t !in data.gaps && t-prev <= AGE
                    if (prev == 0L || !join) {
                        path.moveTo(x(t),y(v))
                        canvas.drawCircle(x(t),y(v),if (habitual) 1.7f*d else 2.5f*d,pen)
                    } else path.lineTo(x(t),y(v))
                    prev = t
                }
                pen.style = Paint.Style.STROKE
                pen.strokeWidth = if (habitual) 2*d else 3*d
                if (habitual) pen.pathEffect = dash
                canvas.drawPath(path,pen)
                pen.pathEffect = null
                pen.style = Paint.Style.FILL
            }
            curve(usual,true)
            curve(history,false)
            // Same visual grammar as the week. Never bridge an unsupported lead.
            var prev = data.at
            var first = data.at
            for (t in projected.keys) {
                if (t - prev != STEP) {
                    if (prev > data.at) forecastSegment(canvas, first, prev, top, bottom)
                    first = t
                }
                prev = t
            }
            if (prev > data.at) {
                forecastSegment(canvas, first, prev, top, bottom)
                pen.color = forecastInk
                canvas.drawCircle(x(prev), y(projected.getValue(prev)[1]), 3*d, pen)
            }
            canvas.restore()
            if (cursor !in windowStart..windowEnd) return
            val current = points[cursor] ?: return
            val cx = x(cursor)
            val cy = y(current)
            pen.color = a.muted
            pen.strokeWidth = d
            canvas.drawLine(cx,top,cx,bottom,pen)
            pen.color = a.bg
            canvas.drawCircle(cx,cy,6.5f*d,pen)
            if (cursor > data.at) ring(canvas,cx,cy,5*d) else {
                pen.color = a.accent
                canvas.drawCircle(cx,cy,4.5f*d,pen)
            }
        }

        private val band = Path()
        private val shortDash = DashPathEffect(floatArrayOf(5*d, 5*d), 0f)

        private fun forecastSegment(c: Canvas, first: Long, last: Long, top: Float, bottom: Float) {
            fun y(v: Double) = bottom - (bottom-top) * fractionOfScale(v)
            pen.color = forecastInk
            if (first == last) {
                val q = projected.getValue(first)
                pen.strokeWidth = 2*d
                c.drawLine(x(first), y(q[0]), x(first), y(q[2]), pen)
                c.drawCircle(x(first), y(q[1]), 3*d, pen)
                return
            }
            val run = projected.subMap(first, first != data.at, last, true)
            path.rewind()
            band.rewind()
            if (first == data.at) {
                band.moveTo(x(first), y(data.left))
                path.moveTo(x(first), y(data.left))
            }
            for ((t,q) in run) {
                if (t == first) {
                    band.moveTo(x(t), y(q[0]))
                    path.moveTo(x(t), y(q[1]))
                } else {
                    band.lineTo(x(t), y(q[0]))
                    path.lineTo(x(t), y(q[1]))
                }
            }
            for ((t,q) in run.descendingMap()) band.lineTo(x(t),y(q[2]))
            band.close()
            pen.alpha = if (a.dark) 61 else 54
            c.drawPath(band, pen)
            pen.alpha = 255
            pen.style = Paint.Style.STROKE
            pen.strokeWidth = 2.9f*d
            pen.pathEffect = shortDash
            c.drawPath(path, pen)
            pen.pathEffect = null
            pen.style = Paint.Style.FILL
        }

        override fun performClick(): Boolean {
            if (!pointClick) resetReading()
            super.performClick()
            return true
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isScrollable = points.size > 1
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "Voltar à última leitura"))
            if (points.lowerKey(cursor) != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            if (points.higherKey(cursor) != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        }

        override fun performAccessibilityAction(action: Int, args: Bundle?): Boolean {
            val t = when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> points.lowerKey(cursor)
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> points.higherKey(cursor)
                else -> return super.performAccessibilityAction(action, args)
            } ?: return false
            pick(t)
            return true
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
            val t = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> points.lowerKey(cursor)
                KeyEvent.KEYCODE_DPAD_RIGHT -> points.higherKey(cursor)
                else -> return super.onKeyDown(keyCode, event)
            } ?: return false
            pick(t)
            return true
        }
    }
}
