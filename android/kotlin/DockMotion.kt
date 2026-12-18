package br.com.tchello.pace

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/** Distâncias em px e velocidades em px/s, tanto nas abas quanto no paginador principal. */
object DockMotion {
    // Indeciso / horizontal / filho. A primeira decisão vale até soltar.
    @JvmStatic fun axis(dx: Float, dy: Float, slop: Int): Int {
        val x = abs(dx)
        val y = abs(dy)
        if (maxOf(x, y) <= slop) return 0
        return if (x > 1.5f * y) 1 else -1
    }

    // Índices visíveis, não IDs de agrupamento. Na ponta, o gesto passa ao dock.
    @JvmStatic fun neighbour(index: Int, count: Int, dx: Float): Int {
        val next = index - dx.sign.toInt()
        return if (next in 0 until count && next != index) next else -1
    }

    @JvmStatic fun clamp(page: Float): Float = page.coerceIn(0f, 3f)
    @JvmStatic fun dock(x: Float, slot: Float): Float = clamp(x / slot - .5f)

    @JvmStatic fun target(origin: Float, dx: Float, width: Int, vx: Float, minTravel: Int, minSpeed: Int): Int {
        // O dedo pode interromper a mola entre páginas. Um deslocamento mínimo
        // nessa posição não deve avançar mais uma página.
        val start = Math.round(origin)
        val fling = abs(dx) >= minTravel && abs(vx) >= minSpeed && vx * dx > 0
        val position = clamp(origin - dx / width)
        val travel = position - start
        if ((abs(dx) / width >= .30f || fling) && travel * dx < 0) {
            return Math.round(clamp(start + travel.sign))
        }
        return Math.round(position)
    }

    // Resposta subamortecida de massa unitária, limitada ao primeiro contato.
    @JvmStatic fun spring(seconds: Float, stiffness: Int, damping: Float): Float {
        val u = seconds * sqrt(stiffness.toDouble())
        val w = sqrt((1f - damping * damping).toDouble())
        return minOf(1.0, 1 - exp(-damping * u) * (cos(w * u) + damping / w * sin(w * u))).toFloat()
    }

    @JvmStatic fun ease(t: Float): Float {
        val u = t.coerceIn(0f, 1f)
        return u * u * (3 - 2 * u)
    }

    @JvmStatic fun turn(t: Float): Float = 60 * (.91f * ease(t / .76f) + .09f * ease((t - .76f) / .24f))
}
