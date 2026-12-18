

package br.com.tchello.pace

import android.app.DatePickerDialog
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.NavigableMap
import java.util.SortedSet
import java.util.TreeMap
import java.util.TreeSet
import java.util.function.IntConsumer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

object Screen {
    const val DAY = 0
    const val CYCLE = 1
    const val ALL = 2
    const val UNDATED = 3

    @JvmStatic fun start(day: Long): Long = LocalDate.ofEpochDay(day).atStartOfDay(Main.SP).toEpochSecond()
    @JvmStatic fun day(t: Long): Long = Instant.ofEpochSecond(t).atZone(Main.SP).toLocalDate().toEpochDay()
    @JvmStatic fun cycle(p: Pace): Long = if (p.cycleStart > 0) p.cycleStart else p.begin

    // A renovação natural estima o eixo, não a primeira leitura nem o início da atividade.
    @JvmStatic fun hasWeek(p: Pace): Boolean = p.t > 0 && p.reset > p.t && p.reset - p.t <= Pace.WEEK
    @JvmStatic fun axisStart(p: Pace): Long {
        val observed = cycle(p)
        if (!hasWeek(p)) return observed
        val natural = p.reset - Pace.WEEK
        // Keep the Ideal reference on first launch, but never draw over a previous cycle.
        return if ((p.used.lowerKey(observed) ?: Long.MIN_VALUE) >= natural) observed else natural
    }

    @JvmStatic fun projected(p: Pace, f: Projection?): NavigableMap<Long, DoubleArray> =
        if (hasWeek(p) && f != null) f.future.subMap(p.t, false, p.reset, true)
        else Collections.emptyNavigableMap()

    @JvmStatic fun checkpoints(origin: Long, hours: IntArray, future: NavigableMap<Long, DoubleArray>): SortedSet<Long> {
        val times = TreeSet<Long>()
        for (h in hours) {
            val t = origin + h * Pace.HOUR
            if (future.containsKey(t)) times.add(t)
        }
        // A previsão pode terminar antes do primeiro horizonte registrado.
        if (future.isNotEmpty()) times.add(future.lastKey())
        return times
    }

    @JvmStatic fun ideal(p: Pace, t: Long): Double {
        if (!hasWeek(p) || t < p.reset - Pace.WEEK || t > p.reset) return Double.NaN
        return 100.0 * (p.reset - t) / Pace.WEEK
    }

    @JvmStatic fun idealDetail(a: Main): String {
        val reset = a.p.reset
        return "Ritmo uniforme de 100% a 0% até ${instant(a, reset)}."
    }

    @JvmStatic fun blend(a: Int, b: Int, k: Float): Int {
        fun channel(x: Int, y: Int) = (x * (1 - k) + y * k).roundToInt()
        return Color.rgb(channel(Color.red(a), Color.red(b)), channel(Color.green(a), Color.green(b)),
            channel(Color.blue(a), Color.blue(b)))
    }

    @JvmStatic fun card(a: Main, color: Int, radius: Int, x: Int, y: Int): LinearLayout = a.box(false).apply {
        background = a.shape(color, radius)
        setPadding(a.dp(x), a.dp(y), a.dp(x), a.dp(y))
        a.body.addView(this, -1, -2)
    }

    @JvmStatic fun panel(a: Main): LinearLayout = card(a, a.panel, 28, 16, 12)

    @JvmStatic fun center(a: Main, parent: LinearLayout, text: String, size: Int, color: Int): TextView =
        a.label(text, size, color).also {
            it.gravity = Gravity.CENTER
            parent.addView(it, -1, -2)
        }

