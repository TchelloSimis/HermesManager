package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Keep the meter, its reconciliation and the estimates shown in the lists distinct. */
object PlanUse {
    private data class Window(val first: Long, val at: Long, val before: Double, val latest: Double,
                              val observed: Double, val continuous: Boolean, val gap: Boolean)

    // The change in a cumulative counter needs two comparable endpoints, not a
    // reading at every poll. Never bridge a correction, fill a gap or relax span().
    private fun week(a: Main): Window? {
        val p = a.p
        if (!Screen.hasWeek(p) || a.now() !in p.t until p.reset) return null
        val first = Screen.cycle(p)
        val before = p.used[first] ?: return null
        val last = p.used[p.t] ?: return null
        val breaks = p.breaks.subSet(first, false, p.t, true)
        val comparable = first < p.t && p.reset - first <= Pace.WEEK && p.deadline(first) == p.reset &&
            breaks.all { at ->
                val previous = p.used.lowerEntry(at)?.value ?: return@all false
                p.deadline(at) == p.reset && (p.used[at] ?: return@all false) >= previous
            }
        // A correction or a regularly sampled plateau at the cap also breaks
        // attribution. Neither means that the collector missed a poll.
        val gap = breaks.any { it - p.used.lowerKey(it) > Pace.MAX_GAP }
        return Window(first, p.t, before, last, if (comparable) last - before else Double.NaN,
            breaks.isEmpty(), gap)
    }

    private fun five(a: Main): Window? {
        if (!FivePanel.present(a)) return null
        val f = a.five ?: return null
        val first = f.history.ceilingEntry(maxOf(f.cycleStart, f.reset - 18_000L)) ?: return null
        if (first.key > f.at || f.history[f.at] != f.left) return null
        // FiveHour keeps only this cycle and stores *remaining* percentages.
        val breaks = f.gaps.filter { it > first.key && it <= f.at }
        val comparable = first.key < f.at && breaks.all { at ->
            val previous = f.history.lowerEntry(at)?.value ?: return@all false
            (f.history[at] ?: return@all false) <= previous
        }
        val delta = first.value - f.left
        // Use only the clock part of FiveHour.continuous for a missing poll.
        val gap = breaks.any { at ->
            val previous = f.history.lowerKey(at) ?: return@any false
            at / 300 != previous / 300 + 1 || at - previous !in 150L..450L
        }
        return Window(first.key, f.at, 100 - first.value, 100 - f.left,
            if (comparable && delta in 0.0..100.0) delta else Double.NaN, breaks.isEmpty(), gap)
    }

    private class Body(a: Main) : LinearLayout(a) {
        init {
            tag = "plan-use"
            orientation = VERTICAL
            gravity = android.view.Gravity.CENTER
        }
        var refresh: (() -> Unit)? = null
    }

    // The sheet belongs to the current dialog, not to the dock waiting for a repaint.
    internal fun refresh(a: Main) {
        val dialog = a.dialog?.takeIf { it.isShowing } ?: return
        dialog.window?.decorView?.findViewWithTag<Body>("plan-use")?.refresh?.invoke()
    }

