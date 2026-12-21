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
        val left = label(title, 16, 580)
        val right = label(at?.let { duration(it - now) } ?: "Sem prazo", 16, 600, if (at == null) a.muted else a.accent)
        val date = at?.let { a.date(it, "d MMM, HH:mm") } ?: ""
        val text = a.label(method, 14, a.muted)
        val stamp = a.label(date, 14, a.muted)
        val pair = SessionViews.pair(a, left, right)
        val footer = SessionViews.pair(a, text, stamp)
        gap(8)
        body.addView(pair, -1, -2)
        body.addView(footer, -1, -2)
        gap(8)
        rule()
    }

    private fun render(window: ForecastReadiness.Window, now: Long) {
        gap(12)
        val card = a.box(false)
        card.background = a.shape(a.soft, 23)
        card.setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(12))
        val active = window.active.isNotEmpty()
        card.addView(SessionViews.pair(a, label(window.title, 16, 600),
            label(if (active) "Ativas" else "", 15, 550)), -1, -2)
        if (active) {
            val value = window.active.joinToString(" · ")
            card.addView(label(value, if (value.length > 18 || a.large()) 21 else 27, 650), -1, -2)
        }
        card.addView(label(window.origin, if (active) 14 else 17, 500), -1, -2)
        body.addView(card, -1, -2)
        if (window.pending.isNotEmpty()) {
            gap(15)
            body.addView(label("Início mais cedo", 17, 640).apply { isAccessibilityHeading = true }, -1, -2)
            val groups = window.pending.groupBy { it.time to it.reason }
            for ((key, slots) in groups.entries.sortedBy { it.key.first ?: Long.MAX_VALUE }) {
                row(slots.joinToString(" · ") { it.label }, key.second, key.first, now)
            }
        }
        if (window.history.isEmpty()) return
        if (window.pending.isEmpty()) { gap(14); rule() }
        val toggle = a.box(true)
        val title = if (window.title == "Semana") "Histórico semanal" else "Histórico de 5 h"
        a.flex(toggle, label(title, 16, 590, a.accent))
        val fold = SessionViews.Fold(a)
        toggle.addView(fold, a.dp(24), a.dp(24))
        val details = a.box(false)
        for ((key, value) in window.history) {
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
            it.setPadding(0, 0, it.verticalScrollbarWidth + a.dp(2), 0)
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