    @JvmStatic fun build(a: Main, page: Int): TextView {
        val outer = a.body
        val content = Spread(a, page, outer)
        outer.addView(content, -1, -2)
        a.body = content
        try {
            if (page == 1 && (a.day < earliest(a) || a.day > day(a.now()))) a.day = day(a.now())
            val head = a.box(true)
            head.minimumHeight = a.dp(48)
            val heading = a.label(a.heading(page), if (a.narrow()) 27 else 30, a.fg)
            heading.isAccessibilityHeading = true
            heading.typeface = Typeface.create(Typeface.DEFAULT, 680, false)
            heading.letterSpacing = -.034f
            a.flex(head, heading)
            if ((page == 0 || page == 2) && a.linked()) {
                val refresh = PaceUI.symbol(a, "sync", 48)
                refresh.contentDescription = if (page == 0) "Atualizar saldo" else "Atualizar estado"
                a.touch(refresh, a.panel, 24) { a.request(if (page == 0) "sync" else "status") }
                refresh.isEnabled = !a.busy && !a.testing
                if (!refresh.isEnabled) refresh.alpha = .55f
                head.addView(refresh, a.dp(48), a.dp(48))
            }
            content.addView(head, -1, -2)
            val progress = a.line(a.progress, 14)
            progress.setTextColor(a.accent)
            progress.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            if (a.progress.isEmpty()) progress.visibility = View.GONE
            if (a.message.isNotEmpty() && page != 2) a.line(a.message, 14).setTextColor(a.error)
            when {
                page == 3 -> Controls.settings(a)
                !a.linked() -> PaceUI.start(a, false)
                page == 2 -> a.gateway()
                page == 1 -> a.activity()
                a.p.t > 0 || FivePanel.present(a) -> a.plan()
                else -> PaceUI.start(a, true)
            }
            return progress
        } finally {
            a.body = outer
        }
    }

    @JvmStatic fun interval(a: Main, q: DoubleArray): String {
        val lo = maxOf(0.0, a.p.left - q[2])
        val hi = maxOf(0.0, a.p.left - q[0])
        return a.number(lo) + "%" + if (abs(hi - lo) < .05) "" else " a ${a.number(hi)}%"
    }

    @JvmStatic fun earliest(a: Main): Long {
        val now = a.now()
        return minOf(day(now), maxOf(day(a.s.epoch), day(now - 90 * Pace.DAY)))
    }

    @JvmStatic fun instant(a: Main, at: Long): String = a.date(at, "d MMM 'às' HH:mm")

    @JvmStatic fun estimated(a: Main): Boolean {
        val left = a.s.estimatedLeft
        val stamp = a.s.estimatedAt
        return a.p.t > 0 && !a.stale() && left >= 0 && left <= a.p.left &&
            stamp >= a.p.t && stamp < a.p.reset && stamp <= a.now()
    }

    @JvmStatic fun estimate(a: Main): String = if (estimated(a))
        "Saldo estimado · ${a.percent(a.s.estimatedLeft)} · ${a.date(a.s.estimatedAt, "dd/MM HH:mm")}"
    else "Saldo estimado indisponível"

    @JvmStatic fun calibration(a: Main) {
        val box = a.box(false)
        fun line(text: String, size: Int, color: Int) = box.addView(a.label(text, size, color), -1, -2)
        val status = a.s.estimateStatus
        if (a.s.claudeCosts()) {
            line(status.ifEmpty { "Aguardando leituras" }, 19, a.fg)
            if (estimated(a)) line(estimate(a), 15, a.accent)
            if (a.p.t > 0) line("Saldo observado · ${a.percent(a.p.left)} · ${instant(a, a.p.t)}", 15, a.muted)
            PaceUI.gap(a, box, 8)
            line("Estimativa semanal por modelo Claude", 15, a.muted)
            PaceUI.sheet(a, "Consumo por sessão", box)
            return
        }
        line(estimate(a), 19, a.fg)
        line(PaceUI.signals(a), 14, a.muted)
        if (status.isNotEmpty()) line(status, 15, a.muted)
        if (a.p.t > 0) line("Saldo do plano · ${a.percent(a.p.left)} · ${instant(a, a.p.t)}", 15, a.fg)
        PaceUI.sheet(a, "Estimativa de saldo", box)
    }

