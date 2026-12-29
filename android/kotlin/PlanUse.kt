package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Plan readings and the subsets explained by complete chat and routine estimates. */
object PlanUse {
    private data class Window(val first: Long, val at: Long, val before: Double, val observed: Double)

    private fun week(a: Main): Window? {
        val p = a.p
        if (!Screen.hasWeek(p) || a.now() !in p.t until p.reset) return null
        val first = Screen.cycle(p)
        val before = p.used[first] ?: return null
        return Window(first, p.t, before, ActivityRows.delta(a))
    }

    private fun five(a: Main): Window? {
        if (!FivePanel.present(a)) return null
        val f = a.five ?: return null
        val first = f.history.ceilingEntry(maxOf(f.cycleStart, f.reset - 18_000L)) ?: return null
        if (first.key > f.at || f.at !in f.history) return null
        val continuous = first.key < f.at && f.gaps.none { it > first.key && it <= f.at }
        val delta = first.value - f.left
        return Window(first.key, f.at, 100 - first.value,
            if (continuous && delta in 0.0..100.0) delta else Double.NaN)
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
        val page = a.box(false)
        val windows = a.box(false)
        val notice = a.label("", 15, a.muted).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.GONE
        }
        var training = false
        var preferShort = false
        var selectedReset: Long? = null
        var fallbackNotice: String? = null
        lateinit var schedule: (List<Long>) -> Unit
        lateinit var categories: View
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
            // Only a definitive fallback survives a category change. The week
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
                PaceUI.gap(a, windows, 8)
                windows.addView(tabs(a, "Semana", "5 h", "plan-week", "plan-short", short) {
                    preferShort = it
                    draw()
                }, -1, -2)
            }
            page.removeAllViews()
            val window = if (short) five else week
            categories.visibility = if (window == null) View.GONE else View.VISIBLE
            if (window == null) {
                val empty = if (available) "Sem leitura atual" else "Sem plano vinculado"
                page.addView(a.label(empty, 16, a.muted), -1, -2)
            } else if (training) calibration(a, page, short)
            else breakdown(a, page, window, short)
            if (pendingShort == null) {
                preferShort = short
                selectedReset = if (short) shortReset else weeklyReset
            }
            schedule(listOfNotNull(weeklyReset, shortReset, pendingShort))
        }
        PaceUI.gap(a, body, 12)
        categories = tabs(a, "Estimativas", "Calibração", "plan-conversations", "plan-calibration") {
            training = it
            draw()
        }
        body.addView(categories, -1, -2)
        body.addView(windows, -1, -2)
        PaceUI.gap(a, body, 14)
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
                                val marked: Double = 0.0, val prediction: Double = 0.0,
                                val after: Double = 0.0, val partial: Boolean = false,
                                val metered: Double = 0.0)

    private class Ranking(val set: ActivityRows.SetOfRows) {
        val estimates = linkedMapOf<Pair<String, String>, Estimate>()
        var total = 0
        val share: Double? get() = estimates.values.mapNotNull { it.strict }.takeIf { it.isNotEmpty() }?.sum()
    }

    // Read the optional overlay independently: widening the reconciliation query
    // would invalidate complete families as soon as a later call appeared.
    private fun hints(a: Main, w: Window, chats: Ranking, routines: Ranking,
                      owners: MutableMap<Pair<String, String>, Ranking>): Boolean {
        if (!chats.set.ledger || a.s.planProvider != "codex") return false
        val db = a.s.db
        val supported = db.rawQuery("SELECT * FROM ledger LIMIT 0", null).use { it.getColumnIndex("weekly_hint") >= 0 }
        if (!supported) return false
        val until = minOf(a.now() + 1, a.p.reset)
        val current = ActivityRows.SetOfRows("ledger", w.first + 1, until, 0, true)
        var found = false
        for (ranking in listOf(chats, routines)) {
            val rows = if (ranking === chats) current else current.routines()
            val valid = "origin='assinatura' AND calls>0 AND weekly_hint>0 AND weekly_hint<=100" +
                " AND (pp IS NULL OR (pp=weekly_hint AND last_at<=${w.at}))"
            val sql = """${rows.select()},
                sum(CASE WHEN $valid AND pp IS NOT NULL THEN weekly_hint END) AS marked,
                sum(CASE WHEN $valid AND pp IS NULL AND last_at<=${w.at} THEN weekly_hint END) AS prediction,
                sum(CASE WHEN $valid AND pp IS NULL AND last_at>${w.at} THEN weekly_hint END) AS later,
                count(CASE WHEN $valid OR (origin='assinatura' AND pp BETWEEN 0 AND 100 AND last_at<=${w.at}) THEN 1 END) AS covered,
                sum(CASE WHEN origin='assinatura' AND pp BETWEEN 0 AND 100 AND last_at<=${w.at} THEN pp END) AS metered
                ${rows.where} GROUP BY ${rows.group}
                HAVING marked IS NOT NULL OR prediction IS NOT NULL OR later IS NOT NULL
                    OR count(CASE WHEN origin='assinatura' AND pp IS NULL AND last_at>${w.at} THEN 1 END)>0
                ORDER BY coalesce(prediction,0)+coalesce(later,0)+coalesce(marked,0) DESC,a,id"""
            db.rawQuery(sql, rows.args).use { c ->
                val index = c.getColumnIndexOrThrow("marked")
                while (c.moveToNext()) {
                    val row = ActivityRows.Row(c)
                    val key = row.agent to row.id
                    val owner = owners[key]
                    if (owner != null && owner !== ranking) continue
                    if (owner == null) {
                        owners[key] = ranking
                        ranking.total++
                    }
                    // Pending work with no hint is unavailable, not a zero estimate.
                    if (c.isNull(index) && c.isNull(index + 1) && c.isNull(index + 2)) continue
                    val strict = ranking.estimates[key]?.strict
                    ranking.estimates[key] = Estimate(row, strict, c.getDouble(index), c.getDouble(index + 1),
                        c.getDouble(index + 2), c.getLong(index + 3) < row.n, c.getDouble(index + 4))
                    found = true
                }
            }
        }
        return found
    }

    private fun breakdown(a: Main, page: LinearLayout, w: Window, short: Boolean) {
        val set = if (short) ActivityRows.Selection.shortWindow(a, w.first, w.at + 1).period
            else ActivityRows.SetOfRows(ActivityRows.accounting(a.s.db), w.first, w.at + 1, 0, true)
        // A family belongs to its root, not to the task or actor of a delegate.
        // Prefer the chat if the same profile/root also appears as a routine.
        val owners = HashMap<Pair<String, String>, Ranking>()
        fun ranking(rows: ActivityRows.SetOfRows): Ranking {
            val result = Ranking(rows)
            if (rows.source.isEmpty()) return result
            a.s.db.rawQuery(rows.rank(ActivityRows.WEEKLY, 0, -1), rows.args).use { c ->
                while (c.moveToNext()) {
                    val root = c.getString(0) to c.getString(1)
                    if (owners.putIfAbsent(root, result) != null) continue
                    result.total++
                    // SetOfRows rejects mixed origins and incomplete families. The
                    // first reading is the baseline, not a measured interval.
                    if (c.isNull(24)) continue
                    val row = ActivityRows.Row(c)
                    if (row.first > w.first) result.estimates[root] = Estimate(row, row.pp)
                }
            }
            return result
        }
        val chats = ranking(set)
        val routines = ranking(set.routines())
        summary(a, page, w, short, chats.share, routines.share)
        if (!short) {
            val provisional = hints(a, w, chats, routines, owners)
            PaceUI.gap(a, page, 10)
            val legend = "Calibrada: estimativa apoiada nas leituras do plano. " +
                "Provisória: revista a cada sincronização. Indisponível: faltam dados."
            page.addView(a.label(legend, 14, a.muted), -1, -2)
            if (provisional) {
                page.addView(a.label("Previsões fora da leitura não alteram o saldo.", 14, a.muted), -1, -2)
            }
        }
        section(a, page, chats, "Conversas", "plan")
        if (routines.total > 0) section(a, page, routines, "Rotinas", "plan-routine")
    }

    private fun section(a: Main, page: LinearLayout, ranking: Ranking, headingText: String, tag: String) {
        val set = ranking.set
        val estimated = ranking.estimates.values.toList()
        val confidence = !set.shortWindow && a.s.planProvider == "codex" && ActivityRows.hasConfidence(a.s.db)
        fun amount(pp: Double) = if (confidence && pp > 0 && pp < .05) a.percent(pp) else ActivityRows.weekly(a, pp)
        val total = ranking.total
        PaceUI.gap(a, page, 16)
        val heading = a.label(headingText, 18, a.fg).apply { isAccessibilityHeading = true }
        val count = if (total == 0) "Sem registros" else "${estimated.size} de $total"
        pair(a, page, heading, count, "$tag-count", a.muted)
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
                val strict = estimate.strict
                val provisional = estimate.marked > 0 || estimate.prediction > 0 || estimate.after > 0
                // The marker is already included in the metered subtotal. The
                // strict portion may be absent for a family with a prediction.
                val base = strict ?: estimate.metered
                val totalShare = base + estimate.prediction + estimate.after
                val key = if (provisional) "$tag-estimate" else "$tag-share"
                pair(a, list, label, amount(totalShare), key, a.accent)
                if (confidence || provisional) {
                    val status = when {
                        !provisional -> "Calibrada"
                        estimate.partial -> "Provisória · parcial"
                        else -> "Provisória"
                    }
                    list.addView(a.label(status, 14, a.muted).apply { this.tag = "$tag-status" }, -1, -2)
                }
                if (provisional) {
                    fun detail(text: String, pp: Double, suffix: String) {
                        if (pp > 0) pair(a, list, a.label(text, 14, a.muted),
                            amount(pp), "$tag-$suffix", a.accent)
                    }
                    if (estimate.prediction > 0 || estimate.after > 0) {
                        detail("Com leitura", base, "share")
                        if (estimate.marked > 0 && estimate.marked < base)
                            detail("Já incluída na leitura", estimate.marked, "included")
                        detail("Sem confirmação", estimate.prediction, "provisional")
                        detail("Após a leitura", estimate.after, "after")
                    }
                }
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
        if (total > estimated.size) {
            divider(a, page)
            pair(a, page, a.label(if (set.shortWindow) "Sem estimativa" else "Estimativa indisponível", 15, a.muted), (total - estimated.size).toString(),
                "$tag-missing", a.muted)
        }
    }

    private fun summary(a: Main, page: LinearLayout, w: Window, short: Boolean, chats: Double?, routines: Double?) {
        val assigned = (chats ?: 0.0) + (routines ?: 0.0)
        val card = a.box(false)
        val pad = a.dp(16)
        card.setPadding(pad, pad, pad, pad)
        card.background = a.shape(a.soft, 22)
        page.addView(card, -1, -2)
        val title = if (short) "Uso medido · 5 h" else "Uso medido · semana"
        card.addView(PaceUI.weight(a.label(title, 16, a.fg), 560), -1, -2)
        if (w.before > 0 && w.observed.isFinite()) {
            card.addView(a.label("Desde a primeira leitura", 14, a.fg), -1, -2)
        }
        fun percent(n: Double) = ActivityRows.weekly(a, n)
        val observed = w.observed
        if (observed.isFinite()) {
            val text = percent(observed)
            card.addView(PaceUI.weight(a.label(text, if (a.large()) 32 else 42, a.fg), 660).apply {
                tag = "plan-observed"
                contentDescription = "Uso observado: $text"
            }, -1, -2)
        } else {
            val state = if (w.first == w.at) "Uma leitura" else "Leituras parciais"
            card.addView(a.label(state, 18, a.fg), -1, -2)
        }
        val canSplit = observed.isFinite() && assigned <= observed + 1e-8
        val other = Screen.blend(a.soft, a.fg, .43f)
        if (canSplit && observed > 0) {
            PaceUI.gap(a, card, 10)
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
        }
        PaceUI.gap(a, card, 10)
        pair(a, card, a.label("Conversas (est.)", 15, a.fg),
            chats?.let(::percent) ?: "—", "plan-assigned", dot = a.fg)
        pair(a, card, a.label("Rotinas (est.)", 15, a.fg),
            routines?.let(::percent) ?: "—", "plan-routines", dot = a.accent)
        if (canSplit) {
            val rest = maxOf(0.0, observed - assigned)
            pair(a, card, a.label("Sem atribuição", 15, a.fg), percent(rest), "plan-rest", dot = other)
        } else if (observed.isFinite()) {
            card.addView(a.label("Estimativas acima da leitura", 15, a.fg), -1, -2)
        }
        if (w.before > 0) {
            PaceUI.gap(a, page, 6)
            pair(a, page, a.label("Antes da primeira leitura", 14, a.muted), percent(w.before), "plan-before", a.muted)
        }
    }

    private fun divider(a: Main, page: LinearLayout) {
        PaceUI.gap(a, page, 12)
        page.addView(View(a).apply { setBackgroundColor(a.track) }, -1, a.dp(1))
        PaceUI.gap(a, page, 12)
    }

    private fun groupProgress(a: Main, page: LinearLayout, group: Calibration.Group, short: Boolean) {
        val state = when (group.reason) {
            "active" -> "Ativa"
            "collecting" -> "Em treino"
            "validating" -> "Em validação"
            "unstable" -> "Instável"
            else -> "Pendente"
        }
        val reason = when (group.reason) {
            "ambiguous" -> "Há registros sem origem de pagamento confirmada."
            "coverage" -> "Faltam dados de atividade. Sincronize novamente."
            "insufficient" -> if (group.train < 6) "Faltam períodos com tarefas simultâneas."
                else "Faltam períodos com mais uso ou variação entre tarefas."
            "unstable" -> "As estimativas divergiram do uso observado. É preciso validar de novo."
            "unidentified" -> "Ainda não é possível separar o consumo de cada tarefa."
            "no_activity" -> "Nenhuma atividade da assinatura nesta janela."
            else -> null
        }
        val heading = a.label("Estimativa em grupo", 18, a.fg).apply { isAccessibilityHeading = true }
        pair(a, page, heading, state, "plan-group-state", a.accent)
        if (reason != null) {
            PaceUI.gap(a, page, 6)
            page.addView(a.label(reason, 15, a.muted).apply { tag = "plan-group-reason" }, -1, -2)
        }
        fun stat(label: String, count: Int, tag: String, minimum: Int = 0) {
            PaceUI.gap(a, page, 8)
            val value = if (count < minimum) "$count de $minimum" else count.toString()
            pair(a, page, a.label(label, 15, a.muted), value, "plan-group-$tag")
        }
        if (group.train > 0 || group.checks > 0 || group.reason == "collecting") {
            val duration = when {
                group.reason != "collecting" -> ""
                short -> " · 15 min"
                else -> " · 2 h"
            }
            stat("Blocos de treino$duration", group.train, "train", 6)
            stat("Blocos de validação", group.checks, "checks", 3)
        }
        if (group.active || group.assigned > 0) stat("Blocos atribuídos no histórico", group.assigned, "assigned")
        if (group.excluded > 0) stat("Blocos excluídos", group.excluded, "excluded")
        if (group.disagreements > 0) stat("Divergências", group.disagreements, "disagreements")
    }

    private fun calibration(a: Main, page: LinearLayout, short: Boolean) {
        val codex = a.s.planProvider == "codex"
        val entries = if (codex) Calibration.read(a, short) else null
        val group = if (codex) Calibration.group(a, short) else null
        if (group != null) {
            groupProgress(a, page, group, short)
            if (entries.isNullOrEmpty()) return
            divider(a, page)
            page.addView(PaceUI.weight(a.label("Tarefas isoladas", 16, a.fg), 600).apply {
                isAccessibilityHeading = true
            }, -1, -2)
            PaceUI.gap(a, page, 8)
        }
        if (entries.isNullOrEmpty()) {
            val version = a.bridgeVersion
            val supported = codex && (version == "1.3.0" || Releases.newer(version, "1.3.0"))
            val state = if (supported) "Sem amostras disponíveis" else "Calibração indisponível"
            page.addView(a.label(state, 16, a.muted), -1, -2)
            return
        }
        entries.sortedByDescending { it.ready }.forEachIndexed { i, e ->
            if (i > 0) divider(a, page)
            val model = e.model.replaceFirst("gpt-", "GPT-")
                .replace(Regex("-(astra|terra|sol|luna)$")) { " " + it.groupValues[1].replaceFirstChar(Char::uppercaseChar) }
            val name = a.label(model, 18, a.fg).apply { isAccessibilityHeading = true }
            pair(a, page, name, if (e.ready) "Ativo" else "Em treino", "plan-state", a.accent)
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
            fun stat(label: String, value: String, tag: String) {
                PaceUI.gap(a, page, 8)
                pair(a, page, a.label(label, 15, a.muted), value, tag)
            }
            stat("Amostras de treino", if (e.train < 6) "${e.train} de 6" else e.train.toString(), "plan-train")
            if (!e.ready) {
                val pp = a.number(e.pp)
                stat("Uso observado", if (e.pp < 6) "$pp de 6 p.p." else "$pp p.p.", "plan-pp")
            }
            stat("Validações", if (e.checks < 3) "${e.checks} de 3" else e.checks.toString(), "plan-checks")
        }
    }
}
