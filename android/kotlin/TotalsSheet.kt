package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.widget.LinearLayout
import android.widget.ScrollView
import br.com.tchello.pace.ActivityRows.API_COST
import br.com.tchello.pace.ActivityRows.EVENTS
import br.com.tchello.pace.ActivityRows.WEEKLY
import br.com.tchello.pace.ActivityRows.count

/** The selected day/hour and the ranking stay immutable while inspecting totals. */
internal class TotalsSheet(
    private val a: Main, private val set: ActivityRows.SetOfRows, private val row: ActivityRows.Row,
    private val initial: Int, private val shares: Boolean
) {
    private val body = a.box(false)
    private val hero = a.box(false)
    private val choices = a.box(false)
    private val breakdown = a.box(false)
    private val facts = a.box(true)
    private val values = row.values
    private var metric = initial
    private fun complete(i: Int) = row.known[i] == row.n && values[i] >= 0
    private fun known(i: Int) = row.known[i] > 0
    private fun partial(i: Int) = known(i) && !complete(i)
    private fun key(i: Int) = when (i) {
        API_COST -> ApiCost.LABEL
        WEEKLY -> if (set.shortWindow) "Uso de 5 h estimado" else "Uso semanal estimado"
        else -> ActivityRows.METRICS[i]
    }
    private fun available(i: Int) = when (i) {
        API_COST -> row.usd.isFinite()
        WEEKLY -> shares && row.displayShare.isFinite() && !row.partialShare
        EVENTS -> set.events
        else -> known(i)
    }
    private val subtotal = shares && !set.shortWindow && row.partialShare
    private fun value(i: Int) = when (i) {
        API_COST -> ApiCost.usd(row.usd)
        WEEKLY -> when {
            available(i) || subtotal -> row.displayLabel(a)
            else -> "—"
        }
        EVENTS -> count(values[CALLS])
        else -> row.value(i, false)
    }

    private fun period(): String {
        val from = set.from
        val to = set.to
        if (from == 0L) return "Sem data"
        if (to == Long.MAX_VALUE) return "Histórico com data"
        if (a.scope == Screen.CYCLE) return ActivityRows.range(a, set, from, to - 1)
        val date = a.date(from, "d MMM")
        val synced = a.s.pref.getLong("last_good", 0L)
        val end = if (synced in from until to && synced >= row.last) synced else to
        val until = if (end == to && Screen.day(to) != Screen.day(from)) "24:00" else a.date(end, "HH:mm")
        if (to - from <= Pace.HOUR) return "$date · ${a.date(from, "HH:mm")}–$until"
        return if (end < to) "$date · até $until" else date
    }

    fun show() {
        gap(body, 14)
        body.addView(hero, -1, -2)
        body.addView(choices, -1, -2)
        choices.visibility = GONE
        body.addView(breakdown, -1, -2)
        breakdown.addView(facts, -1, -2)
        refresh()
        if (!set.events) {
            if (listOf(INPUT, READ, WRITE).any(::known)) section(true)
            if (known(OUTPUT) || known(REASON)) section(false)
        }
        PaceUI.sheet(a, "Totais do período", body, period())
        (body.parent as? ScrollView)?.scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
    }

    private fun gap(parent: LinearLayout, n: Int) = PaceUI.gap(a, parent, n)
    private fun label(text: String, size: Int, weight: Int, ink: Int = a.fg) =
        PaceUI.weight(a.label(text, size, ink), weight)

    private fun refresh() {
        breakdown.visibility = VISIBLE
        hero.removeAllViews()
        choices.removeAllViews()
        facts.removeAllViews()
        facts.setPadding(0, 0, 0, 0)
        val limited = metric == WEEKLY && subtotal
        val caption = key(metric)
        val amount = when {
            limited -> ActivityRows.weekly(a, row.displayShare)
            metric in CALLS..REASON && partial(metric) -> count(values[metric])
            else -> value(metric)
        }
        val card = a.box(false)
        val line = a.box(true)
        a.flex(line, label(caption, 15, 550))
        card.addView(line, -1, -2)
        val size = if (a.narrow()) 39 else 46
        val big = label(amount, size, 670)
        big.tag = "totals-amount"
        big.letterSpacing = -.04f
        if (metric == API_COST && amount.startsWith("US$")) {
            big.text = SpannableString(amount).apply { setSpan(RelativeSizeSpan(.67f), 0, 3, 0) }
        }
        big.setAutoSizeTextTypeUniformWithConfiguration(12, size, 1, TypedValue.COMPLEX_UNIT_SP)
        big.maxLines = 1
        card.addView(big, -1, -2)
        card.tag = "totals-metric"
        val pad = a.dp(if (a.narrow()) 14 else 18)
        card.setPadding(pad, a.dp(12), pad, a.dp(12))
        hero.addView(card, -1, -2)
        val note = when {
            limited -> row.weeklyCoverage().ifEmpty { row.shareCoverage(a) }
            metric in CALLS..REASON && partial(metric) -> "${count(row.known[metric])} de ${count(row.n)} intervalos"
            available(metric) -> ""
            metric == API_COST -> "Sem preço ou dados suficientes"
            metric == WEEKLY -> if (row.waiting) "Aguarda leitura" else "Estimativa indisponível"
            else -> "Sem dados"
        }
        if (note.isNotEmpty()) card.addView(a.label(note, 14, a.fg), -1, -2)
        if (!set.events) {
            for (i in intArrayOf(WEEKLY, API_COST, INPUT, OUTPUT, READ, WRITE, REASON, CALLS)) {
                if (i == metric || (i != initial && !available(i) && !(i == WEEKLY && subtotal))) continue
                val item = SessionViews.pair(a, a.label(key(i), 15, a.fg), label(value(i), 15, 570, a.accent))
                item.tag = "totals-option-$i"
                item.setPadding(a.dp(8), a.dp(4), a.dp(8), a.dp(4))
                SessionViews.action(item)
                a.touch(item, Color.TRANSPARENT, 12) {
                    metric = i
                    choices.visibility = GONE
                    refresh()
                    body.post { (body.parent as? ScrollView)?.scrollTo(0, 0) }
                    hero.getChildAt(0).requestFocus()
                }
                choices.addView(item, -1, -2)
            }
            averages()
        }
        if (choices.childCount == 0) {
            card.background = a.shape(a.soft, 24)
            return
        }
        val arrow = SessionViews.Fold(a)
        line.addView(arrow, a.dp(24), a.dp(24))
        val spoken = listOf(amount.takeUnless { it == "—" }.orEmpty(), note)
            .filter { it.isNotEmpty() }.joinToString(". ")
        card.contentDescription = "$caption: $spoken. Alterar métrica"
        card.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        SessionViews.action(card)
        arrow.expanded(card, false)
        a.touch(card, a.soft, 24) {
            val open = choices.visibility != VISIBLE
            choices.visibility = if (open) VISIBLE else GONE
            breakdown.visibility = if (open) GONE else VISIBLE
            arrow.expanded(card, open)
        }
    }

    private fun averages() {
        if (metric == CALLS || !known(CALLS)) {
            facts.setPadding(0, 0, 0, a.dp(16))
            return
        }
        facts.setPadding(0, a.dp(15), 0, a.dp(15))
        val calls = values[CALLS]
        val mean = when {
            !complete(CALLS) || calls <= 0 -> null
            metric == API_COST && available(metric) -> ApiCost.usd(row.usd / calls)
            metric in INPUT..REASON && complete(metric) -> count(Math.round(values[metric].toDouble() / calls))
            else -> null
        }
        val stacked = a.large() || (mean != null && (mean.length > 10 || value(CALLS).length > 10))
        fun fact(name: String, number: String) {
            if (stacked) {
                facts.orientation = LinearLayout.VERTICAL
                facts.addView(SessionViews.pair(a, a.label(name, 15, a.muted), label(number, 17, 600)), -1, -2)
            } else {
                facts.orientation = LinearLayout.HORIZONTAL
                val cell = a.box(false)
                if (facts.childCount > 0) {
                    facts.addView(View(a).apply { setBackgroundColor(a.track) }, a.dp(1), -1)
                    cell.setPadding(a.dp(if (a.narrow()) 12 else 18), 0, 0, 0)
                }
                cell.isScreenReaderFocusable = true
                cell.addView(a.label(name, 14, a.muted), -1, -2)
                cell.addView(label(number, if (a.narrow()) 19 else 21, 620), -1, -2)
                a.flex(facts, cell)
            }
        }
        fact("Chamadas", value(CALLS))
        if (mean != null) fact("Por chamada", mean)
    }

    private fun section(input: Boolean) {
        val id = if (input) "totals-input" else "totals-output"
        val title = if (input) "Entrada total" else key(OUTPUT)
        val part = if (input) READ else REASON
        // inp excludes both cache counters. Reasoning, in contrast, is part of outp.
        val total = if (input) {
            if (complete(INPUT) && complete(READ) && complete(WRITE))
                values[INPUT].toBigInteger() + values[READ].toBigInteger() + values[WRITE].toBigInteger()
            else null
        } else if (complete(OUTPUT)) values[OUTPUT].toBigInteger() else null
        val amount = when {
            !input -> value(OUTPUT)
            total != null -> String.format(Main.PT, "%,d", total)
            else -> "—"
        }
        val denominator = total?.takeIf { complete(part) && values[part].toBigInteger() <= it }
        val ratio = denominator?.takeIf { it.signum() > 0 }?.let { values[part] / it.toDouble() }
        val percent = ratio?.let { a.percent(100 * it) }
        val extras = a.box(false)
        extras.visibility = GONE
        extras.tag = "$id-details"
        extras.setPadding(0, 0, 0, a.dp(12))
        fun detail(name: String, text: String) {
            val line = SessionViews.pair(a, a.label(name, 15, a.muted), label(text, 15, 540))
            line.minimumHeight = a.dp(32)
            extras.addView(line, -1, -2)
        }
        if (input) {
            detail(key(INPUT), value(INPUT))
            detail(key(WRITE), value(WRITE))
        } else if (denominator != null) detail("Demais tokens", count(values[OUTPUT] - values[REASON]))
        val expandable = extras.childCount > 0
        val name = key(part)
        val header = a.box(false)
        header.tag = id
        val top = a.box(true)
        val headline = SessionViews.pair(a, label(title, 16, 600), label(amount, 16, 630))
        a.flex(top, headline)
        val fold = SessionViews.Fold(a)
        if (expandable) {
            headline.setPadding(0, 0, a.dp(4), 0)
            top.addView(fold, a.dp(24), a.dp(24))
        }
        header.addView(top, -1, -2)
        if (ratio != null) {
            gap(header, 7)
            val bar = Proportion(a, ratio)
            bar.tag = "$id-bar"
            header.addView(bar, -1, a.dp(9))
            gap(header, 6)
        }
        val caption = a.box(false)
        fun display(open: Boolean) {
            caption.removeAllViews()
            val showExact = open || percent == null
            val left = if (open && percent != null) "$name  $percent" else name
            val right = if (showExact) label(value(part), 15, 540) else label(percent!!, 15, 600, a.accent)
            caption.addView(SessionViews.pair(a, a.label(left, 15, a.muted), right), -1, -2)
            extras.visibility = if (open) VISIBLE else GONE
            header.setPadding(0, a.dp(15), 0, a.dp(if (open) 0 else 15))
            header.contentDescription = listOfNotNull(title, amount, name, percent,
                value(part).takeIf { open || percent == null }).joinToString(", ")
            if (expandable) fold.expanded(header, open)
        }
        header.addView(caption, -1, -2)
        if (expandable) {
            SessionViews.action(header)
            a.touch(header, Color.TRANSPARENT, 12) {
                val open = extras.visibility != VISIBLE
                display(open)
                if (open) reveal(extras)
            }
        }
        display(false)
        breakdown.addView(View(a).apply { setBackgroundColor(a.track) }, -1, a.dp(1))
        breakdown.addView(header, -1, -2)
        breakdown.addView(extras, -1, -2)
    }

    private fun reveal(view: View) {
        view.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                v.removeOnLayoutChangeListener(this)
                if (v.isShown) v.requestRectangleOnScreen(Rect(0, 0, v.width, v.height), true)
            }
        })
    }

    private class Proportion(a: Main, private val share: Double) : View(a) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val used = a.accent
        private val rest = a.track
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val gap = if (share > 0 && share < 1) h / 3 else 0f
            val end = ((w - gap) * share).toFloat()
            fill.color = used
            if (share > 0) canvas.drawRoundRect(0f, 0f, end, h, h / 2, h / 2, fill)
            fill.color = rest
            if (share < 1) canvas.drawRoundRect(end + gap, 0f, w, h, h / 2, h / 2, fill)
        }
    }

    private companion object {
        const val CALLS = 0
        const val INPUT = 1
        const val OUTPUT = 2
        const val READ = 3
        const val WRITE = 4
        const val REASON = 5
    }
}