    @JvmStatic fun plan(a: Main) {
        if (FivePanel.draw(a)) return
        val p = a.p
        val stale = a.stale()
        val graph = Explore(a, null)
        val none = graph.future.isEmpty()
        val end = graph.future[p.reset]
        val risk = if (none) 0L else a.forecast?.riskAt ?: 0L
        val title: String
        val outlook: String
        var ink = PaceUI.hot(a)
        when {
            stale -> {
                title = "Última leitura"
                outlook = a.date(p.t, "dd/MM · HH:mm")
                ink = a.muted
            }
            p.left <= 0 -> {
                title = "Saldo esgotado"
                outlook = if (hasWeek(p)) "Até ${a.date(p.reset, "d MMM, HH:mm")}" else "Atualize"
                ink = a.error
            }
            none -> {
                title = "Renovação estimada"
                outlook = if (hasWeek(p)) a.date(p.reset, "d MMM, HH:mm") else "Não confirmada"
                ink = a.fg
            }
            risk > 0 -> {
                title = "Saldo pode acabar"
                outlook = a.date(risk, "d MMM, HH:mm")
                ink = a.error
            }
            end == null -> {
                title = "Previsão até"
                outlook = a.date(graph.future.lastKey(), "d MMM, HH:mm")
            }
            else -> {
                title = "Sobra prevista"
                outlook = interval(a, end)
            }
        }
        val note = a.box(false)
        val link = a.label("$title   ›", 14, a.fg)
        val answer = a.label(outlook, if (a.narrow()) 19 else 22, ink)
        note.addView(link, -1, -2)
        note.addView(answer, -1, -2)
        a.touch(note, Color.TRANSPARENT, 18) { forecast(a) }
        note.contentDescription = "$title. $outlook" + (if (none) ". Sem previsão" else "") + ". Ver previsão e renovação"
        a.space(8)
        if (FivePanel.present(a)) {
            // O seletor já mostra ambos os saldos; preserve o acesso à previsão semanal.
            link.gravity = Gravity.START
            answer.gravity = Gravity.START
            a.body.addView(note, -1, -2)
        } else {
            weeklyBalance(a, stale, link, answer, note)
        }
        if (estimated(a)) {
            val stamp = a.s.estimatedAt
            val time = a.date(stamp, if (day(stamp) == day(a.now())) "HH:mm" else "dd/MM HH:mm")
            val linkEstimate = ActivityRows.link(a, "Saldo estimado · ${a.percent(a.s.estimatedLeft)} · $time  ›") { calibration(a) }
            linkEstimate.contentDescription = estimate(a)
            a.body.addView(linkEstimate, -1, -2)
        }
        a.space(10)
        a.body.addView(graph, -1, a.dp(190))
        graph.legend(a.body)
        a.space(8)
        ActivityRows.show(a, cycle(p), p.t + 1, true)
    }

    private fun weeklyBalance(a: Main, stale: Boolean, link: TextView, answer: TextView, note: LinearLayout) {
        val balance = a.box(false)
        val amount = a.number(a.p.left) + "%"
        val styled = SpannableString(amount)
        styled.setSpan(RelativeSizeSpan(.65f), amount.lastIndex, amount.length, 0)
        val big = PaceUI.weight(a.label("", if (a.narrow()) 60 else 72, a.accent), 650)
        big.text = styled
        big.letterSpacing = -.04f
        big.setPadding(0, 0, 0, 0)
        val cap = a.label(if (stale) "Saldo desatualizado" else "Saldo às ${a.date(a.p.t, "HH:mm")}",
            14, if (stale) a.error else a.muted)
        val available = a.dp(minOf(506, a.width() - if (a.narrow()) 32 else 40))
        val need = maxOf(link.paint.measureText(link.text.toString()), answer.paint.measureText(answer.text.toString())).toInt() + a.dp(18)
        val width = big.paint.measureText(amount)
        val stack = a.large() || need + cap.paint.measureText(cap.text.toString()) > available || need + width * .76f > available
        val max = if (stack) available else available - need
        if (width > max) big.setTextSize(TypedValue.COMPLEX_UNIT_PX, big.textSize * max / width)
        balance.addView(big, -1, -2)
        balance.addView(cap, -1, -2)
        link.gravity = if (stack) Gravity.START else Gravity.END
        answer.gravity = link.gravity
        val row = a.box(!stack)
        if (stack) {
            row.addView(balance, -1, -2)
            PaceUI.gap(a, row, 6)
            row.addView(note, -1, -2)
        } else {
            a.flex(row, balance)
            row.addView(note, need, -2)
        }
        a.body.addView(row, -1, -2)
    }

