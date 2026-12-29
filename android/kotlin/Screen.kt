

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

    @JvmStatic fun start(day: Long): Long = LocalDate.ofEpochDay(day).atStartOfDay(Pace.REPORT_OFFSET).toEpochSecond()
    @JvmStatic fun day(t: Long): Long = Instant.ofEpochSecond(t).atZone(Pace.REPORT_OFFSET).toLocalDate().toEpochDay()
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

    private fun contrast(paper: Int, ink: Int): Float {
        val p = Color.luminance(paper) + .05f
        val i = Color.luminance(ink) + .05f
        return maxOf(p, i) / minOf(p, i)
    }

    fun mark(a: Main, paper: Int): Int {
        val ink = if (contrast(paper, a.fg) >= contrast(paper, a.bg)) a.fg else a.bg
        if (contrast(paper, ink) >= 3f) return ink
        // A vendor's dynamic tones may not straddle the full luminance range.
        return if (contrast(paper, Color.BLACK) >= 3f) Color.BLACK else Color.WHITE
    }

    fun contextInk(a: Main, paper: Int, ink: Int): Int {
        for (step in 12..20) {
            val toned = blend(paper, ink, step / 20f)
            if (contrast(paper, toned) >= 3f) return toned
        }
        return mark(a, paper)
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
            // Empty states already have a dedicated action in the body.
            val refreshable = when (page) {
                0 -> a.p.t > 0 || FivePanel.present(a)
                2 -> a.online && a.job().isEmpty()
                else -> false
            }
            if (refreshable && a.linked()) {
                val refresh = PaceUI.icon(a, R.drawable.ic_refresh)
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
            if (a.message.isNotEmpty() && (!a.linked() || page !in 2..3)) {
                a.line(a.message, 14).setTextColor(a.error)
            }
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

    fun depletionTime(a: Main, at: Long) = a.date(at, "d MMM, '≈'HH:mm")

    @JvmStatic fun estimated(a: Main): Boolean {
        val left = a.s.estimatedLeft
        val stamp = a.s.estimatedAt
        return a.p.t > 0 && !a.stale() && left >= 0 && left <= a.p.left &&
            stamp >= a.p.t && stamp < a.p.reset && stamp <= a.now()
    }

    @JvmStatic fun estimate(a: Main): String = if (estimated(a))
        "Saldo estimado · ${a.percent(a.s.estimatedLeft)} · ${a.date(a.s.estimatedAt, "dd/MM HH:mm")}"
    else "Saldo estimado indisponível"

    private fun balanceDetails(a: Main) {
        val box = a.box(false)
        fun balance(label: String, amount: Double, at: Long) {
            val caption = a.label("$label · ${a.date(at, "dd/MM HH:mm")}", 15, a.muted)
            val value = PaceUI.weight(a.label(a.percent(amount), 19, a.fg), 620)
            box.addView(SessionViews.pair(a, caption, value).apply { minimumHeight = a.dp(48) }, -1, -2)
        }
        if (estimated(a)) balance("Estimativa", a.s.estimatedLeft, a.s.estimatedAt)
        balance("Leitura", a.p.left, a.p.t)
        PaceUI.sheet(a, "Saldo", box)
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
                val central = a.forecast?.centralAt ?: 0L
                title = if (central > 0) "Fim estimado" else "Risco em uso alto"
                outlook = depletionTime(a, if (central > 0) central else risk)
                if (central > 0) ink = a.error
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
        note.tag = "weekly-outlook"
        val link = a.label(title, 14, a.fg)
        PaceUI.endIcon(a, link, R.drawable.ic_chevron_end)
        val answer = a.label(outlook, if (a.narrow()) 19 else 22, ink)
        note.addView(link, -1, -2)
        note.addView(answer, -1, -2)
        a.touch(note, Color.TRANSPARENT, 18) { forecast(a) }
        note.contentDescription = "$title. $outlook" + (if (none) ". Sem previsão" else "") + ". Ver previsão e renovação"
        SessionViews.action(note)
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
            val linkEstimate = ActivityRows.link(a, "Saldo estimado · ${a.percent(a.s.estimatedLeft)} · $time",
                R.drawable.ic_chevron_end) { balanceDetails(a) }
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
        val need = maxOf(link.paint.measureText(link.text.toString()) + link.compoundPaddingEnd,
            answer.paint.measureText(answer.text.toString())).toInt() + a.dp(18)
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

    @JvmStatic fun forecast(a: Main) = ForecastSheet(a).show()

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
            a.reading.fromTop(1)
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
            ReadingState.setting(b, "appearance-$i")
            b.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(v: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(v, info)
                    info.className = android.widget.RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = v.isSelected
                }
            }
            need += ceil(b.paint.measureText(tabs[i])).toInt() + a.dp(12)
            b.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4))
            b.setTextColor(if (on) a.bg else a.fg)
            a.touch(b, if (on) a.accent else Color.TRANSPARENT, 26, action)
            b
        }
        val inline = need <= available
        val track = a.box(inline)
        track.background = a.shape(a.panel, 28)
        val inset = a.dp(3)
        track.setPadding(inset, inset, inset, inset)
        for ((i, button) in buttons.withIndex()) {
            val params = if (inline) LinearLayout.LayoutParams(-2, -2, 1f)
                else LinearLayout.LayoutParams(-1, -2).apply { if (i > 0) topMargin = a.dp(4) }
            track.addView(button, params)
        }
        a.body.addView(track, -1, -2)
    }

    class Day @JvmOverloads constructor(p: Pace, day: Long, val now: Long = System.currentTimeMillis() / 1000) {
        @JvmField var count = 0
        @JvmField var complete = 0
        @JvmField var closed = 0
        @JvmField var partial = 0
        @JvmField var total = 0.0
        @JvmField val duration: Int
        private val first = start(day)
        private val end = start(day + 1)
        private val cutoff = minOf(end, now)
        private val latest = if (p.t <= now) p.t else p.used.floorKey(now) ?: 0L
        internal val issue: Pace.Interruption?
        internal val renewal = p.renewal(first, cutoff, now)
        internal val ongoing get() = (count > 0 || plateau != null) && now < end && issue == null
        internal val plateau: String?

        init {
            val initial = p.used.firstEntry()?.key ?: 0L
            var cut = p.interruption(first, cutoff, now) ?: boundary(initial, latest, p.deadline(latest))
            duration = ((end - first) / Pace.HOUR).toInt()
            for (at in first until cutoff step Pace.HOUR) {
                val x = p.calendarObserved(at / Pace.HOUR, now)
                if (x.isFinite()) {
                    total += x
                    count++
                }
                val close = at + Pace.HOUR
                if (close <= cutoff) {
                    closed++
                    // A plateau can cover an hour without a measurable delta.
                    val covered = initial <= at && latest >= close && p.interruption(at, close, now) == null
                    if (covered && p.renewal(at, close, now) != null) continue
                    if (covered && (x.isFinite() || p.calendarHeld(at / Pace.HOUR))) complete++
                    else if (x.isFinite()) partial++
                    else if (covered && cut == null) cut = Pace.Interruption(Pace.Cause.GAP, at, close)
                }
            }
            issue = cut
            plateau = if (count > 0 || first >= cutoff) null else {
                val samples = p.used.subMap(first, true, cutoff, cutoff < end)
                when {
                    samples.size < 2 -> null
                    samples.values.all { it == 100.0 } -> "Limite atingido"
                    cut == null && samples.values.all { it == 0.0 } -> "Saldo · 100%"
                    else -> null
                }
            }
        }

        // Only a finished day needs a closing reading. Today is current through
        // the last observation, even if the next clock hour has just started.
        internal fun boundary(initial: Long, last: Long, expires: Long? = null): Pace.Interruption? = when {
            first >= cutoff -> null
            initial > first && initial <= cutoff -> Pace.Interruption(Pace.Cause.START, first, initial)
            now >= end && last < end -> Pace.Interruption(Pace.Cause.END, last, end)
            now < end && expires != null && expires <= now -> Pace.Interruption(Pace.Cause.EXPIRED, last, now)
            now < end && (last !in first..now || now - last > Pace.MAX_GAP) -> Pace.Interruption(Pace.Cause.LATE, last, now)
            else -> null
        }

        internal fun note(time: (Long) -> String) = note(issue, latest, time)

        internal fun note(cut: Pace.Interruption?, last: Long, time: (Long) -> String): String? {
            if (cut == null) return if (now < end && last in first..now) "Até ${time(last)}" else null
            val from = time(maxOf(first, cut.from))
            val to = if (cut.to >= end) "24:00" else time(cut.to)
            return when (cut.cause) {
                Pace.Cause.START -> "Leituras desde $to"
                Pace.Cause.GAP -> "Sem leituras: $from–$to"
                Pace.Cause.LATE, Pace.Cause.END -> if (last in first..now) "Última leitura às $from" else "Sem leitura recente"
                Pace.Cause.RENEWAL -> null
                else -> "Uso desconhecido: $from–$to"
            }
        }

        fun coverage(): String {
            val result = "$complete de $closed h completas"
            return when (partial) {
                0 -> result
                1 -> "$result · 1 parcial"
                else -> "$result · $partial parciais"
            }
        }

        internal fun amount(a: Main) = if (renewal != null || issue != null) minimum(a, total)
            else ActivityRows.weekly(a, total)

        fun summary(a: Main): String = when {
            plateau != null -> plateau
            count == 0 -> "Sem leitura"
            else -> spoken(amount(a))
        }
    }

    // A lower bound must not round up or combine two comparison signs.
    internal fun minimum(a: Main, value: Double): String {
        if (value > 0 && value < .1) return "> 0%"
        val lower = java.math.BigDecimal.valueOf(value).setScale(1, java.math.RoundingMode.DOWN)
        return "≥ ${a.number(lower.toDouble())}%"
    }

    internal fun spoken(label: String) = label.replace("≥ ", "pelo menos ").replace("> ", "mais de ")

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
            val title = when (a.scope) {
                ALL -> "Histórico com data"
                UNDATED -> "Sem data"
                else -> "Ciclo atual"
            }
            val detail = if (a.scope == CYCLE && a.p.t > 0) {
                val delta = ActivityRows.delta(a)
                val amount = if (delta.isFinite()) "${ActivityRows.weekly(a, delta)} do plano" else ActivityRows.deltaLabel(a)
                val last = a.date(a.p.t, "dd/MM HH:mm")
                val dates = if (from == a.p.t) last else "${a.date(from, "dd/MM HH:mm")} a $last"
                center(a, card, amount, 19, a.fg)
                center(a, card, "$title · $dates", 14, a.muted)
                "$title. $amount. $dates"
            } else {
                val label = if (a.scope == CYCLE) "$title · sem leitura" else title
                center(a, card, label, 18, a.fg)
                label
            }
            card.addView(ActivityRows.link(a, "Ver dia", R.drawable.ic_chevron_end) { choose(a, a.day) }, -1, -2)
            a.touch(card, a.panel, 28) { period(a) }
            card.contentDescription = "$detail. Alterar período"
            return
        }
        val grid = a.body.findViewWithTag<CalendarGrid>("calendar")
        val i = grid?.let { (a.day - it.first).toInt() } ?: -1
        val stats = grid?.days?.getOrNull(i) ?: Day(a.p, a.day, a.now())
        val today = day(stats.now)
        val control = a.box(true)
        val middle = a.box(false)
        val samples = a.p.used.subMap(from, true, minOf(until, stats.now + 1).coerceAtLeast(from), false)
        val single = if (samples.size == 1) samples.firstEntry() else null
        val sum = when {
            stats.count > 0 -> "${stats.amount(a)} do plano"
            samples.isEmpty() && grid != null && !grid.measured && (grid.intervals.getOrNull(i) ?: 0) > 0 ->
                grid.intervalLabel(i)
            samples.isEmpty() -> "Sem leitura do plano"
            single != null -> "Saldo de ${a.number(100 - single.value)}%"
            stats.plateau != null -> stats.plateau
            else -> "Leituras isoladas"
        }
        val coverage = grid?.takeIf { i in it.days.indices }?.coverage(i) ?: when {
            stats.count > 0 || samples.size > 1 -> stats.note { a.date(it, "HH:mm") }
            else -> null
        }
        val time = when {
            stats.count == 0 && single != null -> a.date(single.key, "HH:mm")
            coverage != null && stats.ongoing -> coverage.lowercase(Main.PT)
            else -> null
        }
        val dayAmount = a.label(sum, if (stats.count > 0) 19 else 16, a.fg)
        dayAmount.typeface = Typeface.create(Typeface.DEFAULT, 650, false)
        dayAmount.gravity = Gravity.CENTER
        dayAmount.setPadding(0, 0, 0, 0)
        // Let the amount use the full width rather than break a number between the arrows.
        val room = a.dp(minOf(506, a.width() - if (a.narrow()) 32 else 40) - 28 - 96 - 8)
        val wide = dayAmount.paint.measureText(sum) > room
        (if (wide) card else middle).addView(dayAmount, -1, -2)
        val date = a.date(from, "EEE, d MMM").replace(".", "").replaceFirstChar { it.uppercaseChar() }
        val caption = center(a, middle, date, 14, if (wide) a.fg else a.muted)
        if (time != null) {
            val full = "$date · $time"
            caption.text = if (caption.paint.measureText(full) <= room) full else "$date\n$time"
        }
        // One period entry, on the date itself. No second date control above the calendar.
        dayAmount.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        caption.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        middle.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        middle.minimumHeight = a.dp(48)
        middle.gravity = Gravity.CENTER
        middle.tag = "activity-period"
        val spokenDate = a.date(from, "EEEE, d 'de' MMMM")
        middle.contentDescription = "$spokenDate${time?.let { ", $it" }.orEmpty()}. ${spoken(sum)}. Alterar período"
        a.touch(middle, Color.TRANSPARENT, 14) { period(a) }
        for (dir in intArrayOf(-1, 1)) {
            val b = PaceUI.icon(a, if (dir < 0) R.drawable.ic_chevron_start else R.drawable.ic_chevron_end)
            a.touch(b, a.disk, 24) { choose(a, a.day + dir) }
            b.contentDescription = if (dir < 0) "Dia anterior" else "Dia seguinte"
            if ((dir > 0 && a.day >= today) || (dir < 0 && a.day <= earliest(a))) {
                b.isEnabled = false
                b.alpha = .4f
            }
            control.addView(b, a.dp(48), a.dp(48))
            if (dir < 0) a.flex(control, middle)
        }
        card.addView(control, -1, -2)
        if (coverage != null && !stats.ongoing) center(a, card, coverage, 13, a.muted)
        if (selected == null) return
        val hours = Explore(a, selected)
        if (selected.plottable) {
            val title = if (selected.partial && a.hour < 0) "${selected.unit} · parcial" else selected.unit
            center(a, card, title, 13, a.muted)
            card.addView(hours, -1, a.dp(if (a.large()) 114 else 96))
            hours.legend(card)
        } else if (a.hour < 0 && selected.total != null && !selected.untimed) {
            val hasTotal = if (selected.metric == ActivityRows.WEEKLY) selected.shares && selected.total.displayShare.isFinite()
                else selected.amount(selected.total).isFinite()
            if (hasTotal) center(a, card, "Sem dados por hora", 13, a.muted)
        }
        if (a.hour >= 0) {
            val at = from + 3600L * a.hour
            val reading = hours.hourLabel(at, includeUnit = !selected.plottable)
            val readout = center(a, card, reading, 15, a.accent)
            readout.tag = "hour-reading"
            readout.minimumHeight = a.dp(48)
            readout.contentDescription = "${spoken(hours.describe(at))}. Limpar filtro de hora"
            a.touch(readout, Color.TRANSPARENT, 12) {
                a.hour = -1
                a.show()
            }
        }
    }
}
