package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Um único gráfico navegável, com controles alternativos de 48 dp e seletor de data nativo. */
class CalendarGrid(@JvmField val a: Main, @JvmField val first: Long, @JvmField val today: Long) : View(a) {
    @JvmField val days: Array<Screen.Day>
    @JvmField val intervals = LongArray(91)
    @JvmField val measured: Boolean
    private val earliest = Screen.earliest(a)
    private val visible = intervals.indices.filter { first + it in earliest..today }
    private val peak: Double
    @JvmField var collected = 0L
    @JvmField val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    @JvmField var step = 0f
    @JvmField var left = 0f
    @JvmField var top = 0f
    @JvmField var row = 0f
    @JvmField var downX = 0f
    @JvmField var downY = 0f
    @JvmField var tapped = -1

    init {
        val now = a.now()
        days = Array(intervals.size) { Screen.Day(a.p, first + it, now) }
        measured = visible.any { days[it].count > 0 }
        if (!measured) {
            a.s.db.rawQuery("SELECT collected FROM pace2 WHERE single=1", null).use { c ->
                if (c.moveToFirst()) collected = c.getLong(0)
            }
            // Uma fonte por dia. O arquivo pode repetir trabalho já presente na contabilidade.
            load(ActivityRows.accounting(a.s.db))
            load(ActivityRows.assistant(a.s.db))
        }
        peak = visible.maxOfOrNull(::valueAt) ?: -1.0
        isFocusable = true
        val title = if (measured) "Consumo diário do plano" else "Intervalos de atividade por dia"
        contentDescription = "$title. Setas para navegar; toque para abrir o seletor de data."
        val i = (a.day - first).toInt()
        if (i in days.indices && a.scope == Screen.DAY) {
            val value = when {
                measured && days[i].count > 0 -> a.percent(days[i].total)
                measured -> days[i].summary(a)
                intervals[i] == 0L -> "Sem registros"
                else -> ActivityRows.count(intervals[i]) + if (intervals[i] == 1L) " intervalo" else " intervalos"
            }
            val suffix = coverage(i)?.let { " · $it" }.orEmpty()
            stateDescription = "${a.date(Screen.start(a.day), "EEEE d MMMM")} · $value$suffix"
        }
        setOnClickListener {
            if (tapped >= 0) {
                val day = first + tapped
                tapped = -1
                Screen.choose(a, day)
            } else Screen.period(a)
        }
    }

    private fun load(source: String) {
        if (source.isEmpty()) return
        val set = ActivityRows.SetOfRows(source, Screen.start(first), Screen.start(first + days.size), 1, false)
        val counts = LongArray(days.size)
        val sql = "SELECT ${set.first},${set.last},count(*)${set.where} GROUP BY 1,2"
        a.s.db.rawQuery(sql, set.args).use { c ->
            while (c.moveToNext()) {
                val day = Screen.day(c.getLong(0))
                if (day == Screen.day(c.getLong(1))) counts[(day - first).toInt()] += c.getLong(2)
            }
        }
        for (i in days.indices) if (intervals[i] == 0L) intervals[i] = counts[i]
    }

    private fun valueAt(i: Int): Double = when {
        measured -> if (days[i].count > 0) days[i].total else -1.0
        intervals[i] > 0 -> intervals[i].toDouble()
        else -> -1.0
    }

    private fun heat(value: Double): Int {
        // Preserve um tom próprio para zero e reserve a cor plena para os picos,
        // mesmo quando o arredondamento dos canais RGB apagaria a diferença.
        val intensity = when {
            value == 0.0 -> .08f
            value == peak -> 1f
            else -> .18f + .78f * (value / peak).toFloat()
        }
        return Screen.blend(Screen.blend(a.bg, a.tint, .8f), a.accent, intensity)
    }

    private fun issue(i: Int) = if (measured) days[i].issue else days[i].boundary(a.s.epoch, collected)

    fun partial(i: Int) = valueAt(i) >= 0 && issue(i) != null

    private fun renewed(i: Int) = measured && valueAt(i) >= 0 && days[i].renewal != null && !partial(i)