    @JvmStatic fun forecast(a: Main) {
        val p = a.p
        if (p.t <= 0) {
            a.explain("Previsão indisponível", "Sem leitura do plano.")
            return
        }
        val box = a.box(false)
        fun line(text: String, size: Int, color: Int) = box.addView(a.label(text, size, color), -1, -2)
        val f = a.forecast
        val future = if (a.stale()) Collections.emptyNavigableMap() else projected(p, f)
        val riskAt = if (future.isEmpty()) 0L else f?.riskAt ?: 0L
        val text = when {
            future.isEmpty() -> "Sem previsão"
            riskAt > 0 -> "Saldo pode acabar em ${instant(a, riskAt)}"
            else -> "Saldo previsto"
        }
        if (a.stale()) line("Leitura desatualizada", 18, a.error)
        else line(text, 21, if (riskAt > 0) a.error else a.accent)
        if (f != null && future.isNotEmpty() && (f.provisional || !future.containsKey(p.reset))) {
            line(f.basis.removeSuffix(" · sem garantia"), 15, a.muted)
        }
        if (future.isNotEmpty()) {
            for (t in checkpoints(p.t, a.horizons, future)) {
                val q = future[t] ?: continue
                val time = if (t == p.reset) "Na renovação" else instant(a, t)
                line("$time · ${interval(a, q)}", 16, a.fg)
            }
        }
        PaceUI.gap(a, box, 12)
        line("Última leitura · ${instant(a, p.t)} · ${a.number(p.left)}%", 15, a.fg)
        line(if (hasWeek(p) && p.reset > a.now()) "Renovação estimada · ${instant(a, p.reset)}"
            else "Renovação não confirmada", 15, a.fg)
        if (hasWeek(p)) {
            PaceUI.gap(a, box, 12)
            line("Ideal na leitura · ${a.percent(ideal(p, p.t))}", 17, a.fg)
            if (f != null && !f.usualProvisional) f.usual[p.t]?.let {
                line("Habitual · ${a.percent(it)}", 15, a.muted)
            }
        }
        accuracy(a, p, box)
        if (a.stale() && !a.busy) {
            PaceUI.gap(a, box, 12)
            box.addView(a.button("Atualizar", true) {
                a.dialog?.dismiss()
                a.request("sync")
            }, -1, -2)
        }
        PaceUI.sheet(a, "Renovação", box)
    }

    class Accuracy {
        @JvmField var until = 0L
        @JvmField var count = 0
        @JvmField var error = 0.0
    }

