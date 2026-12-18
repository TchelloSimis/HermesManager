package br.com.tchello.pace

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton

object Controls {
    @JvmStatic fun section(a: Main, title: String) {
        a.space(18)
        a.line(title, 20).isAccessibilityHeading = true
        a.space(6)
    }

    @JvmStatic fun tile(a: Main, title: String, note: String, first: Boolean, last: Boolean, fn: Runnable?) {
        val row = a.box(true)
        val text = a.box(false)
        if (!a.large()) {
            val art = when {
                title.startsWith("Sincronizar") -> "sync"
                title.startsWith("Paleta") -> "palette"
                title.startsWith("Computador") -> "pc"
                title.startsWith("Testar") -> "model"
                title.startsWith("Dados") -> "mobile"
                else -> "chart"
            }
            row.addView(PaceUI.symbol(a, art, 32), a.dp(32), a.dp(32))
            PaceUI.gap(a, row, 10)
        }
        a.flex(row, text)
        val top = a.dp(if (first) 20 else 4).toFloat()
        val bottom = a.dp(if (last) 20 else 4).toFloat()
        val shape = a.shape(a.panel, 20)
        shape.cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
        if (fn == null) {
            row.background = shape
        } else {
            val arrow = a.label("  ›", 22, a.accent)
            arrow.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            row.addView(arrow)
            row.contentDescription = title
            if (note.isNotEmpty()) row.stateDescription = note
            a.touch(row, a.panel, 20, fn)
            row.background = RippleDrawable(ripple(a), shape, null)
        }
        row.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
        text.addView(PaceUI.weight(a.label(title, 16, a.fg), 550), -1, -2)
        if (note.isNotEmpty()) text.addView(a.label(note, 14, a.muted), -1, -2)
        a.body.addView(row, -1, -2)
        if (!last) a.space(3)
    }

    private fun ripple(a: Main) = ColorStateList.valueOf((a.fg and 0xffffff) or 0x20000000)

    // Use the active Pace palette, including when it differs from Android's theme.
    @JvmStatic fun action(a: Main, name: String, primary: Boolean, fn: Runnable): TextView {
        val button = try {
            MaterialButton(a)
        } catch (_: IllegalArgumentException) {
            // Platform-only dialog/fixture themes cannot inflate AppCompat widgets.
            return a.button(name, primary, fn).also { if (!primary) a.touch(it, Color.TRANSPARENT, 24, fn) }
        }
        button.text = name
        button.isAllCaps = false
        button.setSingleLine(false)
        button.maxLines = Int.MAX_VALUE
        button.ellipsize = null
        button.textSize = 16f
        button.letterSpacing = 0f
        button.insetTop = 0
        button.insetBottom = 0
        button.minHeight = a.dp(if (primary) 56 else 48)
        button.cornerRadius = a.dp(if (primary) 28 else 24)
        button.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
        button.backgroundTintList = ColorStateList.valueOf(if (primary) a.accent else Color.TRANSPARENT)
        button.setTextColor(if (primary) a.bg else a.accent)
        button.rippleColor = if (primary) ColorStateList.valueOf((a.bg and 0xffffff) or 0x33000000) else ripple(a)
        button.stateListAnimator = null
        button.elevation = 0f
        button.setOnClickListener { fn.run() }
        return PaceUI.weight(button, 550)
    }

    @JvmStatic fun command(a: Main, name: String, primary: Boolean, fn: Runnable) {
        a.space(if (primary) 10 else 4)
        val button = action(a, name, primary, fn)
        button.isEnabled = !a.busy && !a.testing
        if (!button.isEnabled) button.alpha = .6f
        a.body.addView(button, -1, -2)
    }

    @JvmStatic fun duration(s: Long): String {
        val days = s / 86400
        val h = s / 3600 % 24
        val m = s / 60 % 60
        return when {
            days > 0 -> (if (days == 1L) "1 dia" else "$days dias") + if (h == 0L) "" else " e $h h"
            h > 0 -> "$h h" + if (m == 0L) "" else " e $m min"
            m > 0 -> "$m min"
            else -> "menos de um minuto"
        }
    }

