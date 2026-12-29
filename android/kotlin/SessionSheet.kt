package br.com.tchello.pace

import android.content.res.ColorStateList
import android.database.Cursor
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import br.com.tchello.pace.SessionUsage.Part
import com.google.android.material.shape.MaterialShapeDrawable
import java.util.function.Consumer

/** Local exploration only: the activity's filters, metric and page are read-only. */
internal class SessionSheet private constructor(
    private val a: Main,
    private val set: ActivityRows.SetOfRows,
    private val row: ActivityRows.Row,
    rankingMetric: Int?
) {
    companion object {
        private const val PAGE = 6

        @JvmStatic @JvmOverloads fun show(a: Main, set: ActivityRows.SetOfRows, row: ActivityRows.Row, rankingMetric: Int? = null) {
            SessionSheet(a, set, row, rankingMetric).open()
        }

        fun returnToAlias(a: Main, set: ActivityRows.SetOfRows, row: ActivityRows.Row, metric: Int) {
            val sheet = SessionSheet(a, set, row, metric)
            sheet.open()
            sheet.body.findViewWithTag<View>("session-more")?.performClick()
            sheet.body.findViewWithTag<View>("session-alias")?.let { action ->
                action.post {
                    if (action.isShown) {
                        a.reading.focus(action)
                        action.requestRectangleOnScreen(Rect(0, 0, action.width, action.height), true)
                    }
                }
            }
        }

        @JvmStatic fun validShare(pp: Double, origins: Int, origin: String?): Boolean =
            pp.isFinite() && pp in 0.0..100.0 && origins == 1 && origin == "assinatura"
    }

    private val usage = SessionUsage(a, set, row, rankingMetric)
    private val limitLabel = if (set.shortWindow) "Uso de 5 h estimado" else "Uso semanal estimado"
    private val scroll = ScrollView(a)
    private val body = a.box(false)
    private val summary = a.box(false)
    private val choices = a.box(false)
    private val inspection = a.box(false)
    private val gaps = a.box(false)
    private val results = a.box(false)
    private val details = a.box(false)
    private val expanded = mutableSetOf<Part>()
    private var metric = usage.initial
    private var actorLimit = PAGE
    private var modelLimit = PAGE
    private var actors = usage.actors.isNotEmpty()
    private var tabs = emptyList<TextView>()
    private var agent = ""
    private var task = ""

    private fun open() {
        val inset = a.dp(if (a.large() || a.narrow()) 14 else 20)
        body.setPadding(inset, a.dp(18), inset, a.dp(4))
        heading()
        gap(body, 10)
        body.addView(summary, MATCH_PARENT, WRAP_CONTENT)
        choices.visibility = GONE
        hero()
        body.addView(inspection, MATCH_PARENT, WRAP_CONTENT)
        inspection.addView(gaps, MATCH_PARENT, WRAP_CONTENT)
        gap(inspection, 10)
        if (actors && usage.models.size > 1) {
            val people = a.label("Participantes", 14, a.fg)
            val models = a.label("Modelos", 14, a.fg)
            people.tag = "session-actors"
            models.tag = "session-models"
            tabs = listOf(people, models)
            inspection.addView(SessionViews.switcher(a, people, models), MATCH_PARENT, WRAP_CONTENT)
            gap(inspection, 6)
        } else if (actors || usage.models.size > 1) {
            val label = text(inspection, if (actors) "Participantes" else "Modelos", 16, a.fg)
            label.isAccessibilityHeading = true
            PaceUI.weight(label, 580)
            gap(inspection, 4)
        }
        inspection.addView(results, MATCH_PARENT, WRAP_CONTENT)
        distribution()
        if (usage.named && set.ledger && !actors) {
            val children = a.s.delegates(row.agent, row.id)
            if (children > 0) {
                gap(inspection, 6)
                val whole = if (row.kind == "rotina") "na rotina inteira" else "na conversa inteira"
                val noun = if (children == 1) "delegação confirmada" else "delegações confirmadas"
                text(inspection, "${ActivityRows.count(children.toLong())} $noun $whole", 14, a.muted)
            }
        }
        gap(inspection, 4)
        disclosure(inspection, details, "session-more", "Ver detalhes", "Ocultar detalhes", ::facts)
        scroll.tag = "session-scroll"
        scroll.addView(body, MATCH_PARENT, WRAP_CONTENT)

        // Keep the platform alert (including Main's lifecycle and fixed Fechar action).
        // Use Material's shape with the resolved app color, even on the fallback palette.
        val dialog = a.alert().setView(scroll).setPositiveButton("Fechar", null).create()
        dialog.window?.let { window ->
            window.setBackgroundDrawable(InsetDrawable(ColorDrawable(Color.TRANSPARENT), a.dp(12)))
            window.setLayout(minOf(a.dp(560), a.windowManager.currentWindowMetrics.bounds.width()), WRAP_CONTENT)
        }
        a.showDialog(dialog)
        dialog.findViewById<View>(android.R.id.content)?.apply {
            background = MaterialShapeDrawable().apply {
                fillColor = ColorStateList.valueOf(a.bg)
                setCornerSize(a.dp(28).toFloat())
            }
            clipToOutline = true
        }
    }

    private fun heading() {
        val place = if (usage.named) ActivityRows.channel(a, row.agent, row.id) else ""
        val routine = if (usage.named) ActivityRows.safe(a.s.routine(row.agent, row.id)) else ""
        val label = if (usage.named) ActivityRows.label(a, row.agent, row.id) else row.title(a, set)
        val title = when {
            label.isNotEmpty() -> label
            routine.isNotEmpty() -> routine
            place.isNotEmpty() -> place
            row.kind == "rotina" -> "Rotina"
            row.kind == "chat" -> "Conversa"
            else -> "Atividade"
        }
        val heading = text(body, title, 20, a.fg)
        heading.tag = "session-title"
        heading.breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
        heading.isAccessibilityHeading = true
        val who = if (usage.named) ActivityRows.name(row.agent) else ""
        val context = (if (place.isEmpty() || place.equals(title, true)) who else place)
            .takeUnless { it.equals(title, true) }.orEmpty()
        agent = who.takeUnless { it.equals(context, true) || it.equals(title, true) }.orEmpty()
        task = routine.takeUnless { it.equals(title, true) || it.equals(context, true) }.orEmpty()
        val period = when {
            set.shortWindow -> ActivityRows.range(a, set, set.from, set.to - 1).replace(" – ", "–")
            set.from == 0L -> "Sem data confirmada"
            set.to == Long.MAX_VALUE -> "Histórico"
            set.preview || a.scope == Screen.CYCLE -> "Ciclo · ${ActivityRows.range(a, set, set.from, set.to - 1)}"
            set.to - set.from <= 3600L -> a.date(set.from, "dd/MM · HH:mm") + "–" + a.date(set.to, "HH:mm")
            else -> a.date(set.from, "d 'de' MMM")
        }
        val prefix = if (context.isEmpty()) "" else "$context · "
        text(body, prefix + period, 14, a.muted).tag = "session-period"
    }

    private fun unit(which: Int) = when (which) {
        ActivityRows.WEEKLY -> limitLabel
        ActivityRows.API_COST -> ApiCost.LABEL
        else -> ActivityRows.METRICS[which]
    }

    private fun value(r: ActivityRows.Row, which: Int): String = when {
        which == ActivityRows.WEEKLY && r.waiting -> "Aguarda leitura"
        !usage.value(r, which).isFinite() -> "Sem dados"
        which == ActivityRows.WEEKLY -> if (r.confidence || r.partialShare) r.displayLabel(a)
            else ActivityRows.weekly(a, usage.value(r, which))
        which == ActivityRows.API_COST -> ApiCost.usd(r.usd)
        else -> ActivityRows.count(r.values[if (which == ActivityRows.EVENTS) 0 else which])
    }

    private fun suffix(r: ActivityRows.Row, which: Int) = if (SessionUsage.partial(r, which)) " · parcial" else ""

    private fun caption(r: ActivityRows.Row, which: Int): String {
        val window = if (set.shortWindow && which != ActivityRows.WEEKLY && which == metric) " · 5 h" else ""
        return unit(which) + window + suffix(r, which)
    }

    private fun hero() {
        inspection.visibility = VISIBLE
        gaps.removeAllViews()
        summary.removeAllViews()
        choices.removeAllViews()
        val button = a.box(false)
        val top = a.box(true)
        val fold = SessionViews.Fold(a)
        val title = caption(row, metric)
        val missing = !usage.value(row, metric).isFinite()
        val amount = if (metric == ActivityRows.WEEKLY && missing && !row.waiting) "Indisponível" else value(row, metric)
        a.flex(top, PaceUI.weight(a.label(title, 15, a.fg), 550))
        top.addView(fold, a.dp(22), a.dp(22))
        button.addView(top, MATCH_PARENT, WRAP_CONTENT)
        val size = if (missing) 24 else if (a.large()) 32 else 42
        val number = text(button, amount, size, a.fg)
        number.tag = "session-amount"
        number.contentDescription = "$title: $amount"
        button.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        number.letterSpacing = -.035f
        val field = if (metric == ActivityRows.EVENTS) 0 else metric
        if (metric == ActivityRows.API_COST || metric == ActivityRows.WEEKLY && !missing) {
            number.setAutoSizeTextTypeUniformWithConfiguration(14, size, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            number.maxLines = 1
        }
        if (!missing && metric <= ActivityRows.EVENTS) {
            // Only shorten when it really helps. Keep the full count visible and spoken.
            val brief = ActivityRows.compact(row.values[field])
            if (brief != amount) {
                val exact = text(button, amount, 15, a.fg)
                exact.visibility = GONE
                number.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                    val full = number.paint.measureText(amount)
                    val shorten = full > right - left && number.paint.measureText(brief) < full
                    val next = if (shorten) brief else amount
                    if (!next.contentEquals(number.text)) number.text = next
                    exact.visibility = if (shorten) VISIBLE else GONE
                }
            }
        }
        val coverage = when {
            metric == ActivityRows.WEEKLY && usage.weeklyDetail && !row.waiting -> row.weeklyCoverage()
            SessionUsage.partial(row, metric) ->
                "${ActivityRows.count(row.known[field])} de ${ActivityRows.count(row.n)} intervalos"
            else -> ""
        }
        if (coverage.isNotEmpty()) text(button, coverage, 14, a.fg)
        if (!set.events) metricOptions()
        val spoken = listOf("$title: $amount", coverage).filter { it.isNotEmpty() }.joinToString(". ")
        button.isScreenReaderFocusable = true
        if (choices.childCount > 0) {
            button.tag = "session-metric"
            button.contentDescription = "$spoken. Alterar métrica"
            SessionViews.action(button)
            fold.expanded(button, false)
            a.touch(button, a.soft, 24) {
                val open = choices.visibility != VISIBLE
                choices.visibility = if (open) VISIBLE else GONE
                inspection.visibility = if (open) GONE else VISIBLE
                fold.expanded(button, open)
                if (open) reveal(choices.getChildAt(0))
            }
        } else {
            fold.visibility = GONE
            button.contentDescription = spoken
            button.background = a.shape(a.soft, 24)
        }
        button.setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(12))
        summary.addView(button, MATCH_PARENT, WRAP_CONTENT)
        summary.addView(choices, MATCH_PARENT, WRAP_CONTENT)
        if (metric == ActivityRows.WEEKLY && usage.weeklyDetail && row.weeklyGaps > 0) {
            val count = if (row.weeklyGaps == 1L) "1 intervalo" else "${ActivityRows.count(row.weeklyGaps)} intervalos"
            val items = a.box(false)
            items.tag = "session-gap-items"
            disclosure(gaps, items, "session-gaps", "Ver $count sem estimativa", "Ocultar intervalos") {
                intervals(it, 0, null, gapsOnly = true)
            }
        }
    }

    private fun metricOptions() {
        for (other in intArrayOf(ActivityRows.WEEKLY, ActivityRows.API_COST, 2, 1, 0, 3, 4, 5)) {
            if (other == metric || (other != usage.initial && !usage.value(row, other).isFinite())) continue
            val option = SessionViews.pair(a, a.label(caption(row, other), 15, a.fg),
                PaceUI.weight(a.label(value(row, other), 15, a.accent), 580))
            option.tag = "session-metric-$other"
            a.touch(option, Color.TRANSPARENT, 12) {
                metric = other
                choices.visibility = GONE
                hero()
                distribution()
                details.removeAllViews()
                if (details.visibility == VISIBLE) facts(details)
                summary.getChildAt(0).requestFocus()
                reveal(summary)
            }
            SessionViews.action(option)
            option.setPadding(a.dp(10), 0, a.dp(10), 0)
            choices.addView(option, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun distribution() {
        results.removeAllViews()
        tabs.forEachIndexed { index, tab ->
            val selected = (index == 0) == actors
            PaceUI.weight(tab, if (selected) 650 else 470)
            tab.isSelected = selected
            tab.setTextColor(if (selected) a.fg else a.muted)
            a.touch(tab, if (selected) a.soft else Color.TRANSPARENT, 24) {
                if (!tab.isSelected) {
                    actors = index == 0
                    distribution()
                }
            }
        }
        val parts = usage.ranked(if (actors) usage.actors else usage.models, metric)
        if (parts.isEmpty()) return
        if (actors && usage.participant("").isEmpty()) {
            text(results, "Principal sem uso identificado", 14, a.muted)
        }
        page(parts, 0)
    }

    private fun page(parts: List<Part>, offset: Int) {
        val limit = if (actors) actorLimit else modelLimit
        val total = usage.value(row, metric)
        for (i in offset until minOf(limit, parts.size)) {
            if (i > 0) gap(results, 2)
            item(parts[i], i, i == parts.lastIndex, actors || parts.size > 1, total)
        }
        if (parts.size > limit) {
            val label = if (actors) "Mais participantes" else "Mais modelos"
            val more = ActivityRows.link(a, "$label · ${ActivityRows.count((parts.size - limit).toLong())}") {
                val button = results.findViewWithTag<View>("session-next")
                val focus = button.hasFocus()
                results.removeView(button)
                if (actors) actorLimit += PAGE else modelLimit += PAGE
                page(parts, limit)
                val next = results.findViewWithTag<View>("session-part-$limit")
                if (focus) next.requestFocus()
                reveal(next)
            }
            more.tag = "session-next"
            results.addView(more, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun item(part: Part, index: Int, last: Boolean, compare: Boolean, total: Double) {
        val item = a.box(false)
        val head = a.box(false)
        val line = a.box(true)
        val detail = a.box(false)
        val amount = value(part.row, metric) + suffix(part.row, metric)
        val label = PaceUI.weight(a.label(part.title, 16, a.fg), 550)
        if (compare) {
            val number = PaceUI.weight(a.label(amount, 16, a.fg), 640)
            number.tag = "session-part-value"
            a.flex(line, SessionViews.pair(a, label, number))
        } else a.flex(line, label)
        val arrow = SessionViews.Fold(a)
        PaceUI.gap(a, line, 8)
        line.addView(arrow, a.dp(20), a.dp(20))
        head.addView(line, MATCH_PARENT, WRAP_CONTENT)
        val spoken = StringBuilder("${part.title}, ${unit(metric)}: $amount")
        if (actors) {
            // A single model inherits the participant amount. Split amounts only
            // for a real model change, on the same grid as the participant.
            val models = a.box(false)
            models.setPadding(0, 0, a.dp(28), 0)
            head.addView(models, MATCH_PARENT, WRAP_CONTENT)
            if (part.row.models == 1) {
                text(models, part.row.model, 14, a.muted)
                spoken.append(", ").append(part.row.model)
            } else {
                val split = usage.ranked(part.breakdown, metric)
                for (model in split.take(PAGE)) {
                    val used = value(model.row, metric) + suffix(model.row, metric)
                    models.addView(SessionViews.pair(a, a.label(model.title, 14, a.muted),
                        a.label(used, 14, a.muted)), MATCH_PARENT, WRAP_CONTENT)
                    spoken.append(", ${model.title}: $used")
                }
                if (split.size > PAGE) {
                    val rest = split.size - PAGE
                    val count = if (rest == 1) "+1 modelo" else "+${ActivityRows.count(rest.toLong())} modelos"
                    text(models, count, 14, a.muted)
                    spoken.append(", $count")
                }
            }
        }
        val n = usage.value(part.row, metric)
        if (compare && (index > 0 || !last) && n > 0 && total > 0 &&
            !SessionUsage.partial(row, metric) && !(metric == ActivityRows.WEEKLY && row.partialShare)) {
            gap(head, 5)
            head.addView(SessionViews.bar(a, n, total), MATCH_PARENT, a.dp(4))
        }
        head.tag = "session-part-$index"
        head.contentDescription = spoken.toString()
        head.isScreenReaderFocusable = true
        SessionViews.action(head)
        fun display(open: Boolean) {
            arrow.expanded(head, open)
            item.background = if (open) SessionViews.surface(a, a.panel, true, true) else null
            if (open && detail.childCount == 0) breakdown(detail, part)
            detail.visibility = if (open) VISIBLE else GONE
        }
        a.touch(head, Color.TRANSPARENT, 12) {
            val show = !expanded.remove(part)
            if (show) expanded.add(part)
            display(show)
            if (show) reveal(detail.getChildAt(0))
        }
        head.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8))
        item.addView(head, MATCH_PARENT, WRAP_CONTENT)
        detail.setPadding(a.dp(14), 0, a.dp(14), a.dp(12))
        detail.tag = "session-breakdown-$index"
        display(part in expanded)
        item.addView(detail, MATCH_PARENT, WRAP_CONTENT)
        item.clipToOutline = true
        results.addView(item, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun breakdown(target: LinearLayout, part: Part) {
        val r = part.row
        text(target, ActivityRows.range(a, set, r.first, r.last), 14, a.muted)
        if (metric == ActivityRows.WEEKLY && usage.weeklyDetail && !r.waiting && r.n < row.n) {
            r.weeklyCoverage().takeIf { it.isNotEmpty() }?.let { text(target, it, 14, a.muted) }
        }
        val inline = if (actors) PAGE else 0
        if (part.breakdown.size > inline) {
            text(target, if (actors) "Outros modelos" else "Participantes", 14, a.muted)
            val lines = a.box(false)
            target.addView(lines, MATCH_PARENT, WRAP_CONTENT)
            cross(lines, usage.ranked(part.breakdown, metric).drop(inline), 0)
        }
        gap(target, 6)
        counters(target, r)
        if (r.n > 1 && r.n < row.n) {
            val list = a.box(false)
            list.tag = "session-part-items"
            disclosure(target, list, "session-part-intervals", "Ver ${ActivityRows.count(r.n)} intervalos",
                "Ocultar intervalos") { intervals(it, 0, part) }
        }
    }

    private fun cross(target: LinearLayout, parts: List<Part>, offset: Int) {
        val end = minOf(offset + PAGE, parts.size)
        for (i in offset until end) {
            val p = parts[i]
            fact(target, p.title, value(p.row, metric) + suffix(p.row, metric))
        }
        if (end < parts.size) {
            val more = ActivityRows.link(a, if (actors) "Mais modelos" else "Mais participantes") {}
            more.setOnClickListener { v ->
                target.removeView(v)
                cross(target, parts, end)
                reveal(target.getChildAt(end))
            }
            target.addView(more, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun counters(parent: LinearLayout, r: ActivityRows.Row) {
        if (set.events) return
        if (r.usd.isFinite() && metric != ActivityRows.API_COST) fact(parent, ApiCost.LABEL, ApiCost.usd(r.usd))
        if (usage.share && metric != ActivityRows.WEEKLY) fact(parent, limitLabel, value(r, ActivityRows.WEEKLY))
        for (i in 0 until ActivityRows.EVENTS) {
            if (i != metric && r.known[i] > 0) fact(parent, ActivityRows.LABELS[i] + suffix(r, i), value(r, i))
        }
    }

    private fun facts(target: LinearLayout) {
        if (task.isNotEmpty()) text(target, task, 15, a.fg)
        if (agent.isNotEmpty()) fact(target, "Agente", agent)
        if (!set.events) {
            val origin = row.modality()
            if (!origin.isNullOrEmpty()) fact(target, "Origem", origin)
        }
        fact(target, "Atividade", ActivityRows.range(a, set, row.first, row.last))
        counters(target, row)
        if (usage.named) {
            val alias = ActivityRows.link(a, "Editar apelido") { AliasEditor.open(a, set, row, metric) }
            alias.tag = "session-alias"
            target.addView(alias, MATCH_PARENT, WRAP_CONTENT)
        }
        if (row.n == 1L) {
            intervals(target, 0, null)
        } else if (row.n > 1) {
            val items = a.box(false)
            items.tag = "session-items"
            disclosure(target, items, "session-intervals", "Ver ${ActivityRows.count(row.n)} intervalos",
                "Ocultar intervalos") { intervals(it, 0, null) }
        }
    }

    private fun intervals(target: LinearLayout, offset: Int, part: Part?, gapsOnly: Boolean = false) {
        val size = if (gapsOnly) row.weeklyGaps else part?.row?.n ?: row.n
        usage.intervals(a.s.db, offset, part, actors, gapsOnly).use { c ->
            while (c.moveToNext()) {
                val model = c.getString(3).orEmpty()
                val who = if (usage.named) usage.participant(c.getString(6)) else {
                    val agent = c.getString(0).orEmpty()
                    ActivityRows.label(a, agent, c.getString(1).orEmpty()).ifEmpty { ActivityRows.name(agent) }
                }
                val context = when {
                    set.filter == 3 -> who
                    who.isEmpty() -> model
                    else -> "$who · $model"
                }
                if (row.n == 1L && !gapsOnly) {
                    text(target, context + (if (set.events) "" else " · ${c.getString(9)}"), 15, a.muted)
                } else interval(target, c, context)
            }
        }
        if (size > offset + ActivityRows.PER_PAGE) {
            val more = ActivityRows.link(a, "Mais intervalos") {}
            more.setOnClickListener { v ->
                target.removeView(v)
                intervals(target, offset + ActivityRows.PER_PAGE, part, gapsOnly)
            }
            target.addView(more, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun interval(target: LinearLayout, c: Cursor, context: String) {
        val hasShare = usage.hasIntervalShare(c)
        val share = if (hasShare) ActivityRows.weekly(a, c.getDouble(7)) else "Sem dados"
        val cost = if (set.events) null else c.getColumnIndexOrThrow("api_usd").takeUnless(c::isNull)
            ?.let { ApiCost.usd(c.getDouble(it)) }
        val amount = when (metric) {
            ActivityRows.WEEKLY -> if (usage.weeklyDetail && !hasShare) usage.missingWeekly(c) else share
            ActivityRows.API_COST -> cost ?: "Sem dados"
            ActivityRows.EVENTS -> ActivityRows.count(c.getLong(8))
            else -> if (c.isNull(10 + metric)) "Sem dados" else ActivityRows.count(c.getLong(10 + metric))
        }
        val period = ActivityRows.range(a, set, c.getLong(4), c.getLong(5))
        val item = a.box(false)
        val head = a.box(true)
        val pair = SessionViews.pair(a, a.label(period, 14, a.fg), PaceUI.weight(a.label(amount, 14, a.fg), 580))
        pair.isScreenReaderFocusable = false
        a.flex(head, pair)
        item.addView(head, MATCH_PARENT, WRAP_CONTENT)
        text(item, context, 14, a.muted)
        item.isScreenReaderFocusable = true
        val spoken = "$period, $context, ${unit(metric)}: $amount"
        item.contentDescription = spoken
        item.setPadding(0, a.dp(5), 0, a.dp(5))
        // An assistant event has no additional counters to reveal.
        if (!set.events) {
            val fold = SessionViews.Fold(a)
            head.addView(fold, a.dp(24), a.dp(24))
            val info = buildString {
                append(c.getString(8)).append(" · ").append(c.getString(9))
                for (i in 0 until ActivityRows.EVENTS) {
                    if (i != metric && !c.isNull(10 + i)) {
                        append('\n').append(ActivityRows.LABELS[i]).append(": ").append(ActivityRows.count(c.getLong(10 + i)))
                    }
                }
                if (hasShare && metric != ActivityRows.WEEKLY) append('\n').append(limitLabel).append(": ").append(share)
                if (cost != null && metric != ActivityRows.API_COST) append('\n').append(ApiCost.LABEL).append(": ").append(cost)
            }
            val full = text(item, info, 14, a.fg)
            full.visibility = GONE
            fold.expanded(item, false)
            a.touch(item, Color.TRANSPARENT, 12) {
                val open = full.visibility == GONE
                fold.expanded(item, open)
                full.visibility = if (open) VISIBLE else GONE
                item.contentDescription = if (open) "$spoken. $info" else spoken
                if (open) reveal(full)
            }
            SessionViews.action(item)
        }
        target.addView(item, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun fact(parent: LinearLayout, key: String, value: String) {
        val pair = SessionViews.pair(a, a.label(key, 15, a.muted), PaceUI.weight(a.label(value, 15, a.fg), 540))
        parent.addView(pair, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun disclosure(
        parent: LinearLayout, content: LinearLayout, tag: String, show: String, hide: String,
        populate: Consumer<LinearLayout>
    ) {
        content.visibility = GONE
        val button = ActivityRows.link(a, show) {}
        button.tag = tag
        button.stateDescription = "Recolhido"
        button.setOnClickListener {
            val open = content.visibility != VISIBLE
            if (open && content.childCount == 0) populate.accept(content)
            content.visibility = if (open) VISIBLE else GONE
            button.text = if (open) hide else show
            button.stateDescription = if (open) "Expandido" else "Recolhido"
            if (open && content.childCount != 0) reveal(content.getChildAt(0))
        }
        parent.addView(button, MATCH_PARENT, WRAP_CONTENT)
        parent.addView(content, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun reveal(view: View) {
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int
            ) {
                v.removeOnLayoutChangeListener(this)
                if (v.isShown) {
                    val rect = Rect(0, 0, v.width, minOf(v.height, scroll.height / 2))
                    v.requestRectangleOnScreen(rect, true)
                }
            }
        })
    }

    private fun text(parent: LinearLayout, value: String, size: Int, color: Int): TextView {
        val label = a.label(value, size, color)
        parent.addView(label, MATCH_PARENT, WRAP_CONTENT)
        return label
    }

    private fun gap(parent: LinearLayout, dp: Int) {
        parent.addView(View(a), MATCH_PARENT, a.dp(dp))
    }
}
