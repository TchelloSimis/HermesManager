package br.com.tchello.pace

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.RippleDrawable
import android.widget.LinearLayout
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.button.MaterialButton

object Controls {
    @JvmStatic fun section(a: Main, title: String) {
        a.space(18)
        PaceUI.weight(a.line(title, 18), 640).isAccessibilityHeading = true
        a.space(6)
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

    private fun entry(a: Main, title: String, note: String = "", first: Boolean = true,
                      last: Boolean = true, sample: View? = null, test: Boolean = false,
                      onClick: () -> Unit): View {
        val row = a.box(true)
        val key = PaceUI.weight(a.label(title, 16, a.fg), 550)
        val action = when {
            !test -> note
            a.testing -> "Testando…"
            note.isEmpty() -> "Testar"
            else -> "Testar novamente"
        }
        val end = a.label(action, 15, if (test) a.accent else a.muted)
        if (sample != null) {
            val dot = a.dp(17)
            sample.layoutParams = LinearLayout.LayoutParams(dot, dot)
            row.addView(sample)
            PaceUI.gap(a, row, 9)
        }
        val line = if (action.isEmpty()) key else SessionViews.pair(a, key, end)
        if (test && note.isNotEmpty() && !a.testing) {
            a.flex(row, a.box(false).apply {
                addView(line, -1, -2)
                addView(a.label(note, 14, a.muted), -1, -2)
            })
        } else a.flex(row, line)
        if (!test) {
            PaceUI.gap(a, row, 6)
            row.addView(a.label("›", 21, a.accent))
        }
        row.setPadding(a.dp(14), a.dp(7), a.dp(14), a.dp(7))
        row.contentDescription = if (test) "Testar Chronos-3 Mini" else title
        if (note.isNotEmpty()) row.stateDescription = note
        ReadingState.setting(row, title)
        for (i in 0 until row.childCount) {
            row.getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        SessionViews.action(row)
        a.touch(row, a.panel, 20) { onClick() }
        row.minimumHeight = a.dp(52)
        row.background = RippleDrawable(ripple(a), SessionViews.surface(a, a.panel, first, last), null)
        a.body.addView(row, -1, -2)
        if (!last) a.space(3)
        return row
    }

    private fun syncRow(a: Main) {
        val last = a.s.pref.getLong("last_sync", 0)
        val partial = a.s.pref.getBoolean("partial", false)
        val time = when {
            partial -> "Sincronização parcial"
            last <= 0 -> "Sem sincronização"
            a.message.isNotEmpty() -> "Última sincronização completa · ${a.date(last, "dd/MM HH:mm")}"
            Screen.day(last) == Screen.day(a.now()) -> "Sincronizado às ${a.date(last, "HH:mm")}"
            else -> "Sincronizado em ${a.date(last, "dd/MM HH:mm")}"
        }
        val row = a.box(true)
        val computer = a.box(true)
        val labels = a.box(false)
        labels.addView(PaceUI.weight(a.label("Computador", 16, a.fg), 570), -1, -2)
        labels.addView(a.label(time, 14, if (partial) a.error else a.muted), -1, -2)
        if (a.message.isNotEmpty()) labels.addView(a.label(a.message, 14, a.error), -1, -2)
        labels.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        a.flex(computer, labels)
        computer.addView(a.label("›", 21, a.accent).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO })
        computer.setPadding(a.dp(14), a.dp(8), a.dp(12), a.dp(8))
        computer.contentDescription = "Computador"
        computer.stateDescription = listOf(time, a.message).filter { it.isNotEmpty() }.joinToString(". ")
        ReadingState.setting(computer, "Computador")
        SessionViews.action(computer)
        a.touch(computer, a.panel, 20) { computerSheet(a) }
        a.flex(row, computer)
        PaceUI.gap(a, row, 7)
        val sync = PaceUI.symbol(a, "sync", 48)
        sync.contentDescription = "Sincronizar agora"
        ReadingState.setting(sync, "sync")
        SessionViews.action(sync)
        a.touch(sync, a.soft, 22) { a.request("sync") }
        sync.isEnabled = !a.busy && !a.testing
        if (!sync.isEnabled) sync.alpha = .55f
        row.addView(sync, a.dp(58), -1)
        a.body.addView(row, -1, -2)
    }

    private fun fact(a: Main, box: LinearLayout, label: String, value: String) {
        val line = SessionViews.pair(a, a.label(label, 15, a.muted), PaceUI.weight(a.label(value, 15, a.fg), 570))
        line.minimumHeight = a.dp(42)
        box.addView(line, -1, -2)
    }

    private fun computerSheet(a: Main) {
        val box = a.box(false)
        PaceUI.gap(a, box, 10)
        val zone = Pace.REPORT_OFFSET
        if (a.s.epoch > 0) fact(a, box, "Início da coleta", Screen.instant(a, a.s.epoch))
        fact(a, box, "Fuso horário", if (zone.totalSeconds == 0) "UTC" else "UTC${zone.id}")
        val coverage = a.s.pref.getString("coverage_summary", "").orEmpty()
        if (coverage.isNotBlank()) box.addView(a.label(coverage, 15, a.fg), -1, -2)
        if (a.s.pref.getBoolean("partial", false)) box.addView(a.label("Perfis incompletos", 15, a.error), -1, -2)
        PaceUI.sheet(a, "Computador", box)
    }

    private fun privacy(a: Main) {
        val box = a.box(false)
        PaceUI.gap(a, box, 12)
        box.addView(PaceUI.weight(a.label("Histórico no celular", 17, a.fg), 620), -1, -2)
        val short = FivePanel.present(a) || a.s.db.rawQuery("SELECT 1 FROM five_hour LIMIT 1", null).use { it.moveToFirst() }
        if (short) fact(a, box, "Janela de 5 h", "Até 70 dias")
        fact(a, box, if (short) "Demais leituras" else "Leituras do plano", "Até 90 dias")
        fun group(name: String, content: LinearLayout.() -> Unit) {
            PaceUI.gap(a, box, 7)
            box.addView(View(a).also { it.setBackgroundColor(a.track) }, -1, a.dp(1))
            val head = a.box(true)
            a.flex(head, PaceUI.weight(a.label(name, 16, a.accent), 570))
            val fold = SessionViews.Fold(a)
            head.addView(fold, a.dp(24), a.dp(24))
            val details = a.box(false).apply(content)
            details.visibility = View.GONE
            head.contentDescription = name
            SessionViews.action(head)
            fold.expanded(head, false)
            a.touch(head, Color.TRANSPARENT, 10) {
                val open = details.visibility == View.GONE
                details.visibility = if (open) View.VISIBLE else View.GONE
                fold.expanded(head, open)
            }
            box.addView(head, -1, -2)
            box.addView(details, -1, -2)
        }
        group("Conversas") {
            fact(a, this, "Mensagens", "Só no computador")
            fact(a, this, "Apelidos", "Só no celular")
            fact(a, this, "Títulos", "Com permissão")
            addView(a.label("Títulos podem aparecer nas capturas de tela e nos Recentes.", 15, a.muted), -1, -2)
        }
        if (Releases.repo(Releases.slug(a))) group("GitHub") {
            addView(a.label("Ao buscar atualizações, o GitHub recebe seu endereço IP.", 15, a.muted), -1, -2)
        }
        PaceUI.sheet(a, "Privacidade", box)
    }

    @JvmStatic fun settings(a: Main) {
        val pref = a.s.pref
        a.space(9)
        PaceUI.weight(a.line("Aparência", 18), 640).isAccessibilityHeading = true
        a.space(6)
        Screen.tabs(a, arrayOf("Sistema", "Claro", "Escuro"), pref.getInt("appearance", 0)) { i ->
            pref.edit().putInt("appearance", i).apply()
            a.palette()
            a.show()
        }
        a.space(8)
        val tone = Palettes.index(a)
        entry(a, "Paleta", Palettes.name(tone), sample = Palettes.sample(a, tone, true)) { Palettes.choose(a) }
        a.space(16)
        if (a.linked()) syncRow(a) else command(a, "Escolher arquivo de vínculo", true, a::pair)
        if (a.linked() && a.s.epoch > 0 && a.s.planProvider != "none") {
            section(a, a.s.planName())
            val mini = a.s.hasMini()
            entry(a, "Previsões", last = false) { PredictionStatus.show(a) }
            val status = if (a.s.claudeCosts()) a.s.estimateStatus else ""
            entry(a, "Uso do plano", status, first = false, last = !mini) { PlanUse.show(a) }
            if (mini) {
                val result = if (a.testing) "Testando neste aparelho…" else a.miniResult.removePrefix("Mini verificado · ")
                val test = entry(a, "Chronos-3 Mini", result,
                    first = false, test = true) { a.testMini() }
                test.isEnabled = !a.busy && !a.testing
                test.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
        }
        section(a, "Aplicativo")
        entry(a, "Privacidade", last = !Releases.repo(Releases.slug(a))) { privacy(a) }
        Releases.section(a)
    }
}
