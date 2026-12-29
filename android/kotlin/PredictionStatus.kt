package br.com.tchello.pace

import android.graphics.Color
import android.view.View
import android.widget.ScrollView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings shows what can be issued. The plan itself continues to open ForecastSheet. */
internal class PredictionStatus private constructor(private val a: Main) {
    private val body = a.box(false)
    private fun label(value: String, size: Int, weight: Int, color: Int = a.fg) =
        PaceUI.weight(a.label(value, size, color), weight)
    private fun rule() = body.addView(View(a).apply { setBackgroundColor(a.track) }, -1, a.dp(1))
    private fun gap(dp: Int) = PaceUI.gap(a, body, dp)
    private fun duration(seconds: Long): String {
        if (seconds <= 0) return "Próxima leitura"
        val minutes = (seconds + 59) / 60
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours >= 24 -> "≈ ${hours / 24} d" + if (hours % 24 == 0L) "" else " ${hours % 24} h"
            hours > 0 -> "$hours h" + if (rest == 0L) "" else " $rest min"
            else -> "$rest min"
        }
    }

    private fun row(title: String, method: String, at: Long?, now: Long) {
        val time = at?.let { duration(it - now) }
        val sourceOnly = method == "Histórico pessoal" || method == "Dias semelhantes"
        val value = time ?: if (sourceOnly) "Sem prazo" else method
        gap(6)
        body.addView(SessionViews.pair(a, label(title, 16, 570),
            label(value, 15, 550, if (time == null) a.muted else a.accent)), -1, -2)
        if (at != null) {
            body.addView(SessionViews.pair(a, a.label(method, 14, a.muted),
                a.label(a.date(at, "d MMM, HH:mm"), 14, a.muted)), -1, -2)
        } else if (sourceOnly) body.addView(a.label(method, 14, a.muted), -1, -2)
    }

    private fun render(window: ForecastReadiness.Window, now: Long) {
        if (body.childCount > 0) { gap(8); rule() }
        gap(12)
        body.addView(label(window.title, 19, 650).apply { isAccessibilityHeading = true }, -1, -2)
        val active = window.active.isNotEmpty()
        val issue = window.origin.contains("indisponível")
        if (active) {
            body.addView(SessionViews.pair(a, label("Ativas", 15, 500, a.muted),
                label(window.active.joinToString(" · "), 17, 600).apply {
                    breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
                }), -1, -2)
        }
        if (issue || !active && window.pending.isEmpty()) {
            body.addView(a.label(window.origin, 15, a.muted), -1, -2)
        }
        if (window.pending.isNotEmpty()) {
            gap(10)
            body.addView(label("Espera mínima", 15, 550, a.muted).apply { isAccessibilityHeading = true }, -1, -2)
            // Equal availability does not change horizon order. Only merge neighbours.
            var i = 0
            while (i < window.pending.size) {
                val slot = window.pending[i]
                var end = i + 1
                while (end < window.pending.size && window.pending[end].time == slot.time &&
                    window.pending[end].reason == slot.reason) end++
                val title = window.pending.subList(i, end).joinToString(" · ") { it.label }
                row(title, slot.reason, slot.time, now)
                i = end
            }
        }
        if (window.history.isEmpty()) return
        gap(6)
        val toggle = a.box(true)
        val title = if (window.title == "Semana") "Histórico semanal" else "Histórico de 5 h"
        a.flex(toggle, label(title, 16, 590, a.accent))
        val fold = SessionViews.Fold(a)
        toggle.addView(fold, a.dp(24), a.dp(24))
        val details = a.box(false)
        val history = buildList {
            if (active && !issue && window.origin.isNotBlank()) add("Fonte" to window.origin)
            addAll(window.history)
        }
        for ((key, value) in history) {
            val pair = SessionViews.pair(a, a.label(key, 15, a.muted), label(value, 15, 570))
            pair.minimumHeight = a.dp(38)
            details.addView(pair, -1, -2)
        }
        details.visibility = View.GONE
        toggle.contentDescription = title
        SessionViews.action(toggle)
        fold.expanded(toggle, false)
        a.touch(toggle, Color.TRANSPARENT, 12) {
            val open = details.visibility != View.VISIBLE
            fold.expanded(toggle, open)
            details.visibility = if (open) View.VISIBLE else View.GONE
            if (open) details.post { if (details.isShown) details.requestRectangleOnScreen(
                android.graphics.Rect(0, 0, details.width, details.height), true) }
        }
        body.addView(toggle, -1, -2)
        body.addView(details, -1, -2)
    }

    private fun open() {
        val week = a.p
        val short = a.five?.takeIf { FivePanel.present(a) }
        val projection = a.forecast
        val engine = a.engine
        val mini = a.s.hasMini()
        val session = a.epoch
        body.tag = "prediction-status"
        body.addView(a.label("Calculando…", 15, a.muted), -1, -2)
        PaceUI.sheet(a, "Previsões", body)
        val dialog = a.dialog ?: return
        (body.parent as? ScrollView)?.let {
            it.setPadding(0, 0, it.verticalScrollbarWidth + a.dp(6), 0)
        }
        fun refresh() {
            if (session != a.epoch || !a.open || dialog !== a.dialog || !dialog.isShowing) return
            val now = a.now()
            val window = short?.takeIf { FivePanel.present(a) }
            val next = listOfNotNull(week.t + 901, week.reset, window?.at?.plus(901L), window?.reset)
                .filter { it > now }.minOrNull()
            a.lifecycleScope.launch {
                val windows = withContext(Dispatchers.Default) {
                    buildList {
                        if (week.t > 0 || window == null) add(ForecastReadiness.weekly(week, projection, now, mini && !engine.contains("indisponível"), engine))
                        if (window != null) add(ForecastReadiness.short(window, now, mini))
                    }
                }
                if (session != a.epoch || !a.open || dialog !== a.dialog || !dialog.isShowing) return@launch
                body.removeAllViews()
                if (week !== a.p || short != null && short !== a.five) {
                    body.addView(a.label("Leituras atualizadas", 16, a.fg), -1, -2)
                    body.addView(a.button("Recalcular", false) { show(a) }, -1, -2)
                    return@launch
                }
                if (next != null) {
                    val delay = next - a.now()
                    body.postDelayed({ refresh() }, maxOf(0L, delay) * 1000L)
                    if (delay <= 0) return@launch
                }
                for (value in windows) render(value, now)
                body.tag = "prediction-ready"
            }
        }
        refresh()
    }
    companion object { fun show(a: Main) = PredictionStatus(a).open() }
}
