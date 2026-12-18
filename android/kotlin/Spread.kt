package br.com.tchello.pace

import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView

/** Ajusta o gráfico acima do dock. O conteúdo rolável já reserva a folga no fim. */
class Spread(
    @JvmField val a: Main,
    @JvmField val page: Int,
    @JvmField val outer: LinearLayout
) : LinearLayout(a) {
    @JvmField var viewport = 0

    init {
        orientation = VERTICAL
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        (outer.parent as? ScrollView)?.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
            if (viewport != view.height) {
                viewport = view.height
                post { requestLayout() }
            }
        }
    }

    fun height(i: Int): Int {
        val child = getChildAt(i)
        // A seleção pode ocupar várias linhas. Não mude a escala sob o dedo.
        return if (child.visibility == GONE || child.tag == "plot-selection") 0 else child.measuredHeight
    }

    override fun onMeasure(w: Int, h: Int) {
        val safe = if (viewport > 0) viewport else a.dp(resources.configuration.screenHeightDp)
        val limit = safe - a.dp(98) - outer.paddingTop
        var top = minOf(a.dp(24), Math.round(safe * 0.032f))
        if (safe < a.dp(750) && page == 0) top = minOf(top, a.dp(14))
        top = maxOf(0, top - outer.paddingTop)
        if (paddingTop != top) setPadding(0, top, 0, 0)

        var plot = -1
        var summary = -1
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val lp = child.layoutParams as LayoutParams
            lp.topMargin = 0
            if (page == 0 && child is Explore) {
                plot = i
                val large = a.large()
                lp.height = minOf(
                    a.dp(if (large) 240 else 216),
                    maxOf(a.dp(if (large) 210 else 155), Math.round(MeasureSpec.getSize(w) * 0.54f))
                )
            }
            if (child.tag == "cycle-card") summary = i
        }
        super.onMeasure(w, h)
        if (limit < a.dp(280) || plot < 0 || summary <= plot) return

        // Nomes, escala da fonte e progresso podem mudar com a rolagem.
        // Encolha só o gráfico se necessário, sem empurrar o restante da página.
        var end = top
        for (i in 0 until childCount) {
            end += height(i) + (getChildAt(i).layoutParams as LayoutParams).topMargin
        }
        val lp = getChildAt(plot).layoutParams as LayoutParams
        val fit = maxOf(a.dp(if (a.large()) 205 else 155), lp.height - maxOf(0, end - limit))
        if (fit < lp.height) {
            lp.height = fit
            super.onMeasure(w, h)
        }
    }
}
