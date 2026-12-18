package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable

/** O vetor original desenha os dois extremos. Durante a chegada, os recortes
 * continuam transparentes mesmo quando o disco ainda está se deslocando. */
class DockGlyph(index: Int) {
    companion object {
        @JvmField val DURATION = intArrayOf(620, 570, 510, 390)
    }

    private val frame = Path()
    private val dial = Path()
    private val hand = Path()
    private val pivot = Matrix()

    init {
        if (index == 0) {
            // ic_speed.xml, Material Symbols Rounded (Apache 2.0). Curvas q/t
            // expandidas com o translateY=960 do grupo aplicado uma única vez.
            hand.apply {
                moveTo(418f, 620f)
                quadTo(443f, 645f, 481f, 643.5f)
                quadTo(519f, 642f, 536f, 616f)
                lineTo(705f, 363f)
                quadTo(714f, 349f, 702.5f, 337.5f)
                quadTo(691f, 326f, 677f, 335f)
                lineTo(424f, 504f)
                quadTo(398f, 522f, 395.5f, 558.5f)
                quadTo(393f, 595f, 418f, 620f)
                close()
            }
            dial.apply {
                moveTo(204f, 800f)
                quadTo(182f, 800f, 163.5f, 790.5f)
                quadTo(145f, 781f, 134f, 762f)
                quadTo(108f, 715f, 94f, 664.5f)
                quadTo(80f, 614f, 80f, 560f)
                quadTo(80f, 477f, 111.5f, 404f)
                quadTo(143f, 331f, 197f, 277f)
                quadTo(251f, 223f, 324f, 191.5f)
                quadTo(397f, 160f, 480f, 160f)
                quadTo(562f, 160f, 634f, 191f)
                quadTo(706f, 222f, 760f, 275.5f)
                quadTo(814f, 329f, 846f, 400.5f)
                quadTo(878f, 472f, 879f, 554f)
                quadTo(880f, 609f, 866.5f, 661.5f)
                quadTo(853f, 714f, 825f, 762f)
                quadTo(814f, 781f, 795.5f, 790.5f)
                quadTo(777f, 800f, 755f, 800f)
                close()
            }
        }
    }

    fun draw(c: Canvas, index: Int, original: Drawable, ink: Paint, side: Float, t: Float) {
        val px = Math.round(side)
        original.setBounds(0, 0, px, px)
        c.translate(-side / 2, -side / 2)
        if (t <= 0 || t >= 1 || index == 3) {
            c.scale(side / px, side / px)
            if (t <= 0 || t >= 1) {
                original.draw(c)
                return
            }
            // O recorte fica no aro sólido: os seis dentes giram, o furo não.
            val lo = px * .31f
            val hi = px * .69f
            c.save()
            c.clipOutRect(lo, lo, hi, hi)
            c.rotate(DockMotion.turn(t), px / 2f, px / 2f)
            original.draw(c)
            c.restore()
            c.clipRect(lo, lo, hi, hi)
            original.draw(c)
            return
        }
        c.scale(side / 960, side / 960)
        frame.rewind()
        frame.fillType = Path.FillType.EVEN_ODD
        when (index) {
            0 -> {
                val angle = -107 * DockMotion.ease(t / .35f) + 116 * DockMotion.ease((t - .35f) / .46f) -
                    9 * DockMotion.ease((t - .81f) / .19f)
                pivot.setRotate(angle, 480f, 560f)
                frame.addPath(dial)
                frame.addPath(hand, pivot)
            }
            1 -> for (i in 0..2) {
                val u = t - .12f * i
                val beat = DockMotion.ease(u / .32f) - DockMotion.ease((u - .36f) / .40f)
                val x = 160f + 240 * i
                val top = when (i) {
                    0 -> 360 + 275 * beat
                    1 -> 160 + 460 * beat
                    else -> 520 - 360 * beat
                }
                frame.addRoundRect(x, top, x + 160, 800f, 40f, 40f, Path.Direction.CW)
            }
            else -> for (i in 0..1) {
                val u = t - .18f * i
                val y = 300f + 400 * i
                val travel = DockMotion.ease(u / .38f) - DockMotion.ease((u - .42f) / .40f)
                val x = 300 + 360 * travel
                val stretch = 320 * travel * (1 - travel)
                frame.addRoundRect(120f, y - 180, 840f, y + 180, 40f, 40f, Path.Direction.CW)
                frame.addRoundRect(x - 60 - stretch, y - 60, x + 60 + stretch, y + 60, 60f, 60f, Path.Direction.CW)
            }
        }
        c.drawPath(frame, ink)
    }
}
