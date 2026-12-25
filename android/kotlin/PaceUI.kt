package br.com.tchello.pace

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.function.IntConsumer

/** Native surfaces shared by the four destinations. */
object PaceUI {
    @JvmStatic fun hot(a: Main) = a.c(if (a.dark) "#ffb2dd" else "#80416a")

    @JvmStatic fun colors(a: Main) = Palettes.apply(a)

    @JvmStatic fun weight(t: TextView, w: Int): TextView {
        t.typeface = Typeface.create(Typeface.DEFAULT, w, false)
        return t
    }

    @JvmStatic fun gap(a: Main, box: LinearLayout, n: Int) {
        box.addView(View(a), a.dp(n), a.dp(n))
    }

    /** Study 04 artwork on a 24-unit grid; build paths once rather than during draws. */
    @JvmStatic fun symbol(a: Main, kind: String, size: Int): View {
        val path = Path()
        val dots = if (kind == "palette") floatArrayOf(7f, 11f, 10f, 7f, 15f, 7f, 17f, 11f) else null
        with(path) {
            when (kind) {
                "desktop", "terminal", "cli", "pc" -> {
                    addRect(3f, 5f, 21f, 17f, Path.Direction.CW)
                    moveTo(1f, 20f); lineTo(23f, 20f)
                }
                "celular", "mobile" -> {
                    addRoundRect(6f, 2f, 18f, 22f, 2f, 2f, Path.Direction.CW)
                    moveTo(11f, 18f); lineTo(13f, 18f)
                }
                "sync" -> {
                    addArc(4f, 4f, 20f, 20f, 210f, 130f)
                    addArc(4f, 4f, 20f, 20f, 30f, 130f)
                    moveTo(3f, 5f); lineTo(3f, 10f); lineTo(8f, 10f)
                    moveTo(16f, 14f); lineTo(21f, 14f); lineTo(21f, 19f)
                    moveTo(3f, 10f); lineTo(7f, 6f); moveTo(17f, 18f); lineTo(21f, 14f)
                }
                "chart" -> {
                    moveTo(3f, 4f); lineTo(3f, 20f); lineTo(21f, 20f)
                    moveTo(6f, 8f); lineTo(11f, 13f); lineTo(14f, 11f); lineTo(20f, 16f)
                }
                "model" -> {
                    addRoundRect(3f, 7f, 21f, 19f, 2f, 2f, Path.Direction.CW)
                    moveTo(12f, 3f); lineTo(12f, 7f)
                    moveTo(8f, 12f); lineTo(8f, 14f); moveTo(16f, 12f); lineTo(16f, 14f)
                }
                "palette" -> {
                    moveTo(21f, 11f); cubicTo(21f, -1f, 2f, -1f, 2f, 12f)
                    cubicTo(2f, 19f, 11f, 24f, 14f, 21f)
                    cubicTo(16f, 19f, 11f, 16f, 17f, 16f); quadTo(21f, 16f, 21f, 11f)
                }
                else -> {
                    moveTo(3f, 6f); quadTo(3f, 3f, 6f, 3f); lineTo(18f, 3f)
                    quadTo(21f, 3f, 21f, 6f); lineTo(21f, 15f); quadTo(21f, 18f, 18f, 18f)
                    lineTo(9f, 18f); lineTo(3f, 21f); close()
                    moveTo(8f, 9f); lineTo(16f, 9f); moveTo(8f, 13f); lineTo(13f, 13f)
                }
            }
        }
        val view = object : View(a) {
            private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                style = Paint.Style.STROKE
            }
            override fun onDraw(canvas: Canvas) {
                val scale = a.dp(22) / 24f
                canvas.save()
                canvas.translate(width / 2f - 12 * scale, height / 2f - 12 * scale)
                canvas.scale(scale, scale)
                ink.color = a.accent
                ink.strokeWidth = 1.9f
                canvas.drawPath(path, ink)
                if (dots != null) {
                    ink.strokeWidth = 2.8f
                    canvas.drawPoints(dots, ink)
                }
                canvas.restore()
            }
        }
        if (size >= 38) view.background = a.shape(a.panel, size / 2)
        return view
    }

    /** Refresh this sheet only. Coalesce deadlines crossed together; never start a sync. */
    fun deadlines(a: Main, body: View, times: List<Long>, update: () -> Unit): (List<Long>) -> Unit {
        val owner = a.dialog ?: return {}
        val session = a.epoch
        val timer = object : Runnable, View.OnAttachStateChangeListener {
            var due = emptyList<Long>()
            fun replace(times: List<Long>) {
                val next = times.distinct().sorted()
                if (due == next) return
                body.removeCallbacks(this)
                due = next
                if (body.isAttachedToWindow) run()
            }
            override fun run() {
                if (!a.open || a.epoch != session || a.dialog !== owner || !owner.isShowing) return
                val now = a.now()
                val crossed = due.firstOrNull()?.let { it <= now } == true
                due = due.dropWhile { it <= now }
                due.firstOrNull()?.let { body.postDelayed(this, (it - now) * 1000L) }
                // The new image may replace the entire schedule during this callback.
                if (crossed) update()
            }
            override fun onViewAttachedToWindow(v: View) = run()
            override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(this) }
        }
        body.addOnAttachStateChangeListener(timer)
        timer.replace(times)
        return timer::replace
    }

    @JvmStatic fun sheet(a: Main, name: String, content: LinearLayout, subtitle: String? = null): TextView {
        val theme = if (a.dark) android.R.style.Theme_Material_Dialog_NoActionBar else android.R.style.Theme_Material_Light_Dialog_NoActionBar
        val dialog = Dialog(a, theme)
        val panel = a.box(false)
        val r = a.dp(28).toFloat()
        panel.background = a.shape(a.bg, 28).apply { cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f) }
        panel.setPadding(a.dp(18), a.dp(14), a.dp(18), a.dp(18))
        val head = a.box(true)
        val title = a.label(name, 21, a.fg)
        title.isAccessibilityHeading = true
        if (subtitle == null) a.flex(head, title) else {
            val labels = a.box(false)
            labels.addView(weight(title, 650), -1, -2)
            labels.addView(a.label(subtitle, 14, a.muted), -1, -2)
            a.flex(head, labels)
        }
        val close = a.button("×", false, dialog::dismiss)
        close.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 24f)
        close.contentDescription = "Fechar"
        close.setPadding(0, 0, 0, 0)
        head.addView(close, a.dp(48), a.dp(48))
        panel.addView(head, -1, -2)
        val scroll = ScrollView(a)
        scroll.addView(content)
        panel.addView(scroll, -1, -2)
        dialog.setContentView(panel)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setGravity(Gravity.BOTTOM)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(minOf(a.dp(540), a.windowManager.currentWindowMetrics.bounds.width()), -2)
        }
        a.showDialog(dialog)
        return title
    }

    @JvmStatic fun choice(a: Main, name: String, options: Array<String>, selected: Int, fn: IntConsumer) {
        val col = a.box(false)
        options.forEachIndexed { index, label ->
            val chosen = index == selected
            val item = a.label(if (chosen) "✓   $label" else label, 16, if (chosen) a.accent else a.fg)
            item.isSelected = chosen
            item.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6))
            if (chosen) weight(item, 620)
            a.touch(item, if (chosen) a.soft else Color.TRANSPARENT, 16) {
                a.dialog?.dismiss()
                fn.accept(index)
            }
            col.addView(item, -1, -2)
        }
        sheet(a, name, col)
    }

    const val INVITE_REQUEST = "Configure a ponte do Hermes Manager neste computador. " +
        "Em https://github.com/TchelloSimis/HermesManager/releases/latest baixe o ZIP de fontes HermesManager-X.Y.Z-sources.zip e SHA256SUMS da mesma release estável (substitua X.Y.Z pela versão, sem o v). " +
        "Confira o SHA-256 do ZIP antes de extraí-lo com segurança em uma pasta privada nova. Se algo não conferir, pare. " +
        "Verifique o manifesto interno e siga AGENTS.md. Pergunte qual plano uso e espere minha aprovação antes de instalar ou iniciar serviços. " +
        "Se já houver uma ponte, preserve os dados e o vínculo. Não envie pair.json nem segredos pelo chat. Oriente o vínculo e confira a primeira sincronização."

    @JvmStatic fun copyRequest(a: Main) {
        val clipboard = a.getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            a.explain("Pedido para o Hermes", INVITE_REQUEST)
            return
        }
        clipboard.setPrimaryClip(ClipData.newPlainText("Hermes Manager", INVITE_REQUEST))
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(a, "Pedido copiado", Toast.LENGTH_SHORT).show()
    }

    @JvmStatic fun start(a: Main, linked: Boolean) {
        a.space(36)
        val logo = ImageView(a)
        logo.setImageResource(if (linked) R.drawable.ic_bar_chart else R.mipmap.pace)
        if (linked) {
            logo.setColorFilter(a.accent)
            logo.setPadding(a.dp(16), a.dp(16), a.dp(16), a.dp(16))
            logo.background = a.shape(a.soft, 28)
        }
        a.body.addView(logo, a.dp(76), a.dp(76))
        a.space(18)
        val title = when {
            !linked -> "Conectar ao computador"
            a.s.planProvider == "none" -> "Só atividade"
            a.message.isNotEmpty() -> "Saldo indisponível"
            a.s.epoch > 0 -> "Aguardando a primeira leitura"
            else -> "Sem leitura do plano"
        }
        Screen.center(a, a.body, title, 24, a.fg).isAccessibilityHeading = true
        if (!linked) {
            Controls.command(a, "Copiar pedido para o Hermes", true) { copyRequest(a) }
            a.space(18)
            val divider = View(a)
            divider.setBackgroundColor(a.tint)
            a.body.addView(divider, -1, a.dp(1))
            a.space(12)
            Controls.command(a, "Escolher arquivo de vínculo", false, a::pair)
            Controls.command(a, "Como vincular", false) {
                a.explain("Vínculo com o computador",
                    "1. Conecte o celular e o computador ao Tailscale.\n\n" +
                        "2. Envie o pedido ao Hermes do computador e aprove a instalação.\n\n" +
                        "3. Transfira o pair.json em privado. Toque em Escolher arquivo de vínculo e abra o arquivo. " +
                        "Apague a cópia após a sincronização. Nunca envie o convite pelo chat.")
            }
        } else {
            if (a.s.planProvider == "anthropic") Screen.center(a, a.body, "Use o Claude Code ou informe o saldo no computador.", 15, a.muted)
            if (!a.busy) Controls.command(a, "Sincronizar agora", true) { a.request("sync") }
            if (a.s.epoch > 0) Controls.command(a, "Ver atividade", false) { a.go(1) }
        }
    }

    @JvmStatic fun signals(a: Main): String {
        val attempts = a.s.attempts
        if (attempts == 0L) return "Sem atividade"
        val text = if (attempts == 1L) "1 tentativa registrada" else "${ActivityRows.count(attempts)} tentativas registradas"
        return if (a.s.observed > 0) "$text · ${a.date(a.s.observed, "dd/MM HH:mm")}" else text
    }
}