    private fun accuracy(a: Main, p: Pace, box: LinearLayout) {
        val stats = TreeMap<Int, Accuracy>()
        var latest = 0L
        var last = ""
        // A emissão deve preceder o vencimento; nada de pontuar uma reconstrução retrospectiva.
        val sql = "SELECT f.issued_at,f.h,f.v,u.t,u.u,f.t,f.due,f.m FROM issued f " +
            "JOIN usage origin ON origin.t=f.t AND origin.r=f.renewal AND f.balance=100.0-origin.u JOIN usage u " +
            "ON u.t=(SELECT MIN(t) FROM usage WHERE t BETWEEN f.due AND f.due+360) " +
            "WHERE f.issued_at>=f.t AND f.issued_at<f.due AND u.t<=? AND u.t<f.renewal " +
            "AND u.r=f.renewal ORDER BY f.t,f.h"
        a.s.db.rawQuery(sql, arrayOf(p.t.toString())).use { c ->
            while (c.moveToNext()) {
                val start = c.getLong(5)
                val read = c.getLong(3)
                val horizon = c.getInt(1)
                if (!p.span(start, read).isFinite()) continue
                if (horizon !in 1..168 || c.getLong(6) != start + horizon * Pace.HOUR) continue
                val initial = c.getString(7)?.startsWith("projection-v210:recent-") == true
                val bucket = stats.getOrPut(2 * horizon + if (initial) 1 else 0) { Accuracy() }
                val predicted = maxOf(0.0, c.getDouble(2))
                val seen = 100 - c.getDouble(4)
                if (read >= latest) {
                    latest = read
                    last = "${instant(a, c.getLong(0))} · previsto ${a.percent(predicted)} (+$horizon h)\n" +
                        "${instant(a, read)} · medido ${a.percent(seen)}"
                }
                if (start < bucket.until) continue
                bucket.until = read
                bucket.count++
                bucket.error += abs(predicted - seen)
            }
        }
        if (latest == 0L) return
        PaceUI.gap(a, box, 12)
        box.addView(a.label("Erro médio do saldo", 18, a.fg), -1, -2)
        for ((key, bucket) in stats) {
            val count = bucket.count
            val prefix = if (key % 2 == 1) "Inicial · " else ""
            val comparison = if (count == 1) "comparação" else "comparações"
            val label = "$prefix${key / 2} h · ${a.fmt(bucket.error / count)} p.p. · $count $comparison"
            box.addView(a.label(label, 15, a.fg), -1, -2)
        }
        box.addView(a.label(last, 14, a.muted), -1, -2)
    }

    @JvmStatic fun period(a: Main) {
        val options = arrayOf("Escolher data…", "Hoje", "Ciclo atual", "Histórico", "Sem data", "Dias com atividade")
        a.showDialog(a.alert().setTitle("Período").setItems(options) { _, i ->
            when (i) {
                0 -> {
                    val date = LocalDate.ofEpochDay(a.day)
                    val style = if (a.dark) android.R.style.Theme_Material_Dialog_Alert
                        else android.R.style.Theme_Material_Light_Dialog_Alert
                    val picker = DatePickerDialog(a, style,
                        { _, y, m, d -> choose(a, LocalDate.of(y, m + 1, d).toEpochDay()) },
                        date.year, date.monthValue - 1, date.dayOfMonth)
                    val zone = ZoneId.systemDefault()
                    picker.datePicker.minDate = LocalDate.ofEpochDay(earliest(a)).atStartOfDay(zone).toInstant().toEpochMilli()
                    picker.datePicker.maxDate = LocalDate.ofEpochDay(day(a.now())).atTime(23, 59).atZone(zone).toInstant().toEpochMilli()
                    a.showDialog(picker)
                }
                1 -> choose(a, day(a.now()))
                5 -> ActivityRows.dates(a)
                else -> {
                    a.scope = i - 1
                    a.hour = -1
                    a.show()
                }
            }
        }.setNegativeButton("Cancelar", null).create())
    }

    @JvmStatic fun choose(a: Main, d: Long) {
        if (d > day(a.now()) || d < earliest(a)) return
        a.scope = DAY
        a.day = d
        a.hour = -1
        if (a.page == 1) a.show() else {
            a.group = 0
            a.pos[1] = 0
            a.go(1)
        }
    }