    @JvmStatic fun gateway(a: Main) {
        val pending = a.job().isNotEmpty()
        a.space(20)
        val note = a.box(false)
        a.body.addView(note, -1, -2)
        val server = ImageView(a)
        server.setImageResource(R.drawable.ic_dns)
        server.setColorFilter(if (a.online || a.busy) a.accent else a.error)
        note.addView(server, a.dp(64), a.dp(64))
        PaceUI.gap(a, note, 12)
        val state = when {
            a.online -> a.state
            a.busy -> "Aguardando resposta"
            pending -> "Reinício não confirmado"
            else -> "Sem confirmação"
        }
        val title = Screen.center(a, note, state, 24, if (a.online || a.busy) a.fg else a.error)
        if (!a.online && a.busy && a.progress.isNotEmpty()) title.visibility = View.GONE
        title.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        if (a.online && a.active && a.uptime >= 0) Screen.center(a, note, "Há ${duration(a.uptime)}", 16, a.muted)
        if (!a.online && a.checked > 0) Screen.center(a, note, "Última consulta · ${a.date(a.checked, "dd/MM HH:mm")}", 14, a.muted)
        if (pending && !a.busy && (!a.online || a.state == "Reinício não confirmado")) {
            Screen.center(a, note, "O pedido não será reenviado.", 15, a.fg)
        }
        val agents = when {
            a.workCount < 0 -> ""
            a.workCount == 0 -> "Nenhum agente ativo"
            a.workCount == 1 -> "1 agente ativo"
            else -> "${a.workCount} agentes ativos"
        }
        if (a.online) {
            if (agents.isNotEmpty()) Screen.center(a, note, agents, 16, a.fg)
            if (a.checked > 0) Screen.center(a, note, "Consulta · ${a.date(a.checked, "dd/MM HH:mm")}", 14, a.muted)
        }
        a.space(12)
        if (a.canRestart()) {
            command(a, "Reiniciar Gateway", true) {
                if (!a.canRestart()) return@command
                val tasks = if (agents.isEmpty()) "" else "$agents.\n\n"
                a.showDialog(a.alert().setTitle("Reiniciar o Gateway?")
                    .setMessage(tasks + "O reinício pode interromper a conexão e as tarefas em curso.")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Autenticar") { _, _ -> if (a.canRestart()) a.auth(true) }.create())
            }
        } else {
            if (a.online && !pending && !a.enabled) a.line("Reinício desativado no computador.", 15)
            else if (a.online && !pending && a.waiting) a.line("Reinício temporariamente indisponível.", 15)
            if (!a.busy) {
                val retry = if (pending) "Verificar reinício" else if (a.online) "Atualizar" else "Tentar novamente"
                command(a, retry, true) { a.request("status") }
            }
        }
        Releases.bridgeNotice(a)?.let { notice ->
            a.space(10)
            Screen.center(a, a.body, notice, 15, a.fg).tag = "bridge-update"
        }
    }

    @JvmStatic fun settings(a: Main) {
        val notice = a.button("", false) {}
        notice.tag = "release-notice"
        notice.visibility = View.GONE
        notice.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        notice.setTextColor(a.accent)
        notice.background = RippleDrawable(ripple(a), a.shape(a.tint, 20), null)
        a.body.addView(notice, -1, -2)
        section(a, "Aparência")
        val pref = a.s.pref
        Screen.tabs(a, arrayOf("Sistema", "Claro", "Escuro"), pref.getInt("appearance", 0)) { i ->
            pref.edit().putInt("appearance", i).apply()
            a.palette()
            a.show()
        }
        a.space(10)
        val palettes = arrayOf(if (Build.VERSION.SDK_INT >= 31) "Cores do Android" else "Padrão", "Íris", "Eucalipto")
        val selected = pref.getInt("pace_palette", 0).takeIf { it in palettes.indices } ?: 0
        tile(a, "Paleta", palettes[selected], true, true) {
            PaceUI.choice(a, "Paleta", palettes, selected) { i ->
                pref.edit().putInt("pace_palette", i).apply()
                a.palette()
                a.show()
            }
        }
        section(a, "Sincronização")
        val last = pref.getLong("last_sync", 0)
        if (a.linked()) {
            val note = if (last > 0) "Última: ${a.date(last, "dd/MM HH:mm")}" else "Sem sincronização"
            tile(a, "Sincronizar agora", note, true, false) { a.request("sync") }
            tile(a, "Computador", if (a.s.epoch == 0L) "Aguardando sincronização" else a.s.planName(), false, true) {
                val offset = if (Pace.REPORT_OFFSET.totalSeconds == 0) "UTC" else "UTC${Pace.REPORT_OFFSET.id}"
                val details = buildString {
                    if (a.s.epoch > 0) append("Coleta desde ${Screen.instant(a, a.s.epoch)}. ")
                    append("Horários em $offset.\n\n")
                    append(pref.getString("coverage_summary", "").orEmpty())
                    if (pref.getBoolean("partial", false)) append(" · perfis incompletos")
                }
                a.explain("Computador", details)
            }
        } else command(a, "Escolher arquivo de vínculo", true, a::pair)
        if (a.linked() && a.s.epoch > 0 && a.s.planProvider != "none") {
            section(a, a.s.planName())
            val forecast = a.forecast
            val status = when {
                forecast == null || forecast.future.isEmpty() -> "Indisponível"
                a.stale() -> "Leitura desatualizada"
                forecast.provisional -> "Provisória"
                else -> a.engine
            }
            val claude = a.s.claudeCosts()
            val codex = a.s.planProvider == "codex" && a.s.attempts > 0
            val mini = a.s.hasMini()
            tile(a, "Previsão semanal", status, true, !claude && !codex && !mini) { Screen.forecast(a) }
            if (claude) {
                tile(a, "Consumo por sessão", a.s.estimateStatus.ifEmpty { "Aguardando leituras" }, false, !mini) { Screen.calibration(a) }
            } else if (codex) {
                val estimate = if (Screen.estimated(a)) "${a.percent(a.s.estimatedLeft)} · ${a.date(a.s.estimatedAt, "HH:mm")}" else
                    a.s.estimateStatus.ifEmpty { "Indisponível" }
                tile(a, "Saldo estimado", estimate, false, !mini) { Screen.calibration(a) }
            }
            if (mini) tile(a, "Testar Chronos-3 Mini", a.miniResult, false, true, a::testMini)
        }
        a.space(18)
        tile(a, "Dados no aparelho", "Até 90 dias", true, true) {
            a.explain("Privacidade", "O texto das mensagens fica no computador. O app recebe contagens e, se você permitir, " +
                "títulos de conversas e rotinas. Os apelidos ficam no celular. Títulos podem aparecer em capturas e nos Recentes.\n\n" +
                "Leituras e previsões de 5 horas ficam por até 70 dias. O limite para as demais séries é de 90 dias.")
        }
        Releases.section(a)
    }
}