    internal fun coverage(i: Int): String? {
        val day = days[i]
        if (valueAt(i) < 0 && !(measured && day.plateau != null)) return null
        if (!measured) return day.note(issue(i), collected) { a.date(it, "HH:mm") }?.let { "Intervalos · $it" }
        val note = day.note { a.date(it, "HH:mm") } ?: return null
        return if (day.issue != null && day.complete < day.closed) "$note\n${day.coverage()}" else note
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
        left = maxOf(paint.measureText("Dom"), paint.measureText("Qua")) + a.dp(10)
        top = paint.fontSpacing + a.dp(8)
        step = (w - left) / 13f
        row = maxOf(step, paint.fontSpacing * .62f)
        setMeasuredDimension(w, (top + 7 * row).roundToInt())
    }

    // Legenda e grade usam o mesmo perímetro, fechado com pontos equidistantes.
    @JvmOverloads fun tile(c: Canvas, x: Float, y: Float, radius: Float, value: Double, partial: Boolean,
                           selected: Boolean, renewed: Boolean = false) {
        val density = resources.displayMetrics.density
        val r = if (selected) radius - 1.8f * density else radius
        if (r <= 0f) return
        val corner = r * .32f
        paint.style = Paint.Style.FILL
        if (value >= 0) {
            val fill = heat(value)
            paint.color = fill
            c.drawRoundRect(x - r, y - r, x + r, y + r, corner, corner, paint)
            if (partial) {
                paint.color = Screen.mark(a, fill)
                val dot = minOf(1.05f * density, r * .15f)
                val edge = r - dot * 1.25f
                val path = Path()
                path.addRoundRect(x - edge, y - edge, x + edge, y + edge, corner, corner, Path.Direction.CW)
                val pm = PathMeasure(path, true)
                val n = 4 * maxOf(2, (pm.length / (16 * dot)).roundToInt())
                val point = FloatArray(2)
                for (j in 0 until n) {
                    pm.getPosTan(j * pm.length / n, point, null)
                    c.drawCircle(point[0], point[1], dot, paint)
                }
            } else if (renewed) {
                paint.color = Screen.mark(a, fill)
                c.drawCircle(x + .51f * r, y - .51f * r, .29f * r, paint)
            }
        } else {
            paint.color = Screen.contextInk(a, a.bg, a.muted)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = density
            c.drawRoundRect(x - r + density, y - r + density, x + r - density, y + r - density, corner, corner, paint)
        }
        if (selected) {
            val edge = radius + .25f * density
            paint.style = Paint.Style.STROKE
            paint.color = a.fg
            paint.strokeWidth = 1.65f * density
            c.drawRoundRect(x - edge, y - edge, x + edge, y + edge, edge * .4f, edge * .4f, paint)
        }
        paint.style = Paint.Style.FILL
    }

