package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.SpannableString
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.TreeMap
import kotlin.math.abs

/** Weekly outlook, shared by the plan, graph legend and settings. */
internal class ForecastSheet(private val a: Main) {
    private val p = a.p
    private val body = a.box(false)
    private val details = a.box(false)

    private fun gap(parent: LinearLayout, dp: Int) = PaceUI.gap(a, parent, dp)

    private fun pair(parent: LinearLayout, key: String, value: String) {
        parent.addView(SessionViews.pair(a, a.label(key, 15, a.muted),
            PaceUI.weight(a.label(value, 15, a.fg), 600)), -1, -2)
    }

    private fun heading(title: String) {
        if (details.childCount > 0) gap(details, 16)
        val label = PaceUI.weight(a.label(title, 17, a.fg), 650)
        label.isAccessibilityHeading = true
        details.addView(label, -1, -2)
        gap(details, 4)
    }

    private fun time(at: Long) = a.date(at, if (at % 3600L == 0L) "H'h'" else "HH:mm")
    private fun dated(at: Long) = "${a.date(at, "d MMM")} às ${time(at)}"
    private fun target(at: Long) = when {
        at == p.reset -> "Na renovação"
        Screen.day(at) == Screen.day(a.now()) -> "Hoje às ${time(at)}"
        else -> dated(at)
    }

