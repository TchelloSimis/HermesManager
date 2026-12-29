package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Collections
import java.util.NavigableMap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Consulta do saldo semanal ou das barras da seleção de Atividade. */

class Explore(@JvmField val a: Main, @JvmField val activity: ActivityRows.Selection?) : ChartGesture(a) {
    @JvmField val p: Pace = a.p
    @JvmField val hours = activity != null
    @JvmField val observedFrom = Screen.cycle(p)
    @JvmField val week = !hours && Screen.hasWeek(p)
    @JvmField val from = activity?.period?.from ?: Screen.axisStart(p)
    @JvmField val to = activity?.period?.to ?: if (week) p.reset else maxOf(from + 1, p.t)
    @JvmField val b = Paint(Paint.ANTI_ALIAS_FLAG)
    @JvmField val text = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP,
        if (a.narrow()) 11f else 12f, resources.displayMetrics)
    private val forecast = a.forecast
    @JvmField val usual: NavigableMap<Long, Double> = if (week && forecast != null)
        forecast.usual.subMap(observedFrom, true, to, true) else Collections.emptyNavigableMap()
    @JvmField val future: NavigableMap<Long, DoubleArray> = if (hours || a.stale()) Collections.emptyNavigableMap()
        else Screen.projected(p, forecast)

    @JvmField var selection: LinearLayout? = null
    @JvmField var investigate: TextView? = null
    @JvmField var readout: TextView? = null
    @JvmField var left = 0f
    @JvmField var right = 0f
    @JvmField var top = 0f
    @JvmField var bottom = 0f
    @JvmField var cursor = -1L
    @JvmField var prior = -1L

    init {
        tag = if (hours) "activity-hours" else "plan-graph"
        contentDescription = if (hours) "Consumo por hora. Toque para filtrar a atividade." else "Saldo por instante"
        domain(from, to, if (hours) 4 * 3600L else 3 * 3600L, if (hours) from else observedFrom)
        if (hours) stateDescription = hourState()
        setOnClickListener {
            when {
                cursor < 0 && hours && a.hour >= 0 -> {
                    a.hour = -1
                    a.show()
                }
                cursor < 0 -> list()
                hours && cursor < a.now() -> {
                    val index = ((cursor - from) / 3600).toInt()
                    savedCursor = -1L
                    a.hour = if (a.hour == index) -1 else index
                    a.show()
                }
                else -> read(cursor)
            }
        }
    }

    fun legend(parent: LinearLayout) {
        if (!hours) {
            val items = ArrayList<View>()
            items.add(key("Saldo", 0))
            if (week) items.add(key("Ideal", 3))
            if (usual.size > 1) items.add(key(if (forecast?.usualProvisional == true) "Habitual inicial" else "Habitual", 1))
            if (future.isNotEmpty()) items.add(key(if (forecast?.provisional == true) "Previsão inicial" else "Previsão", 2))
            val available = a.dp(minOf(506, a.width() - if (a.narrow()) 32 else 40))
            val need = items.sumOf { it.measure(0, 0); it.measuredWidth }
            val wrap = need > available
            for (group in items.chunked(if (wrap) 2 else items.size)) {
                val row = a.box(true)
                parent.addView(row, -1, -2)
                for (item in group) if (wrap) a.flex(row, item) else row.addView(item)
            }
        }
        val stack = a.large() || (!hours && a.width() / a.font() < 370)
        val panel = a.box(!stack)
        panel.tag = "plot-selection"
        val reading = a.label("", 14, a.fg)
        reading.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        if (stack) panel.addView(reading, -1, -2) else a.flex(panel, reading)
        if (!hours) {
            val open = ActivityRows.link(a, "Ver dia", R.drawable.ic_chevron_end) {
                if (inCycle(cursor)) Screen.choose(a, Screen.day(cursor))
            }
            panel.addView(open)
            investigate = open
        }
        panel.visibility = GONE
        parent.addView(panel, -1, -2)
        selection = panel
        readout = reading
        val kept = savedCursor
        if (kept >= 0) {
            // A retained week is published before inference. Keep its coordinates,
            // but never display an old forecast in this provisional view.
            if (week && kept > p.t && kept <= to && !a.stale() && a.awaitingProjection()) return
            val valid = when {
                hours -> kept in from until minOf(to, a.now())
                inCycle(kept) -> true
                kept <= p.t -> false
                else -> projectionAt(kept)?.let { savedPoint < 0 || savedPoint == it.key } == true
            }
            // The user may have panned away from the cursor. Don't recenter here.
            if (valid) present(kept) else savedCursor = -1L
        }
    }

    fun inCycle(t: Long): Boolean = t >= observedFrom && t <= p.t

    fun key(name: String, style: Int): View {
        val item = a.box(true)
        item.setPadding(a.dp(5), 0, a.dp(5), 0)
        item.addView(object : View(a) {
            private val keyPath = Path()
            override fun onDraw(canvas: Canvas) {
                val y = height / 2f
                when {
                    style == 0 && observedFrom == p.t -> {
                        text()
                        b.color = a.accent
                        canvas.drawCircle(width / 2f, y, a.dp(4).toFloat(), b)
                    }
                    style == 3 -> dots(canvas, a.dp(2).toFloat(), y, (width - a.dp(2)).toFloat(), y)
                    else -> {
                        stroke(style)
                        val path = keyPath.apply { rewind() }
                        path.moveTo(0f, y)
                        path.lineTo(width.toFloat(), y)
                        canvas.drawPath(path, b)
                    }
                }
            }
        }, a.dp(21), a.dp(12))
        val title = PaceUI.weight(a.label(name, 13, a.muted), 480)
        title.setPadding(a.dp(5), a.dp(2), 0, a.dp(2))
        item.addView(title)
        val type = when (style) {
            0 -> if (observedFrom == p.t) "ponto, primeira leitura do ciclo" else "linha contínua, saldo do plano"
            1 -> "traços longos, dias comparáveis"
            2 -> "linha central e faixa prevista"
            else -> "pontos, ritmo uniforme semanal"
        }
        item.contentDescription = "$name, $type"
        a.touch(item, Color.TRANSPARENT, 14) {
            when (style) {
                3 -> a.explain("Saldo ideal", "${a.percent(Screen.ideal(p, p.t))} na leitura de ${Screen.instant(a, p.t)}.\n\n${Screen.idealDetail(a)}")
                0 -> {
                    val first = if (observedFrom == p.t) "Primeira leitura do ciclo"
                        else "Primeira leitura do ciclo · ${Screen.instant(a, observedFrom)}"
                    a.explain("Saldo do plano", "${a.percent(p.left)} · ${Screen.instant(a, p.t)}\n\n$first")
                }
                else -> Screen.forecast(a)
            }
        }
        return item
    }

    // Os extremos explícitos evitam que a fase de um tracejado encurte a semana.
    fun dots(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float) {
        text()
        b.color = Screen.blend(a.fg, a.bg, .36f)
        val density = resources.displayMetrics.density
        val count = maxOf(1, (hypot(x1 - x0, y1 - y0) / (6 * density)).roundToInt())
        for (i in 0..count) {
            val f = i.toFloat() / count
            c.drawCircle(x0 + f * (x1 - x0), y0 + f * (y1 - y0), 1.45f * density, b)
        }
    }

    fun forecastColor(): Int {
        val last = future.lastEntry() ?: return PaceUI.hot(a)
        return if (last.value[1] >= p.left) a.error else PaceUI.hot(a)
    }

    fun stroke(type: Int) {
        b.reset()
        b.isAntiAlias = true
        b.style = Paint.Style.STROKE
        b.strokeJoin = Paint.Join.ROUND
        b.strokeCap = Paint.Cap.ROUND
        b.color = when (type) {
            1 -> a.muted
            2 -> forecastColor()
            else -> a.accent
        }
        val density = resources.displayMetrics.density
        b.strokeWidth = density * when (type) {
            0 -> 3.5f
            1 -> 2.15f
            else -> 2.9f
        }
        if (type == 1) b.pathEffect = DashPathEffect(floatArrayOf(12 * density, 6 * density), 0f)
    }

    fun x(t: Long): Float = position(t)
    fun y(balance: Double): Float = bottom - (bottom - top) * fractionOfScale(balance)

    fun text() {
        b.reset()
        b.isAntiAlias = true
        b.textSize = text
        b.color = a.muted
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        axes(w, h)
        if (hours) bars(canvas, w, h) else curve(canvas, w, h)
        if (cursor in from..to) {
            text()
            b.color = a.fg
            b.strokeWidth = a.dp(1.4f).toFloat()
            val marker = x(if (hours) cursor + 1800 else cursor)
            if (marker !in left..right) return
            canvas.drawLine(marker, top, marker, bottom, b)
            canvas.drawCircle(marker, top, a.dp(3).toFloat(), b)
        }
    }

    fun hourState(): String {
        val series = activity ?: return ""
        val group = arrayOf("Conversas", "Agentes", "Rotinas", "Modelos")[series.period.filter]
        val reading = if (a.hour < 0) "${series.unit} por hora" else Screen.spoken(describe(from + a.hour * 3600L))
        return "$group. $reading. Ponto na base: sem dados. Traço: zero."
    }

    fun amount(at: Long): Double {
        val series = activity ?: return Double.NaN
        if (at < from || at >= to) return Double.NaN
        return series.amount(series.hours.getOrNull(((at - from) / 3600).toInt()))
    }

    fun bars(c: Canvas, w: Float, h: Float) {
        val series = activity ?: return
        val count = series.hours.size
        val now = a.now()
        var max = 0.0
        // Scale to the bars in view, not an outlier scrolled off screen.
        for (t in from until minOf(windowEnd, now) step 3600L) {
            if (t + 3600 <= windowStart) continue
            val n = amount(t)
            if (n.isFinite()) max = maxOf(n, max)
        }
        val selected = if (cursor >= 0) ((cursor - from) / 3600).toInt() else a.hour
        val contextInk = Screen.contextInk(a, a.panel, a.accent)
        c.save()
        c.clipRect(left, 0f, right, bottom)
        for (i in series.hours.indices) {
            val t = from + 3600L * i
            if (t >= now || t >= windowEnd || t + 3600 <= windowStart) continue
            val n = amount(t)
            val x = x(t + 1800)
            val r = (x(t + 3600) - x(t)) * .38f
            if (!n.isFinite()) {
                b.color = a.muted
                c.drawCircle(x, bottom - a.dp(1.5f), a.dp(1.2f).toFloat(), b)
            } else {
                val height = if (n == 0.0) a.dp(1).toFloat() else maxOf(a.dp(2).toFloat(), (bottom - top) * (n / max).toFloat())
                b.color = if (selected < 0 || selected == i) a.accent else contextInk
                val radius = minOf(r, height / 3)
                c.drawRoundRect(x - r, bottom - height, x + r, bottom, radius, radius, b)
                if (series.partial(series.hours[i])) {
                    b.color = a.fg
                    c.drawCircle(x, bottom - height - a.dp(3), a.dp(1.5f).toFloat(), b)
                }
            }
        }
        c.restore()
        if (selected in series.hours.indices) {
            val center = x(from + selected * 3600L + 1800L)
            if (center in left..right) {
                b.color = a.fg
                val half = a.dp(3).toFloat()
                c.drawRoundRect(center - half, bottom + a.dp(2), center + half, bottom + a.dp(4), half, half, b)
            }
        }
        text()
        val fit = maxOf(1, ((right-left) / (b.measureText("24h") + a.dp(18))).toInt())
        val step = listOf(1, 2, 3, 4, 6, 12, 24).firstOrNull { it * fit * 3600L >= windowEnd - windowStart } ?: 24
        val hours = (0..count step step).map { from + it*3600L }.filter { it in windowStart..windowEnd }
        labels(c, b, h - b.descent(), hours) { if (it == to) "24h" else a.date(it, "H'h'") }
    }

    companion object {
        @JvmStatic fun tick(from: Long, to: Long, i: Int, n: Int): Long {
            if (i == 0) return from
            if (i == n) return to
            val span = to - from
            if (span >= n * 86400L) return from + (span * i / (n * 86400L)) * 86400L
            return from + span * i / n
        }
    }

    fun axes(w: Float, h: Float) {
        text()
        top = if (hours) a.dp(6).toFloat() else b.fontSpacing * .8f
        bottom = h - b.fontSpacing - a.dp(9)
        left = if (hours) b.measureText("24h") * .5f else b.measureText("100%") + a.dp(8)
        right = if (hours) w - left else w - a.dp(7)
        bounds(left, right)
    }

    fun pattern(): String = when {
        windowEnd - windowStart < 300 -> "HH:mm:ss"
        windowEnd - windowStart < 86400 -> "HH:mm"
        zoomed && windowEnd - windowStart < 3 * Pace.DAY -> "dd/MM HH:mm"
        a.large() -> "dd/MM"
        else -> "d MMM"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        axes(w.toFloat(), h.toFloat())
    }

    fun curve(c: Canvas, w: Float, h: Float) {
        b.textAlign = Paint.Align.RIGHT
        val fresh = !a.stale()
        val history = p.used.subMap(observedFrom, true, p.t, true)
        beginScale()
        if (zoomed) {
            include(Screen.ideal(p, windowStart))
            include(Screen.ideal(p, windowEnd))
            for ((t,v) in history) if (t in windowStart-Pace.MAX_GAP..windowEnd+Pace.MAX_GAP) include(100 - v)
            for ((t,v) in usual) if (t in windowStart-3600..windowEnd+3600) include(v)
            if (fresh) for ((t,q) in future) if (t in windowStart-900..windowEnd+900) {
                include(p.left - q[0]); include(p.left - q[2])
            }
        }
        for (i in finishScale(bottom-top, b.fontSpacing)) {
            val py = y(i.toDouble())
            b.color = Screen.blend(a.bg, a.fg, .12f)
            b.strokeWidth = a.dp(.8f).toFloat()
            c.drawLine(left, py, right, py, b)
            b.color = a.muted
            c.drawText(if (i == 100 || zoomed) "$i%" else i.toString(), left - a.dp(6), py - (b.ascent() + b.descent()) / 2, b)
        }
        val pattern = pattern()
        val duration = windowEnd - windowStart
        val days = (duration / 86400).toInt()
        val ticks = if (days > 0) minOf(4, days) else 4
        val times = (0..ticks).map { tick(windowStart, windowEnd, it, ticks) }
        labels(c, b, h - b.descent() - a.dp(1), times) { a.date(it, pattern) }
        c.save()
        c.clipRect(left - a.dp(2), 0f, right + a.dp(2), bottom + a.dp(7))
        val line = Path()
        val fill = Path()
        var last = -1L
        for ((t, used) in history) {
            val px = x(t)
            val py = y(100 - used)
            if (last < 0 || t in p.breaks) {
                if (last >= 0) {
                    fill.lineTo(x(last), bottom)
                    fill.close()
                }
                fill.moveTo(px, bottom)
                line.moveTo(px, py)
                b.color = a.accent
                c.drawCircle(px, py, a.dp(1.8f).toFloat(), b)
            } else line.lineTo(px, py)
            fill.lineTo(px, py)
            last = t
        }
        if (last >= 0) {
            fill.lineTo(x(last), bottom)
            fill.close()
            b.color = Screen.blend(a.bg, a.accent, .095f)
            c.drawPath(fill, b)
        }
        val ref = Path()
        last = -1L
        for ((t, balance) in usual) {
            if (last < 0 || t - last > 3600) ref.moveTo(x(t), y(balance)) else ref.lineTo(x(t), y(balance))
            last = t
        }
        if (week) {
            val first = maxOf(windowStart, p.reset - Pace.WEEK)
            if (first < windowEnd) dots(c, x(first), y(Screen.ideal(p, first)), right, y(Screen.ideal(p, windowEnd)))
        }
        stroke(1)
        c.drawPath(ref, b)
        stroke(0)
        c.drawPath(line, b)
        if (fresh) drawForecast(c)
        text()
        if (fresh) future.lastEntry()?.let {
            b.color = forecastColor()
            c.drawCircle(x(it.key), y(p.left - it.value[1]), a.dp(3).toFloat(), b)
        }
        c.restore()
        if (p.t !in windowStart..windowEnd) return
        val now = x(p.t)
        val balance = y(p.left)
        b.color = a.bg
        c.drawCircle(now, balance, a.dp(6.5f).toFloat(), b)
        b.color = a.accent
        c.drawCircle(now, balance, a.dp(5).toFloat(), b)
    }

    // Um polígono fechado por trecho contínuo mantém a faixa translúcida sem emendas.
    fun drawForecast(c: Canvas) {
        var previous = p.t
        var start = p.t
        for (t in future.keys) {
            if (t - previous > 900) {
                if (previous > p.t) segment(c, start, previous)
                start = t
            }
            previous = t
        }
        if (previous > p.t) segment(c, start, previous)
    }

    fun segment(c: Canvas, first: Long, last: Long) {
        // A origem é só uma âncora visual. A subMap de Screen.projected exclui a leitura.
        val run = future.subMap(first, first != p.t, last, true)
        if (first == last) {
            val q = run[first] ?: return
            text()
            b.color = forecastColor()
            b.strokeWidth = a.dp(2).toFloat()
            c.drawLine(x(first), y(p.left - q[0]), x(first), y(p.left - q[2]), b)
            c.drawCircle(x(first), y(p.left - q[1]), a.dp(3).toFloat(), b)
            return
        }
        val band = Path()
        val line = Path()
        if (first == p.t) {
            band.moveTo(x(p.t), y(p.left))
            line.moveTo(x(p.t), y(p.left))
        }
        for ((at, q) in run) {
            val px = x(at)
            if (at == first) {
                line.moveTo(px, y(p.left - q[1]))
                band.moveTo(px, y(p.left - q[0]))
            } else {
                line.lineTo(px, y(p.left - q[1]))
                band.lineTo(px, y(p.left - q[0]))
            }
        }
        for ((at, q) in run.descendingMap()) band.lineTo(x(at), y(p.left - q[2]))
        band.close()
        text()
        b.color = forecastColor()
        b.alpha = if (a.dark) 61 else 54
        c.drawPath(band, b)
        stroke(2)
        c.drawPath(line, b)
    }

    private fun projectionAt(t: Long): Map.Entry<Long, DoubleArray>? {
        // Never fall back to the floor after the last projected point.
        if (a.stale()) return null
        val high = future.ceilingEntry(t) ?: return null
        val low = future.floorEntry(t)
        val near = if (low != null && t - low.key < high.key - t) low else high
        return near.takeIf { abs(it.key - t) <= 900 }
    }

    // A barra pertence ao grupo e à métrica escolhidos. O plano é uma leitura independente.
    internal fun hourLabel(t: Long, includeUnit: Boolean, compact: Boolean = false): String {
        val series = requireNotNull(activity)
        val now = a.now()
        val row = series.hours.getOrNull(((t - from) / 3600).toInt())
        val amount = when {
            t >= now -> "Hora futura"
            includeUnit -> series.description(a, row)
            row == null -> "Sem dados"
            else -> series.value(a, row, false)
        }
        val end = minOf(t + 3600, to)
        val until = if (end == to) "24:00" else a.date(end, "HH:mm")
        val range = if (compact) a.date(t, "H'h'") else "${a.date(t, "HH:mm")}–$until"
        val measured = if (p.renewal(t, end, now) != null) p.calendarObserved(t / Pace.HOUR, now) else Double.NaN
        val plan = if (measured.isFinite()) "\n${Screen.minimum(a, measured)} do plano" else ""
        return "$range · $amount$plan"
    }

    fun describe(t: Long): String {
        if (activity != null) return hourLabel(t, true)
        var at = t
        val result: String
        if (t <= p.t) {
            val sample = p.used.floorEntry(t)
            if (sample == null || sample.key < observedFrom || t - sample.key > Pace.MAX_GAP) {
                result = "sem leitura"
            } else {
                at = sample.key
                result = "saldo ${a.percent(100 - sample.value)}"
            }
        } else {
            val near = projectionAt(t)
            if (near == null) {
                result = "sem previsão"
            } else {
                at = near.key
                val central = a.number(maxOf(0.0, p.left - near.value[1]))
                result = "Previsão $central% · Faixa ${Screen.interval(a, near.value)}"
            }
        }
        val ideal = Screen.ideal(p, at)
        return "${a.date(at, "dd/MM HH:mm")} · $result" + if (ideal.isFinite()) "\nIdeal · ${a.percent(ideal)}" else ""
    }

    fun read(t: Long) {
        if (t in from..to) reveal(if (hours) t + 1800 else t)
        present(t)
    }

    private fun present(t: Long) {
        cursor = t
        savedCursor = t
        savedPoint = if (!hours && t > p.t) projectionAt(t)?.key ?: -1L else -1L
        val value = if (t < 0) "" else describe(t)
        readout?.text = value
        selection?.visibility = if (t < 0) GONE else VISIBLE
        investigate?.visibility = if (!hours && inCycle(t)) VISIBLE else GONE
        stateDescription = when {
            !hours -> value
            t < 0 -> hourState()
            else -> Screen.spoken(value)
        }
        if (hours) readout?.contentDescription = stateDescription
        invalidate()
        if (!hours && a.hasDock()) a.dock.updateBack()
    }

    fun at(px: Float): Long {
        val t = timeAt(px)
        if (activity != null) return from + 3600 * minOf(activity.hours.size - 1L, (t - from) / 3600)
        return t
    }

    override fun focusTime() = when {
        cursor >= 0 -> if (hours) cursor + 1800 else cursor
        !hours -> p.t
        a.hour >= 0 -> from + a.hour * 3600L + 1800
        else -> -1L
    }

    override fun resetReading() = read(-1)

    override fun inspect(x: Float, y: Float): Boolean {
        val t = at(x)
        // Give the isolated first sample a touch target without inventing a future point.
        val first = !hours && observedFrom == p.t && future.isEmpty() && p.t in windowStart..windowEnd &&
            hypot(x - x(p.t), y - y(p.left)) <= a.dp(12)
        cursor = if (first) p.t else t
        return true
    }

    private fun next(by: Int): Long? {
        if (hours) {
            val hour = if (cursor >= 0) ((cursor - from) / 3600).toInt() else a.hour
            val t = from + 3600L * (if (hour < 0) 0 else hour + by)
            return t.takeIf { it in from until minOf(to, a.now()) }
        }
        if (cursor < 0) return p.t
        val history = p.used.subMap(observedFrom, true, p.t, true)
        return if (by > 0) history.higherKey(cursor) ?: future.higherKey(cursor)
            else future.lowerKey(cursor) ?: history.lowerKey(cursor)
    }

    fun step(by: Int): Boolean {
        read(next(by) ?: return false)
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && cursor >= 0) {
            read(-1)
            return true
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> step(-1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> step(1)
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val forward = next(1) != null
        val backward = next(-1) != null
        info.isScrollable = forward || backward
        if (forward) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (backward) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        val click = when {
            cursor < 0 && hours && a.hour >= 0 -> "Limpar filtro de hora"
            cursor < 0 -> "Escolher horário"
            !hours -> "Consultar saldo"
            a.hour == ((cursor - from) / 3600).toInt() -> "Limpar filtro de hora"
            else -> "Filtrar por hora"
        }
        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, click))
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> step(1)
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> step(-1)
        else -> super.performAccessibilityAction(action, arguments)
    }

    fun list() {
        val points = ArrayList<Long>()
        val labels = ArrayList<String>()
        if (hours) {
            for (t in from until minOf(to, a.now()) step 3600L) {
                points.add(t)
                labels.add(Screen.spoken(hourLabel(t, includeUnit = false, compact = true)))
            }
        } else {
            for (day in Screen.day(observedFrom)..Screen.day(p.t)) {
                val t = maxOf(Screen.start(day), observedFrom)
                points.add(t)
                labels.add(if (observedFrom == p.t) describe(t)
                    else "${a.date(t, "dd/MM")} · ${Screen.Day(p, day, a.now()).summary(a)}")
            }
            if (!a.stale()) for (t in future.keys) {
                if (t == future.lastKey() || (t - p.t) % 21600 == 0L) {
                    points.add(t)
                    labels.add(describe(t))
                }
            }
        }
        val title = when {
            hours -> "Filtrar por hora"
            future.isEmpty() -> "Consumo por dia"
            else -> "Consumo e previsão"
        }
        val dialog = a.alert()
        if (activity == null) dialog.setTitle(title) else {
            val heading = a.box(false)
            heading.setPadding(a.dp(24), a.dp(12), a.dp(24), a.dp(4))
            heading.addView(a.label(title, 18, a.fg).apply { isAccessibilityHeading = true }, -1, -2)
            heading.addView(a.label(activity.unit, 14, a.muted), -1, -2)
            dialog.setCustomTitle(heading)
        }
        a.showDialog(dialog.setItems(labels.toTypedArray()) { _, i ->
            cursor = points[i]
            performClick()
        }.setNegativeButton("Fechar", null).create())
    }
}