    @JvmStatic fun tabs(a: Main, tabs: Array<String>, selected: Int, fn: IntConsumer) {
        if (tabs.isEmpty()) return
        // Use a largura real do texto escalado; outra linha é melhor que um destino cortado.
        val available = a.dp(minOf(506, a.width() - if (a.narrow()) 32 else 40))
        var need = a.dp(3) * (tabs.size - 1)
        val buttons = Array(tabs.size) { i ->
            val on = i == selected
            val action = Runnable { if (!on) fn.accept(i) }
            val b = a.button(tabs[i], on, action)
            b.textSize = if (a.narrow()) 13f else 14f
            b.minimumHeight = a.dp(48)
            b.isSelected = on
            need += ceil(b.paint.measureText(tabs[i])).toInt() + a.dp(12)
            b.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4))
            b.setTextColor(if (on) a.bg else a.fg)
            a.touch(b, if (on) a.accent else Color.TRANSPARENT, 26, action)
            b
        }
        val cols = when {
            need <= available -> tabs.size
            tabs.size == 4 && a.font() < 1.9f -> 2
            else -> 1
        }
        for (start in tabs.indices step cols) {
            val row = a.box(true)
            if (start > 0) a.space(4)
            row.background = a.shape(a.panel, 28)
            row.setPadding(a.dp(3), a.dp(3), a.dp(3), a.dp(3))
            for (i in start until start + cols) {
                row.addView(buttons[i], LinearLayout.LayoutParams(if (cols < tabs.size) 0 else -2, -2, 1f))
            }
            a.body.addView(row, -1, -2)
        }
    }

    class Day @JvmOverloads constructor(p: Pace, day: Long, now: Long = System.currentTimeMillis() / 1000) {
        @JvmField var count = 0
        @JvmField var complete = 0
        @JvmField var closed = 0
        @JvmField var partial = 0
        @JvmField var total = 0.0
        @JvmField val duration: Int

        init {
            val first = start(day)
            val end = start(day + 1)
            val until = minOf(end, now)
            duration = ((end - first + 3599) / 3600).toInt()
            var h = first / 3600
            while (h * 3600 < until) {
                val x = p.observed(h)
                if (x.isFinite()) {
                    total += x
                    count++
                }
                if ((h + 1) * 3600 <= until) {
                    closed++
                    if (p.sum(h, 1).isFinite()) complete++ else if (x.isFinite()) partial++
                }
                h++
            }
        }

        fun coverage(): String {
            if (closed == 0) return "Primeira hora em andamento"
            val result = "$complete de $closed h completas"
            return when (partial) {
                0 -> result
                1 -> "$result · 1 parcial"
                else -> "$result · $partial parciais"
            }
        }

        fun summary(a: Main): String = if (count == 0) "Sem leitura"
            else a.percent(total) + if (complete < duration) " parcial" else ""
    }

    @JvmStatic fun heat(a: Main, n: Double): Int = blend(blend(a.bg, a.tint, .8f), a.accent, when {
        n == 0.0 -> .08f
        n < 4 -> .29f
        n < 8 -> .51f
        n < 12 -> .75f
        else -> 1f
    })

    @JvmStatic fun activity(a: Main) {
        val today = day(a.now())
        val end = if (a.scope == DAY) minOf(today, a.day + 42) else today
        val first = end - Math.floorMod(end + 3, 7L) - 12 * 7
        a.space(6)
        val grid = CalendarGrid(a, first, today)
        grid.tag = "calendar"
        a.body.addView(grid, -1, -2)
        grid.legend()
        val from = when (a.scope) {
            DAY -> start(a.day)
            CYCLE -> cycle(a.p)
            ALL -> 1L
            else -> 0L
        }
        val until = when (a.scope) {
            DAY -> start(a.day + 1)
            CYCLE -> a.p.t + 1
            ALL -> Long.MAX_VALUE
            else -> 1L
        }
        val multiple = ActivityRows.multipleAgents(a, from, until)
        if (!multiple && a.group == 1) a.group = 0
        if (a.scope == DAY && a.hour >= (until - from + 3599) / 3600) a.hour = -1
        a.body.addView(ActivityPager(a, multiple, from, until), -1, -2)
        if (a.p.t == 0L && !a.busy) Controls.command(a, "Sincronizar agora", false) { a.request("sync") }
    }

    @JvmStatic fun summary(a: Main, card: LinearLayout, selected: ActivityRows.Selection?, from: Long, until: Long) {
        card.background = a.shape(a.panel, 28)
        card.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
        // O pager não cria uma seleção para um ciclo ainda sem leitura.
        if (a.scope != DAY) {
            if (a.scope == CYCLE && a.p.t > 0) {
                center(a, card, ActivityRows.deltaLabel(a), 22, a.fg)
                val prefix = if (from == a.p.t) "Leitura · " else a.date(from, "dd/MM HH:mm") + " a "
                center(a, card, prefix + a.date(a.p.t, "dd/MM HH:mm"), 14, a.muted)
            } else {
                val label = when (a.scope) {
                    ALL -> "Histórico com data"
                    UNDATED -> "Sem intervalo confirmado"
                    else -> "Sem ciclo medido"
                }
                center(a, card, label, 18, a.fg)
            }
            card.addView(ActivityRows.link(a, "Ver dia   ›") { choose(a, a.day) }, -1, -2)
            a.touch(card, a.panel, 28) { period(a) }
            card.contentDescription = "Alterar período"
            return
        }
        val today = day(a.now())
        val control = a.box(true)
        val stats = Day(a.p, a.day, a.now())
        val middle = a.box(false)
        val samples = a.p.used.subMap(from, true, until, false)
        val single = if (samples.size == 1) samples.firstEntry() else null
        val sum = when {
            stats.count > 0 -> "${a.number(stats.total)}% do plano"
            samples.isEmpty() -> "Sem leitura do plano"
            single != null -> "Saldo · ${a.number(100 - single.value)}%"
            else -> "Leituras isoladas"
        }
        val dayAmount = center(a, middle, sum, if (stats.count > 0) 19 else 16, a.fg)
        dayAmount.contentDescription = if (stats.count > 0) "$sum observado no dia" else sum
        dayAmount.typeface = Typeface.create(Typeface.DEFAULT, 650, false)
        dayAmount.setPadding(0, 0, 0, 0)
        var subtitle = a.date(from, "EEE, d MMM")
        if (stats.count == 0 && single != null) subtitle += " · ${a.date(single.key, "HH:mm")}"
        center(a, middle, subtitle, 14, a.muted).accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        // One period entry, on the date itself. No second date control above the calendar.
        middle.minimumHeight = a.dp(48)
        middle.gravity = Gravity.CENTER
        middle.tag = "activity-period"
        middle.contentDescription = "$subtitle. $sum. Alterar período"
        a.touch(middle, Color.TRANSPARENT, 14) { period(a) }
        for (dir in intArrayOf(-1, 1)) {
            val b = a.button(if (dir < 0) "‹" else "›", false) { choose(a, a.day + dir) }
            b.background = a.shape(a.disk, 24)
            b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 30f)
            b.setPadding(0, 0, 0, a.dp(3))
            b.contentDescription = if (dir < 0) "Dia anterior" else "Dia seguinte"
            if ((dir > 0 && a.day >= today) || (dir < 0 && a.day <= earliest(a))) {
                b.isEnabled = false
                b.alpha = .4f
            }
            control.addView(b, a.dp(48), a.dp(48))
            if (dir < 0) a.flex(control, middle)
        }
        card.addView(control, -1, -2)
        if (stats.complete < stats.duration && stats.count > 0) {
            val coverage = if (stats.complete < stats.closed) stats.coverage() else "Até ${a.date(a.p.t, "HH:mm")}"
            center(a, card, coverage, 13, a.muted)
        }
        if (selected == null) return
        val hours = Explore(a, selected)
        if (selected.plottable) {
            if (a.hour < 0) center(a, card, selected.unit, 13, a.muted)
            card.addView(hours, -1, a.dp(if (a.large()) 114 else 96))
            hours.legend(card)
            if (selected.partial && a.hour < 0) center(a, card, "Dados parciais", 13, a.muted)
        } else if (selected.total != null && !selected.untimed) {
            center(a, card, "${selected.unit} · sem dados por hora", 13, a.muted)
        }
        if (a.hour >= 0) {
            val reading = hours.describe(from + 3600L * a.hour)
            val readout = center(a, card, reading, 15, a.accent)
            readout.tag = "hour-reading"
            readout.minimumHeight = a.dp(48)
            readout.contentDescription = "$reading. Limpar filtro de hora"
            a.touch(readout, Color.TRANSPARENT, 12) {
                a.hour = -1
                a.show()
            }
        }
    }
}