    @JvmStatic fun show(a: Main) {
        val body = Body(a)
        val page = a.box(false).apply { setPadding(0, 0, a.dp(4), 0) }
        val windows = a.box(false)
        val notice = a.label("", 15, a.muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        var detailsOpen = false
        var preferShort = false
        var selectedReset: Long? = null
        var fallbackNotice: String? = null
        lateinit var schedule: (List<Long>) -> Unit
        fun draw() {
            val available = a.linked() && a.s.planProvider != "none"
            val week = if (available) week(a) else null
            val five = if (available) five(a) else null
            val weeklyReset = week?.let { a.p.reset }
            val shortReset = five?.let { a.five?.reset }
            // A changed week can be published alone before the short calculation.
            // Retain the choice and its deadline, not the previous measurements.
            val previousReset = selectedReset
            val pendingShort = previousReset?.takeIf {
                preferShort && five == null && available && a.awaitingProjection() && a.now() < it
            }
            val short = five != null && (preferShort || week == null)
            val both = week != null && five != null
            // Only a definitive fallback survives a refresh. The week
            // itself may expire just as the short result arrives.
            if (both || week == null && five == null || previousReset == null || pendingShort != null) {
                fallbackNotice = null
            } else if (preferShort != short) {
                val expired = a.now() >= previousReset
                fallbackNotice = when {
                    short && expired -> "A semana terminou. Exibindo as 5 h."
                    short -> "Semana indisponível. Exibindo as 5 h."
                    expired -> "A janela de 5 h terminou. Exibindo a semana."
                    else -> "Leitura de 5 h indisponível. Exibindo a semana."
                }
            }
            val message = if (pendingShort != null && week != null) "Atualizando as 5 h. Exibindo a semana." else fallbackNotice
            if (message != null && notice.text != message) notice.text = message
            notice.visibility = if (message == null) View.GONE else View.VISIBLE
            if (!both) {
                windows.removeAllViews()
            } else if (windows.childCount == 0) {
                windows.addView(tabs(a, "Semana", "5 h", "plan-week", "plan-short", short) {
                    preferShort = it
                    draw()
                }, -1, -2)
                PaceUI.gap(a, windows, 14)
            }
            page.removeAllViews()
            val window = if (short) five else week
            if (window == null) {
                val empty = if (available) "Sem leitura atual" else "Sem plano vinculado"
                page.addView(a.label(empty, 16, a.muted), -1, -2)
            } else {
                if (message != null) PaceUI.gap(a, page, 8)
                breakdown(a, page, window, short, both)
                details(a, page, short, detailsOpen) { detailsOpen = it }
            }
            if (pendingShort == null) {
                preferShort = short
                selectedReset = if (short) shortReset else weeklyReset
            }
            schedule(listOfNotNull(weeklyReset, shortReset, pendingShort))
        }
        PaceUI.gap(a, body, 12)
        body.addView(windows, -1, -2)
        body.addView(notice, -1, -2)
        body.addView(page, -1, -2)
        PaceUI.sheet(a, "Uso do plano", body)
        (body.parent as? android.widget.ScrollView)?.scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        schedule = PaceUI.deadlines(a, body, emptyList(), ::draw)
        body.refresh = ::draw
        draw()
    }

    private fun tabs(a: Main, left: String, right: String, first: String, second: String,
                     rightSelected: Boolean = false, change: (Boolean) -> Unit): LinearLayout {
        val options = listOf(a.label(left, 15, a.fg), a.label(right, 15, a.fg))
        fun select(which: Int) {
            options.forEachIndexed { index, button ->
                val active = which == index
                button.isSelected = active
                button.tag = if (index == 0) first else second
                PaceUI.weight(button, if (active) 640 else 520)
                button.setTextColor(if (active) a.bg else a.fg)
                a.touch(button, if (active) a.accent else Color.TRANSPARENT, 26) {
                    if (!button.isSelected) {
                        select(index)
                        change(index == 1)
                    }
                }
            }
        }
        select(if (rightSelected) 1 else 0)
        return SessionViews.switcher(a, options[0], options[1]).apply {
            background = a.shape(a.tint, 28)
            val inset = a.dp(3)
            setPadding(inset, inset, inset, inset)
        }
    }

    private fun pair(a: Main, parent: LinearLayout, label: TextView, value: String,
                     tag: String, ink: Int = a.fg, dot: Int? = null) {
        val amount = PaceUI.weight(a.label(value, 15, ink), 600).apply { this.tag = tag }
        val line = SessionViews.pair(a, label, amount)
        if (dot == null) parent.addView(line, -1, -2) else {
            val legend = a.box(true)
            legend.addView(View(a).apply { background = a.shape(dot, 5) }, a.dp(9), a.dp(9))
            legend.addView(View(a), a.dp(8), 1)
            a.flex(legend, line)
            parent.addView(legend, -1, -2)
        }
    }

    private data class Estimate(val row: ActivityRows.Row, val strict: Double? = null,
                                val prediction: Double = 0.0,
                                val after: Double = 0.0, val partial: Boolean = false,
                                val metered: Double = 0.0) {
        // A marker on a metered row is not an additional charge.
        val base get() = strict ?: metered
        val total get() = base + prediction + after
    }

    private class Ranking(val set: ActivityRows.SetOfRows) {
        val estimates = linkedMapOf<Pair<String, String>, Estimate>()
        var total = 0
        val subtotal get() = estimates.values.takeIf { it.isNotEmpty() }?.sumOf { it.total }
        val partial get() = estimates.size < total || estimates.values.any { it.partial }
    }

    // Read the optional overlay independently: widening the reconciliation query
    // would invalidate complete families as soon as a later call appeared.
    private fun hints(a: Main, w: Window, chats: Ranking, routines: Ranking,
                      owners: MutableMap<Pair<String, String>, Ranking>) {
        if (!chats.set.ledger || a.s.planProvider != "codex") return
        val db = a.s.db
        val supported = db.rawQuery("SELECT * FROM ledger LIMIT 0", null).use { it.getColumnIndex("weekly_hint") >= 0 }
        if (!supported) return
        val until = minOf(a.now() + 1, a.p.reset)
        val current = ActivityRows.SetOfRows("ledger", w.first + 1, until, 0, true)
        for (ranking in listOf(chats, routines)) {
            val rows = if (ranking === chats) current else current.routines()
            // A repeated pp is already in the window subtotal. Only an unpriced
            // interval wholly on one side of the reading can add a prediction.
            val valid = "origin='assinatura' AND calls>0 AND pp IS NULL AND weekly_hint>0 AND weekly_hint<=100" +
                " AND (last_at<=${w.at} OR first_at>${w.at})"
            val sql = """${rows.select()},
                sum(CASE WHEN $valid AND last_at<=${w.at} THEN weekly_hint END) AS prediction,
                sum(CASE WHEN $valid AND first_at>${w.at} THEN weekly_hint END) AS later,
                count(CASE WHEN $valid OR (origin='assinatura' AND pp BETWEEN 0 AND 100 AND last_at<=${w.at}) THEN 1 END) AS covered
                ${rows.where} GROUP BY ${rows.group}
                HAVING prediction IS NOT NULL OR later IS NOT NULL
                    OR count(CASE WHEN origin='assinatura' AND pp IS NULL AND last_at>${w.at} THEN 1 END)>0
                ORDER BY coalesce(prediction,0)+coalesce(later,0) DESC,a,id"""
            db.rawQuery(sql, rows.args).use { c ->
                val index = c.getColumnIndexOrThrow("prediction")
                while (c.moveToNext()) {
                    val row = ActivityRows.Row(c)
                    val key = row.agent to row.id
                    val owner = owners[key]
                    if (owner != null && owner !== ranking) continue
                    if (owner == null) {
                        owners[key] = ranking
                        ranking.total++
                    }
                    val previous = ranking.estimates[key]
                    // A pending interval without a hint doesn't erase an earlier
                    // amount, but the displayed list no longer covers every call.
                    if (c.isNull(index) && c.isNull(index + 1)) {
                        if (previous != null) ranking.estimates[key] = previous.copy(partial = true)
                        continue
                    }
                    ranking.estimates[key] = Estimate(row, previous?.strict, c.getDouble(index),
                        c.getDouble(index + 1), c.getLong(index + 2) < row.n, previous?.metered ?: 0.0)
                }
            }
        }
    }

    private fun breakdown(a: Main, page: LinearLayout, w: Window, short: Boolean, both: Boolean) {
        val set = if (short) ActivityRows.Selection.shortWindow(a, w.first, w.at + 1).period
            else ActivityRows.SetOfRows(ActivityRows.accounting(a.s.db), w.first, w.at + 1, 0, true)
        // A family belongs to its root, not to the task or actor of a delegate.
        // Prefer the chat if the same profile/root also appears as a routine.
        val owners = HashMap<Pair<String, String>, Ranking>()
        fun ranking(rows: ActivityRows.SetOfRows): Ranking {
            val result = Ranking(rows)
            if (rows.source.isEmpty()) return result
            // Keep column 24 strict. Beside it, sum only supported subscription
            // rows in (first, at]; rows.where already checks the right edge.
            // shareColumn is null for legacy data, and never pp on the 5 h tab.
            val known = rows.shareColumn?.let { x ->
                "sum(CASE WHEN first_at>${w.first} AND origin='assinatura' AND " +
                    "typeof($x) IN ('integer','real') AND $x BETWEEN 0 AND 100 THEN $x END)"
            } ?: "NULL"
            val sql = """${rows.select()},$known AS plan_known${rows.where}
                GROUP BY ${rows.group} ORDER BY 25 DESC,8 DESC,6 DESC,1,2,3,4"""
            a.s.db.rawQuery(sql, rows.args).use { c ->
                val subtotal = c.getColumnIndexOrThrow("plan_known")
                while (c.moveToNext()) {
                    val root = c.getString(0) to c.getString(1)
                    if (owners.putIfAbsent(root, result) != null) continue
                    result.total++
                    // SetOfRows rejects mixed origins and incomplete families. The
                    // first reading is the baseline, not a measured interval.
                    if (!c.isNull(24) && c.getLong(4) > w.first) {
                        val row = ActivityRows.Row(c)
                        result.estimates[root] = Estimate(row, row.pp)
                    } else if (!c.isNull(subtotal) && c.getDouble(subtotal) in 0.0..100.0) {
                        result.estimates[root] = Estimate(ActivityRows.Row(c), partial = true, metered = c.getDouble(subtotal))
                    }
                }
            }
            return result
        }
        val chats = ranking(set)
        val routines = ranking(set.routines())
        if (!short) hints(a, w, chats, routines, owners)
        summary(a, page, w, short, both, chats, routines)
        section(a, page, chats, "Conversas", "plan")
        section(a, page, routines, "Rotinas", "plan-routine")
    }

    private fun section(a: Main, page: LinearLayout, ranking: Ranking, headingText: String, tag: String) {
        if (ranking.total == 0) return
        val set = ranking.set
        val estimated = ranking.estimates.values.sortedByDescending { it.total }
        fun amount(pp: Double) = if (pp > 0 && pp < .05) a.percent(pp) else ActivityRows.weekly(a, pp)
        PaceUI.gap(a, page, 12)
        val heading = PaceUI.weight(a.label(headingText, 16, a.fg), 640).apply { isAccessibilityHeading = true }
        if (estimated.size == ranking.total) page.addView(heading, -1, -2)
        else {
            val missing = ranking.total - estimated.size
            val coverage = if (estimated.isEmpty()) "$missing sem estimativa" else "$missing de ${ranking.total} sem estimativa"
            pair(a, page, heading, coverage, "$tag-missing", a.muted)
        }
        if (estimated.isEmpty()) return
        val list = a.box(false)
        page.addView(list, -1, -2)
        fun append(from: Int) {
            val end = minOf(estimated.size, from + ActivityRows.PER_PAGE)
            for (i in from until end) {
                val estimate = estimated[i]
                val row = estimate.row
                val title = row.title(a, set)
                val n = (set.fallbackCounts[title] ?: 0) + 1
                set.fallbackCounts[title] = n
                val name = if (n == 1) title else "$title · ${ActivityRows.name(row.agent)} · nº $n"
                PaceUI.gap(a, list, 8)
                val label = PaceUI.weight(a.label(name, 16, a.fg), 520)
                val base = estimate.base
                val mixed = listOf(base, estimate.prediction, estimate.after).count { it > 0 } > 1
                val suffix = when {
                    mixed -> "estimate"
                    estimate.after > 0 -> "after"
                    estimate.prediction > 0 -> "pending"
                    else -> "share"
                }
                val text = amount(estimate.total)
                val value = PaceUI.weight(a.label(text, 15, a.accent), 600).apply { this.tag = "$tag-$suffix" }
                val line = SessionViews.rankLine(a, label, value)
                val coverage = listOfNotNull(
                    if (suffix == "after") "Após a leitura" else null,
                    if (estimate.partial) "Parcial" else null
                ).joinToString(" · ")
                if (!mixed) {
                    line.isScreenReaderFocusable = true
                    list.addView(line, -1, -2)
                } else {
                    val toggle = a.box(true).apply {
                        this.tag = "$tag-split"
                        contentDescription = "$name: $text. Composição"
                    }
                    val fold = SessionViews.Fold(a)
                    a.flex(toggle, line)
                    toggle.addView(fold, a.dp(24), a.dp(24))
                    SessionViews.action(toggle)
                    fold.expanded(toggle, false)
                    list.addView(toggle, -1, -2)
                    val parts = a.box(false)
                    list.addView(parts, -1, -2)
                    a.touch(toggle, Color.TRANSPARENT, 12) {
                        val open = parts.childCount == 0
                        fold.expanded(toggle, open)
                        parts.removeAllViews()
                        if (open) {
                            fun part(caption: String, pp: Double, key: String) {
                                if (pp > 0) pair(a, parts, a.label(caption, 14, a.muted), amount(pp), "$tag-$key", a.muted)
                            }
                            part("Pelas leituras", base, "share")
                            part("Pela atividade", estimate.prediction, "pending")
                            part("Após a leitura", estimate.after, "after")
                        }
                    }
                }
                if (coverage.isNotEmpty()) list.addView(a.label(coverage, 14, a.muted)
                    .apply { this.tag = "$tag-coverage" }, -1, -2)
            }
            if (end < estimated.size) {
                val more = ActivityRows.link(a, "Mostrar mais") {}
                more.tag = "$tag-more"
                more.setOnClickListener {
                    list.removeView(more)
                    append(end)
                }
                list.addView(more, -1, -2)
            }
        }
        append(0)
    }

    private fun summary(a: Main, page: LinearLayout, w: Window, short: Boolean, both: Boolean,
                        chatList: Ranking, routineList: Ranking) {
        val card = a.box(false)
        val pad = a.dp(16)
        card.setPadding(pad, pad, pad, pad)
        card.background = a.shape(a.soft, 22)
        page.addView(card, -1, -2)
        val period = when { both -> ""; short -> " · 5 h"; else -> " · semana" }
        val single = w.first == w.at
        val title = when {
            single -> "Uso na primeira leitura"
            w.gap && w.observed.isFinite() -> "Variação medida"
            !w.observed.isFinite() -> "Uso na última leitura"
            else -> "Uso medido"
        } + period
        card.addView(PaceUI.weight(a.label(title, 16, a.fg), 560), -1, -2)
        fun percent(n: Double) = ActivityRows.weekly(a, n)
        val observed = w.observed
        val interval = if (single) a.date(w.at, "dd/MM\u00a0HH:mm") else {
            val end = if (Screen.day(w.first) == Screen.day(w.at)) "HH:mm" else "dd/MM\u00a0HH:mm"
            "${a.date(w.first, "dd/MM\u00a0HH:mm")} – ${a.date(w.at, end)}"
        }
        card.addView(a.label(interval, 14, a.muted), -1, -2)
        val text = percent(if (observed.isFinite()) observed else w.latest)
        card.addView(PaceUI.weight(a.label(text, if (a.large()) 32 else 42, a.fg), 660).apply {
            tag = when { single -> "plan-before"; observed.isFinite() -> "plan-observed"; else -> "plan-latest" }
            contentDescription = "$title: $text"
        }, -1, -2)
        if (!single && !observed.isFinite()) card.addView(a.label("Leituras não comparáveis", 15, a.muted), -1, -2)
        if (w.gap) card.addView(a.label("A medição não foi contínua.", 14, a.muted)
            .apply { tag = "plan-gap" }, -1, -2)
        if (!single && w.before > 0) {
            pair(a, card, a.label("Na primeira leitura", 14, a.muted), percent(w.before), "plan-before", a.muted)
            if (w.gap && observed.isFinite()) {
                pair(a, card, a.label("Na última leitura", 14, a.muted), percent(w.latest), "plan-latest", a.muted)
            }
        }
        val chats = chatList.subtotal
        val routines = routineList.subtotal
        if (chats == null && routines == null) return
        // Reconcile only complete families through a continuous meter cutoff.
        // A net change across a gap doesn't restore the missing intervals.
        val rows = chatList.estimates.values.asSequence() + routineList.estimates.values
        val strict = if (!w.continuous || !observed.isFinite()) null
            else rows.mapNotNull { it.strict }.reduceOrNull(Double::plus)
        val separate = rows.any { it.strict == null || it.prediction > 0 || it.after > 0 }
        val assigned = strict?.takeIf { it <= observed + 1e-8 }
        val hasBar = !separate && assigned != null && assigned > 0 && observed > 0 &&
            (assigned < observed || chats != null && routines != null)
        val other = Screen.blend(a.soft, a.fg, .43f)
        fun share(name: String, value: Double, key: String, color: Int) {
            pair(a, card, a.label(name, 15, a.fg), percent(value), key, dot = color.takeIf { hasBar })
        }
        if (separate && strict != null) {
            share("Com estimativa completa", strict, "plan-strict", a.fg)
            if (assigned != null) share("Restante do uso medido", maxOf(0.0, observed - assigned), "plan-rest", other)
        }
        if (strict != null && assigned == null) {
            card.addView(a.label("Estimativas acima do uso medido", 15, a.muted), -1, -2)
        }
        PaceUI.gap(a, card, 10)
        val heading = if (chatList.partial || routineList.partial) "Estimativas parciais" else "Estimativas"
        val label = PaceUI.weight(a.label(heading, 16, a.fg), 600).apply { isAccessibilityHeading = true }
        if (chats != null && routines != null) pair(a, card, label, percent(chats + routines), "plan-total")
        else card.addView(label, -1, -2)
        if (hasBar) {
            PaceUI.gap(a, card, 6)
            card.addView(object : View(a) {
                private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
                init {
                    tag = "plan-bar"
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                override fun onDraw(canvas: Canvas) {
                    fun edge(pp: Double) = (width * (pp / observed).coerceIn(0.0, 1.0)).toFloat()
                    val split = edge(chats ?: 0.0)
                    val end = edge(assigned)
                    val h = height.toFloat()
                    pen.color = a.fg
                    canvas.drawRoundRect(0f, 0f, split, h, h / 2, h / 2, pen)
                    pen.color = a.accent
                    canvas.drawRoundRect(split, 0f, end, h, h / 2, h / 2, pen)
                    pen.color = other
                    canvas.drawRoundRect(end, 0f, width.toFloat(), h, h / 2, h / 2, pen)
                }
            }, -1, a.dp(10))
            PaceUI.gap(a, card, 6)
        }
        if (chats != null) share("Conversas", chats, "plan-assigned", a.fg)
        if (routines != null) share("Rotinas", routines, "plan-routines", a.accent)
        if (!separate && assigned != null) share("Não identificado", maxOf(0.0, observed - assigned), "plan-rest", other)
        if (rows.any { it.after > 0 }) card.addView(a.label("Incluem atividade após a última leitura.", 14, a.muted), -1, -2)
    }

    private const val COVERAGE = "Faltam dados para estimar tarefas simultâneas."

    private fun details(a: Main, page: LinearLayout, short: Boolean, expanded: Boolean, onChange: (Boolean) -> Unit) {
        if (a.s.planProvider != "codex") return
        val entries = Calibration.read(a, short).orEmpty()
        val trial = Calibration.group(a, short)
        val group = trial?.takeIf {
            it.train > 0 || it.checks > 0 || it.assigned > 0 || it.excluded > 0 || it.disagreements > 0
        }
        if (group == null && trial?.reason == "coverage") {
            PaceUI.gap(a, page, 10)
            page.addView(a.label(COVERAGE, 15, a.muted), -1, -2)
        }
        if (group == null && entries.isEmpty()) return
        PaceUI.gap(a, page, 12)
        val button = a.box(true).apply {
            tag = "plan-details"
            contentDescription = "Base das estimativas"
        }
        val fold = SessionViews.Fold(a)
        a.flex(button, PaceUI.weight(a.label(button.contentDescription.toString(), 16, a.accent), 600))
        button.addView(fold, a.dp(24), a.dp(24))
        SessionViews.action(button)
        page.addView(button, -1, -2)
        val content = a.box(false)
        page.addView(content, -1, -2)
        fun display(open: Boolean) {
            fold.expanded(button, open)
            content.removeAllViews()
            if (open) samples(a, content, short, group, entries)
        }
        display(expanded)
        a.touch(button, Color.TRANSPARENT, 12) {
            val open = content.childCount == 0
            onChange(open)
            display(open)
            if (open) content.post {
                val scroll = page.parent?.parent as? android.widget.ScrollView
                if (content.isAttachedToWindow && content.childCount > 0) scroll?.smoothScrollTo(0, page.top + button.top)
            }
        }
    }

    private fun samples(a: Main, page: LinearLayout, short: Boolean, group: Calibration.Group?, entries: List<Calibration.Entry>) {
        fun stat(label: String, value: String, tag: String) {
            pair(a, page, a.label(label, 15, a.muted), value, tag)
        }
        fun count(n: Int, goal: Int) = if (n < goal) "$n de $goal" else n.toString()
        if (group != null) {
            val reason = when (group.reason) {
                "active" -> "Disponível"
                "collecting" -> "Reunindo dados"
                "validating" -> "Em análise"
                "coverage" -> COVERAGE
                "ambiguous" -> "Origem do uso não confirmada"
                "unstable" -> "Estimativas divergentes do uso medido"
                "insufficient" -> if (group.train < 6) "Poucos períodos com tarefas simultâneas" else "Pouca variação no uso"
                "unidentified" -> "Não foi possível separar o uso por tarefa"
                else -> "Nenhuma tarefa simultânea identificada"
            }
            page.addView(a.label("Tarefas simultâneas", 16, a.fg).apply { isAccessibilityHeading = true }, -1, -2)
            page.addView(a.label(reason, 15, a.muted).apply { tag = "plan-group-state" }, -1, -2)
            val duration = if (short) "15 min" else "2 h"
            if (group.train > 0) stat("Períodos de $duration", count(group.train, 6), "plan-group-train")
            if (group.checks > 0 || group.train >= 6) stat("Verificações", count(group.checks, 3), "plan-group-checks")
            if (group.active || group.assigned > 0) stat("Períodos com estimativa", group.assigned.toString(), "plan-group-assigned")
            if (group.excluded > 0) stat("Períodos excluídos", group.excluded.toString(), "plan-group-excluded")
            if (group.disagreements > 0) stat("Divergências", group.disagreements.toString(), "plan-group-disagreements")
            if (entries.isNotEmpty()) {
                PaceUI.gap(a, page, 14)
                page.addView(a.label("Tarefas individuais", 16, a.fg).apply { isAccessibilityHeading = true }, -1, -2)
            }
        }
        entries.sortedByDescending { it.ready }.forEachIndexed { i, e ->
            if (i > 0 || group != null) PaceUI.gap(a, page, 12)
            val model = e.model.replaceFirst("gpt-", "GPT-")
                .replace(Regex("-(astra|terra|sol|luna)$")) { " " + it.groupValues[1].replaceFirstChar(Char::uppercaseChar) }
            val name = PaceUI.weight(a.label(model, 16, a.fg), 600).apply { isAccessibilityHeading = true }
            pair(a, page, name, if (e.ready) "Disponível" else "Em análise", "plan-state", a.accent)
            val operation = when (e.operation) {
                "principal" -> "Principal"
                "voice_chat" -> "Voz"
                "approval" -> "Aprovação"
                "background_review" -> "Revisão em segundo plano"
                "compression" -> "Compactação"
                "title_generation" -> "Geração de título"
                "vision" -> "Visão"
                else -> "Outra tarefa"
            }
            page.addView(a.label(operation, 15, a.muted), -1, -2)
            stat("Amostras", count(e.train, 6), "plan-train")
            if (!e.ready) {
                val pp = "${a.number(e.pp)}%"
                stat("Uso nas amostras", if (e.pp < 6) "$pp (mín. 6%)" else pp, "plan-pp")
            }
            stat("Verificações", count(e.checks, 3), "plan-checks")
        }
    }
}