    fun show() {
        if (p.t <= 0) {
            a.explain("Previsão indisponível", "Sem leitura do plano.")
            return
        }
        val opened = a.now()
        val stale = a.stale()
        val heading = PaceUI.sheet(a, populate(stale), body)
        heading.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        // Keep the rightmost percent sign clear of the scroll thumb at large font scales.
        val scroll = body.parent as ScrollView
        scroll.scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        body.setPadding(0, 0, a.dp(6), 0)
        PaceUI.deadlines(a, body, listOf(a.planDeadline(), p.reset).filter { it > opened }) {
            val expanded = details.isShown
            val y = scroll.scrollY
            val relative = if (expanded && y >= details.top) y - details.top else null
            body.removeAllViews()
            details.removeAllViews()
            heading.text = populate(true, expanded)
            scroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                                            ol: Int, ot: Int, or: Int, ob: Int) {
                    v.removeOnLayoutChangeListener(this)
                    scroll.scrollTo(0, if (relative != null && details.isShown) details.top + relative else y)
                }
            })
        }
    }

    private fun populate(stale: Boolean, expanded: Boolean = false): String {
        val f = a.forecast.takeUnless { stale }
        val future = Screen.projected(p, f)
        val title = when {
            stale -> "Leitura desatualizada"
            p.left <= 0 -> "Saldo esgotado"
            future.isEmpty() -> "Sem previsão"
            else -> "Saldo previsto"
        }
        if (f != null && future.isNotEmpty()) {
            if (f.centralAt > 0) {
                pair(body, "Fim estimado", Screen.depletionTime(a, f.centralAt))
            }
            if (f.riskAt > 0 && f.riskAt != f.centralAt) {
                pair(body, "Fim com uso alto", Screen.depletionTime(a, f.riskAt))
            }
            // The final available interval need not reach the renewal.
            val end = future.lastKey()
            summary(target(end), Screen.interval(a, future.getValue(end)))
            if (f.provisional) {
                pair(details, "Ritmo recente", f.basis.removePrefix("Provisória · "))
                if (a.engine.contains("indisponível")) details.addView(a.label("Chronos-3 Mini indisponível", 15, a.muted))
            } else {
                if (f.sources.isNotEmpty()) pair(details, "Fonte", a.engine)
                val basis = f.basis.removeSuffix(" · faixa experimental")
                if (basis.isNotBlank() && basis != "Faixa experimental" && basis != a.engine) {
                    details.addView(a.label(basis, 15, a.muted), -1, -2)
                }
            }
            if (f.hourly) pair(details, "Previsões", "Hora a hora")
            if (f.earlyShape) pair(details, "Ritmo inicial", "A cada 15 min")
            val leads = when {
                f.hourly -> Projection.scoredHours()
                f.provisional -> intArrayOf(1, 3, 6)
                else -> a.horizons
            }
            val earlier = Screen.checkpoints(p.t, leads, future).headSet(end)
            if (earlier.isNotEmpty()) {
                heading("Outros horários")
                for (at in earlier) {
                    val hours = (at - p.t) / Pace.HOUR
                    pair(details, "$hours h · ${target(at)}", Screen.interval(a, future.getValue(at)))
                }
            }
        }
        if (f != null && future.isEmpty() && a.engine.contains("indisponível")) {
            body.addView(a.label("Chronos-3 Mini indisponível", 15, a.muted))
        }
        balance()
        if (Screen.hasWeek(p) && p.reset > a.now()) pair(body, "Renovação estimada", dated(p.reset))
        else pair(body, "Renovação", "Não confirmada")
        if (f != null && Screen.hasWeek(p) && !f.usualProvisional) f.usual[p.t]?.let {
            if (details.childCount > 0) gap(details, 12)
            pair(details, "Habitual às ${time(p.t)}", a.percent(it))
        }
        accuracy()
        if (f != null) modelDetails(f)
        if (details.childCount != 0) disclosure(expanded)
        if (stale) {
            gap(body, 12)
            body.addView(a.button("Atualizar", true) {
                a.dialog?.dismiss()
                a.request("sync")
            }, -1, -2)
        }
        return title
    }

    private fun comparisons(count: Int) = if (count == 1) "1 comparação" else "$count comparações"

    private fun modelDetails(f: Projection) {
        // Keep samples separate from the measured errors and the current balance.
        for (adjusted in listOf(true, false)) {
            val rules = f.calibration.filterValues { it.active == adjusted && it.count > 0 }
            if (rules.isEmpty()) continue
            heading(if (adjusted) "Testes na faixa ajustada" else "Faixas sem ajuste")
            for ((h, rule) in rules.toSortedMap()) {
                val result = if (adjusted) "${rule.covered} de ${rule.held}" else comparisons(rule.count)
                pair(details, "$h h", result)
            }
        }
        if (f.initialBlend) {
            gap(details, 12)
            pair(details, "Peso do histórico inicial", "25%")
        }
        if (f.weights.isNotEmpty()) {
            heading("Peso do Chronos-3 Mini")
            for ((h, weight) in f.weights.entries.sortedBy { if (it.key == 0) Int.MAX_VALUE else it.key }) {
                val label = if (h == 0) "Renovação" else "$h h"
                pair(details, label, "${a.percent(100 * weight.mini)} · ${comparisons(weight.count)}")
            }
        }
    }

    private fun summary(whenText: String, range: String) {
        if (body.childCount > 0) gap(body, 10)
        val block = a.box(false)
        block.background = a.shape(a.soft, 24)
        val pad = a.dp(if (a.narrow()) 14 else 20)
        block.setPadding(pad, a.dp(12), pad, a.dp(12))
        val ink = Screen.blend(a.fg, a.accent, .42f)
        block.addView(PaceUI.weight(a.label(whenText, 16, ink), 580), -1, -2)
        val styled = SpannableString(range)
        range.forEachIndexed { i, ch ->
            if (ch == '%' || ch == 'a') styled.setSpan(RelativeSizeSpan(.64f), i, i + 1, 0)
        }
        val amount = PaceUI.weight(a.label("", if (a.narrow()) 40 else 47, ink), 700)
        amount.tag = "forecast-range"
        amount.text = styled
        amount.letterSpacing = -.035f
        amount.setAutoSizeTextTypeUniformWithConfiguration(20, if (a.narrow()) 40 else 47, 1, TypedValue.COMPLEX_UNIT_SP)
        amount.maxLines = 1
        block.addView(amount, -1, -2)
        body.addView(block, -1, -2)
    }

    private fun balance() {
        gap(body, if (body.childCount == 0) 8 else 18)
        val ideal = Screen.ideal(p, p.t)
        val stamp = if (Screen.day(p.t) == Screen.day(a.now())) "Às ${time(p.t)}" else dated(p.t)
        fun reading(label: String, n: Double, color: Int) = a.label("", 16, color).apply {
            val value = SpannableString("$label  ${a.number(n)}%")
            value.setSpan(StyleSpan(android.graphics.Typeface.BOLD), label.length, value.length, 0)
            text = value
        }
        if (ideal.isFinite()) {
            body.addView(SessionViews.pair(a, reading(stamp, p.left, a.fg), reading("Ideal", ideal, a.muted)), -1, -2)
            gap(body, 6)
            body.addView(BalanceMeter(a, p.left, ideal), -1, a.dp(18))
        } else pair(body, stamp, "${a.number(p.left)}%")
        gap(body, 16)
    }

    private class BalanceMeter(a: Main, left: Double, ideal: Double) : View(a) {
        private val fill = left.coerceIn(0.0, 100.0).toFloat() / 100f
        private val mark = ideal.coerceIn(0.0, 100.0).toFloat() / 100f
        private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
        private val track = a.track
        private val accent = a.accent
        private val foreground = a.fg
        private val backgroundInk = a.bg
        init {
            tag = "balance-meter"
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        override fun onDraw(canvas: Canvas) {
            val h = height.toFloat()
            val r = h / 4
            val w = width - 2 * r
            brush.color = track
            canvas.drawRoundRect(r, r, r + w, h - r, r, r, brush)
            brush.color = accent
            if (fill > 0) canvas.drawRoundRect(r, r, r + w * fill, h - r, r, r, brush)
            val x = r + w * mark
            brush.color = backgroundInk
            canvas.drawRoundRect(x - r * .8f, 0f, x + r * .8f, h, r, r, brush)
            brush.color = foreground
            canvas.drawRoundRect(x - r / 3, 0f, x + r / 3, h, r, r, brush)
        }
    }

    private fun disclosure(expanded: Boolean) {
        gap(body, 12)
        body.addView(View(a).apply { setBackgroundColor(a.track) }, -1, a.dp(1))
        val button = a.box(true)
        val fold = SessionViews.Fold(a)
        button.contentDescription = "Detalhes"
        a.flex(button, PaceUI.weight(a.label("Detalhes", 16, a.accent), 600))
        button.addView(fold, a.dp(24), a.dp(24))
        SessionViews.action(button)
        details.visibility = if (expanded) View.VISIBLE else View.GONE
        fold.expanded(button, expanded)
        a.touch(button, Color.TRANSPARENT, 12) {
            val opening = details.visibility != View.VISIBLE
            details.visibility = if (opening) View.VISIBLE else View.GONE
            fold.expanded(button, opening)
            // Wait for the dialog to grow before computing the scroll range.
            if (opening) body.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                override fun onLayoutChange(
                    v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int
                ) {
                    v.removeOnLayoutChangeListener(this)
                    val scroll = v.parent as? ScrollView ?: return
                    if (details.isShown) scroll.smoothScrollTo(0, button.top)
                }
            })
        }
        button.minimumHeight = a.dp(56)
        body.addView(button, -1, -2)
        body.addView(details, -1, -2)
    }

    private class Accuracy {
        var until = 0L
        var count = 0
        var error = 0.0
    }

    private fun accuracy() {
        val stats = TreeMap<Int, Accuracy>()
        var latest = 0L
        var issued = 0L
        var prediction = 0.0
        var measured = 0.0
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
                    issued = c.getLong(0)
                    prediction = predicted
                    measured = seen
                }
                if (start < bucket.until) continue
                bucket.until = read
                bucket.count++
                bucket.error += abs(predicted - seen)
            }
        }
        if (latest == 0L) return
        for (kind in 0..1) {
            val group = stats.entries.filter { it.key % 2 == kind }
            if (group.isEmpty()) continue
            heading(if (kind == 1) "Erro médio inicial" else "Erro médio")
            for ((key, bucket) in group) {
                val hours = key / 2
                val duration = if (hours == 1) "Em 1 hora" else "Em $hours horas"
                val value = "${a.fmt(bucket.error / bucket.count)} p.p."
                val inline = !a.large() && !a.narrow()
                val row = a.box(inline).apply { isScreenReaderFocusable = true }
                val result = SessionViews.pair(a, a.label(duration, 15, a.muted),
                    PaceUI.weight(a.label(value, 17, a.fg), 630))
                result.isScreenReaderFocusable = false
                val cases = a.label(comparisons(bucket.count), 14, a.muted)
                cases.gravity = Gravity.END
                if (inline) {
                    a.flex(row, result)
                    cases.setPadding(a.dp(14), 0, 0, 0)
                    row.addView(cases, -2, -2)
                } else {
                    row.addView(result, -1, -2)
                    row.addView(cases, -1, -2)
                }
                details.addView(row, -1, -2)
            }
        }
        heading(dated(latest))
        val label = if (Screen.day(issued) == Screen.day(latest)) "Previsão das ${a.date(issued, "HH:mm")}" else "Previsão de ${dated(issued)}"
        pair(details, label, "${a.number(prediction)}%")
        pair(details, "Medido", "${a.number(measured)}%")
    }
}
