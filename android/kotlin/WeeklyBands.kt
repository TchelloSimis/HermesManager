package br.com.tchello.pace

import kotlin.math.abs
import kotlin.math.ceil

/** Fit on earlier cycles, then keep the frozen rule only if later balances support it. */
object WeeklyBands {
    data class Case(val reset: Long, val balance: Double, val low: Double, val center: Double,
                    val high: Double, val actual: Double)
    data class Rule(val count: Int, val shift: Double = 0.0, val scale: Double = 1.0,
                    val held: Int = 0, val covered: Int = 0) {
        val active get() = shift != 0.0 || scale != 1.0
        fun apply(q: DoubleArray): DoubleArray {
            val center = maxOf(0.0, q[1] + shift)
            return doubleArrayOf(maxOf(0.0, center - scale * (q[1] - q[0])), center,
                center + scale * (q[2] - q[1]))
        }
    }

    fun learn(cases: List<Case>): Rule {
        val base = Rule(cases.size)
        if (cases.size < 20) return base
        // Split by renewal, never by overlapping origins in the same cycle.
        val boundary = cases[cases.size - 8].reset
        val cut = cases.indexOfFirst { it.reset == boundary }
        if (cut < 12) return base
        val fit = cases.take(cut)
        if (fit.map { it.reset }.distinct().size < 2) return base
        // Exhausted balances censor demand. Never infer a smaller spread from them.
        if (fit.any { it.actual >= it.balance }) return base
        val residual = fit.map { it.actual - it.center }.sorted()
        val shift = ((residual[cut/2] + residual[(cut-1)/2]) / 4).coerceIn(-5.0, 5.0)
        val errors = fit.map {
            val error = it.actual - maxOf(0.0, it.center + shift)
            val half = if (error < 0) it.center - it.low else it.high - it.center
            abs(error) / maxOf(0.5, half)
        }.sorted()
        // Finite-sample rank for a nominal 80% band; not a coverage guarantee.
        val scale = errors[ceil(.8 * (cut + 1)).toInt() - 1].coerceIn(.5, 2.0)
        val held = cases.drop(cut)
        val proposed = Rule(cases.size, shift, scale)
        fun loss(rule: Rule): Triple<Double, Double, Int> {
            var error = 0.0
            var score = 0.0
            var hits = 0
            for (row in held) {
                val q = rule.apply(doubleArrayOf(row.low, row.center, row.high))
                val lo = minOf(row.balance, q[0])
                val hi = minOf(row.balance, q[2])
                error += abs(row.actual - minOf(row.balance, q[1]))
                val miss = maxOf(0.0, lo - row.actual, row.actual - hi)
                score += hi - lo + 10 * miss
                if (miss == 0.0) hits++
            }
            return Triple(error, score, hits)
        }
        val old = loss(base)
        val next = loss(proposed)
        if (next.first > old.first || next.second >= old.second || next.third < .8 * held.size) return base
        return proposed.copy(held = held.size, covered = next.third)
    }
}