    fun legend() {
        if (peak < 0) {
            a.space(12)
            return
        }
        val minimum = if (measured) 0.0 else 1.0
        val samples = (0..4).map {
            val v = minimum + (peak - minimum) * (it / 4.0)
            if (measured) v else Math.round(v).toDouble()
        }.distinct()
        val maximum = when {
            !measured -> if (peak == 1.0) "1 intervalo" else "${ActivityRows.count(peak.toLong())} intervalos"
            peak > 0 && peak < .05 -> a.percent(peak)
            else -> "${a.number(peak)}%"
        }
        val hasRenewal = visible.any(::renewed)
        val keys = a.box(true)
        fun key(label: String, renewal: Boolean) {
            if (keys.childCount > 0) keys.addView(View(a), a.dp(10), 1)
            keys.addView(object : View(a) {
                override fun onDraw(canvas: Canvas) {
                    tile(canvas, width / 2f, height / 2f, width * .45f, samples[samples.size / 2], !renewal, false, renewal)
                }
            }, a.dp(19), a.dp(19))
            keys.addView(a.label(" $label", 13, a.muted))
        }
        if (visible.any(::partial)) key("Parcial", false)
        if (hasRenewal) key("Renovação", true)
        val ramp = a.box(true)
        if (samples.size > 1) ramp.addView(a.label(if (measured) "0%  " else "1  ", 13, a.muted))
        val size = a.dp(if (a.large()) 10 else 14)
        for (value in samples) {
            val swatch = View(a)
            swatch.background = a.shape(heat(value), 3)
            ramp.addView(swatch, size, size)
            ramp.addView(View(a), a.dp(3), 1)
        }
        ramp.addView(a.label(maximum, 13, a.muted))
        keys.measure(0, 0)
        ramp.measure(0, 0)
        val stack = keys.measuredWidth + ramp.measuredWidth + a.dp(12) > a.dp(a.width() - 40)
        val line = a.box(!stack)
        line.tag = "calendar-legend"
        line.addView(keys)
        if (!stack) a.flex(line, View(a))
        line.addView(ramp)
        val title = if (measured) "Consumo observado" else "Intervalos de atividade"
        val scale = if (peak == 0.0) "Consumo observado nos dias com leitura: 0%."
            else "O tom mais intenso indica o maior valor diário neste calendário: $maximum."
        val renewalKey = if (hasRenewal) " Ponto no canto: Renovação sem fechamento. O valor é o mínimo medido." else ""
        val help = "$scale$renewalKey\n\nPontilhado: dia parcial. Selecione o dia para ver o motivo." +
            "\nBorda: dia selecionado\nVazio: sem dados\nPonto isolado: fora do histórico"
        line.contentDescription = "$title. $scale$renewalKey Toque para consultar os símbolos do calendário."
        a.touch(line, Color.TRANSPARENT, 12) { a.explain(title, help) }
        a.body.addView(line, -1, -2)
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = a.muted
        val labels = arrayOf("Seg", "", "Qua", "", "Sex", "", "Dom")
        for (i in labels.indices) {
            canvas.drawText(labels[i], 0f, top + row * (i + .5f) - (paint.ascent() + paint.descent()) / 2, paint)
        }
        var last = -1f
        var prior = ""
        for (i in 0 until 13) {
            val raw = a.date(Screen.start(first + 7 * i), "MMM").replace(".", "")
            val month = raw.replaceFirstChar { it.uppercaseChar() }
            if (prior != month) {
                val monthWidth = paint.measureText(month)
                val x = minOf(left + i * step, width - monthWidth)
                if (x > last) {
                    canvas.drawText(month, x, -paint.ascent() + a.dp(1), paint)
                    last = x + monthWidth + a.dp(7)
                }
                prior = month
            }
        }
        val r = step / 2 - a.dp(1.5f)
        for (i in days.indices) {
            val day = first + i
            if (day > today) break
            val x = left + step * (i / 7 + .5f)
            val y = top + row * (i % 7 + .5f)
            if (day < earliest) {
                paint.color = a.muted
                canvas.drawCircle(x, y, a.dp(1.5f).toFloat(), paint)
                continue
            }
            tile(canvas, x, y, r, valueAt(i), partial(i), day == a.day && a.scope == Screen.DAY, renewed(i))
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                tapped = -1
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> downX = -10000f
            MotionEvent.ACTION_UP -> {
                if (hypot(event.x - downX, event.y - downY) <= ViewConfiguration.get(a).scaledTouchSlop &&
                    step > 0f && downX >= left && downY >= top && downY < top + 7 * row) {
                    tapped = ((downX - left) / step).toInt() * 7 + ((downY - top) / row).toInt()
                    if (tapped in days.indices && first + tapped <= today && first + tapped >= Screen.earliest(a)) performClick()
                    tapped = -1
                }
            }
        }
        return true
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val change = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> -7
            KeyEvent.KEYCODE_DPAD_RIGHT -> 7
            KeyEvent.KEYCODE_DPAD_UP -> -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 1
            else -> return super.onKeyDown(keyCode, event)
        }
        val next = a.day + change
        if (next <= today && next >= Screen.earliest(a)) {
            Screen.choose(a, next)
            a.body.findViewWithTag<View>("calendar")?.requestFocus()
        }
        return true
    }
}
