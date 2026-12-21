package br.com.tchello.pace

import org.junit.Test

class ReadinessTest {
    private val start = 1_700_017_200L
    private val hour = Pace.HOUR
    private fun history(count: Int, renewal: Long = start + Pace.WEEK) = Pace().apply {
        for (step in 0..count * 12) add(start + step * 300, step / 36.0, renewal)
    }

    @Test fun rollingWindow() {
        val valid = BooleanArray(336) { it < 95 }
        check(ForecastReadiness.firstReady(valid, 6) == 1)
        valid[94] = false; valid[335] = true
        check(ForecastReadiness.firstReady(valid, 6) == 2)
        check(ForecastReadiness.firstReady(BooleanArray(336) { true }, 0) == 6)
    }

    @Test fun weeklyReadiness() {
        val p = history(27)
        val f = Projection.make(p, arrayOfNulls(3))
        val summary = ForecastReadiness.weekly(p, f, p.t, true, "Inicial")
        check(summary.active == listOf("1 h", "3 h", "6 h")) { summary }
        val eta = summary.pending.associate { it.label to it.time }
        check(eta.getValue("24 h") == start + 96 * hour && eta["48 h"] == eta["24 h"]) { eta }
        check(eta.getValue("72 h") == eta["24 h"]) { eta } // coincides exactly with reset
        check(eta.getValue("96 h") == null)
        check(eta.getValue("Até a renovação") == eta["24 h"])
        check(summary.pending.first { it.label == "Até a renovação" }.reason == "Chronos-3 Mini")
        check(ForecastReadiness.weekly(p, f, p.t + 901, true, "").pending.isEmpty())
        check(ForecastReadiness.weekly(p, f, p.t, false, "").pending.none { it.reason.contains("Chronos") })
    }

    @Test fun noHistoryAndInterruptedSeries() {
        val empty = ForecastReadiness.weekly(Pace(), null, start, true, "")
        check(empty.active.isEmpty() && empty.pending.isEmpty())
        val p = history(100)
        p.add(p.t + 1_201, 36.0, p.reset)
        val pending = ForecastReadiness.weekly(p, null, p.t, true, "").pending
        check(pending.first { it.label == "24 h" }.time == p.t + 6 * hour)
    }

    @Test fun earlyRequiresTwoActiveBlocksAndCanReachRenewal() {
        val quiet = Pace()
        for (s in 0..216) quiet.add(start + 300L * s, 0.0, start + Pace.WEEK)
        val eta = ForecastReadiness.weekly(quiet, null, quiet.t, false, "").pending
        check(eta.first { it.label == "6 h" }.time == quiet.t + 6 * hour + 300)
        val p = history(3, start + 4 * hour)
        val end = ForecastReadiness.weekly(p, null, p.t, false, "").pending.first { it.label == "Até a renovação" }
        check(end.time == p.t + 300 && end.reason == "Ritmo recente") { end }
    }

    @Test fun fiveHourBoundaries() {
        val reset = start + 18_000
        val samples = (0..4).map { longArrayOf(start + 300L * it, it.toDouble().toBits(), reset) }
        val f = requireNotNull(FiveHour.predict(samples, start + 1200, null))
        check(f.continuousSteps == 4 && f.contexts.count { it } == 4)
        val limited = ForecastReadiness.short(f, f.at, true)
        check(limited.active.isEmpty() && limited.pending.all { it.time == null })
        f.contexts = BooleanArray(336) { it < 100 }
        val available = ForecastReadiness.short(f, f.at, true)
        check(available.pending.first { it.label == "4 h" }.time == f.at + 600)
        check(ForecastReadiness.short(f, reset, true).pending.isEmpty())
    }
}
