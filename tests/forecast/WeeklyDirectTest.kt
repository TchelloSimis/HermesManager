package br.com.tchello.pace

import org.junit.Test

class WeeklyDirectTest {
    private val start = 1_700_017_200L
    private val h = Pace.HOUR
    private fun series(hours: Int, remaining: Long) = Pace().apply {
        for (i in 0..hours * 12) add(start + i * 300L, i / 36.0, start + hours * h + remaining)
    }
    private fun rows(vararg values: Int) = Array(values.size) { i -> FloatArray(3) { values[i].toFloat() } }

    @Test fun onlyNarrowAfterLaterCyclesConfirmCoverageAndError() {
        val fit = List(24) { i -> WeeklyBands.Case(1L + i / 8, 50.0, 0.0, 10.0, 30.0, 6.0) }
        val good = WeeklyBands.learn(fit)
        check(good.active && good.shift < 0 && good.scale < 1)
        check(!WeeklyBands.learn(fit.take(16)).active)
        check(!WeeklyBands.learn(fit.map { it.copy(reset=1) }).active)
        val reversal = fit.take(16) + fit.takeLast(8).map { it.copy(actual=29.0) }
        check(!WeeklyBands.learn(reversal).active)
        val p = series(96, 24*h)
        val dense = Array(175) { i -> floatArrayOf(0f, maxOf(0,i-6).toFloat(), maxOf(35,i-6).toFloat()) }
        // A flat P90 cannot fall below the untouched three-hour forecast.
        val flat = Projection.weekly(p,dense,arrayOfNulls(3),emptyMap(),mapOf(6 to good))
        check(flat.future.getValue(p.t+6*h)[2] == 35.0)
        check(flat.future.getValue(p.t+24*h).contentEquals(Projection.weekly(p,dense,arrayOfNulls(3)).future.getValue(p.t+24*h)))
        for (i in 7..174) dense[i][2] = (i-6)*5f
        val normal = Projection.weekly(p,dense,arrayOfNulls(3))
        val tuned = Projection.weekly(p,dense,arrayOfNulls(3),emptyMap(),mapOf(6 to good))
        check(tuned.raw[6]!!.contentEquals(normal.raw[6]!!))
        check(tuned.future.getValue(p.t+6*h)[2] < normal.future.getValue(p.t+6*h)[2])
        check(tuned.future.getValue(p.t+24*h).contentEquals(normal.future.getValue(p.t+24*h)))
        check(tuned.future.values.zipWithNext().all { (a,b) -> a.indices.all { a[it] <= b[it] } })
    }

    @Test fun hourlyModelUsesRealLeadsAndStopsAtRenewal() {
        val p = series(96, 50*h + 600)
        val dense = Array(175) { i -> FloatArray(3) { maxOf(0, i-6).toFloat() } }
        dense[5].fill(51f); dense[6].fill(50f)
        dense[15].fill(14f) // spike at hour 9, contradicted by later leads
        val f = Projection.weekly(p, dense, arrayOfNulls(3))
        check(f.future.size == 201 && f.future.lastKey() == p.reset)
        check(f.future.values.zipWithNext().all { (a,b) -> a.indices.all { a[it] <= b[it] } })
        check(f.future.getValue(p.t+9*h)[1] < 14)
        check(f.sources.size == 51 && f.sources.values.all { Projection.MINI in it })
        val active = ForecastReadiness.weekly(p, f, p.t, true, "").active
        check(active == listOf("1 h", "3 h", "6 h", "12 h", "24 h", "48 h", "Até a renovação"))
        check(f.sources.keys.none { it < p.reset && (it-p.t)%h != 0L })
        check(f.future.getValue(p.t+24*h)[1] in 8.0..23.99) // personal timing changes the median
        val before = f.future.getValue(p.t+3*h)[1]
        dense[9].fill(3.8f)
        val changed = Projection.weekly(p, dense, arrayOfNulls(3))
        check(changed.future.getValue(p.t+3*h)[1] > before)
        check(changed.future.values.all { it[0] <= it[1] && it[1] <= it[2] })
    }

    @Test fun quartersFollowHistoryBeforeFiveDays() {
        val p = series(96, 100*h + 600)
        val outputs = rows(1, 16, 38, 60, 74, 80, 78)
        outputs[1][2] = 75f
        val f = Projection.weekly(p, outputs, arrayOfNulls(3))
        check(f.future.keys.toList() == (p.t+900 until p.reset step 900).toList() + p.reset)
        check(f.future.getValue(p.t+24*h)[1] == 16.0)
        check(f.sources.size == 6 && f.candidates.isEmpty())
        check(f.riskAt in p.t+6*h..p.t+24*h)
        check(f.centralAt in p.t+72*h..p.t+96*h && f.centralAt > f.riskAt)
        check(Projection.weekly(p, rows(1,16,38,40,42,45,44).also { it[1][2] = 75f },
            arrayOfNulls(3)).let { it.riskAt > 0 && it.centralAt == 0L })
        check(f.future.values.zipWithNext().all { (a,b) -> a.indices.all { a[it] <= b[it] } })
        check(f.future.values.all { it[0] <= it[1] && it[1] <= it[2] })
    }

    @Test fun earlyShapeTracksTimingNotOneBurstOrIdleDays() {
        fun simulate(slot: Int, days: Int): Projection {
            val p = Pace()
            var used = 0.0
            for (i in 0..96*12) {
                if (i % 288 == slot && i / 288 >= 4 - days) used += 3
                p.add(start + i * 300L, used, start + 102*h)
            }
            return Projection.weekly(p, rows(12,14,16,18,20,12,11), arrayOfNulls(3))
        }
        val mid = start + 99*h
        val early = simulate(12, 3)
        val late = simulate(60, 3)
        check(early.future.getValue(mid)[1] > late.future.getValue(mid)[1])
        check(early.future.getValue(start + 102*h).contentEquals(late.future.getValue(start + 102*h)))
        for (days in 0..1) check(simulate(12, days).future.keys.toList() == listOf(start + 102*h))
    }

    @Test fun directBeforeFiveDays() {
        val p = series(96, 71 * h + 900)
        check(p.context() != null && p.forecast(48) == null)
        val f = Projection.weekly(p, rows(1, 2, 3, 22, 40, 22, 18), arrayOfNulls(3))
        check(f.future.lastKey() == p.reset && f.future.getValue(p.reset)[1] == 19.0)
        check(f.sources[p.reset] == Projection.MINI)
        val q = series(96, 100 * h)
        val long = Projection.weekly(q, rows(1, 2, 3, 5, 7, 10, 8), arrayOfNulls(3))
        check(long.earlyShape && long.future.size == 400)
        check(long.sources.keys.map { long.future.getValue(it)[1] } == listOf(1.0, 2.0, 3.0, 5.0, 7.0, 10.0))
    }

    @Test fun fractionalBoundsAndFailure() {
        val q = rows(10, 20, 30, 40, 50, 8, 7)
        for (seconds in listOf(1L, 900L, 1800L, h - 1, h, 2*h, 6*h, 24*h, 96*h, Pace.WEEK)) {
            val p = series(96, seconds)
            val f = Projection.weekly(p, q, arrayOfNulls(3))
            check(f.future.lastKey() == p.reset && f.sources.lastKey() == p.reset)
            val expected = if (seconds <= h) 8.0 * seconds / h else when (seconds) {
                2*h -> 8.0
                6*h -> 10.0
                24*h -> 20.0
                else -> 50.0 // downward conflict at the final anchor cannot lower consumption
            }
            check(f.future.getValue(p.reset)[1] == expected)
        }
        val p = series(96, 100*h + 1)
        q[3][1] = Float.NaN
        q[6][0] = -1f
        val sparse = Projection.weekly(p, q, arrayOfNulls(3))
        check(p.t + 72*h !in sparse.future && sparse.future.lastKey() == p.t + 96*h)
        val offline = Projection.weekly(p, null, arrayOfNulls(3))
        check(offline.provisional && offline.future.lastKey() == p.t + 6*h)
        check(Projection.weekly(series(96, Pace.WEEK + 1), q, arrayOfNulls(3)).future.isEmpty())
    }

    private val epoch = start - 1
    private fun row(p: Pace, lead: Int, offset: Int, better: Boolean) = WeeklyBlend.Row(
        start + offset*h, start + offset*h + 30, lead, p.reset, p.used.getValue(start + offset*h),
        if (better) WeeklyBlend.Candidates(21.0, 2.0) else WeeklyBlend.Candidates(8.0, 21.0), epoch, "codex")

    @Test fun causalIndependentWeights() {
        val p = series(144, 24*h)
        val pairs = (0..72).map { row(p, 6, it, true) } + (0..4).map { row(p, 24, it*24, false) }
        fun score(now: Long) = WeeklyBlend.weights(p, pairs.reversed(), epoch, "codex", now)
        check(score(start + 6*h - 1).isEmpty())
        check(score(start + 18*h - 1).getValue(6).let { it.count == 2 && it.mini == 0.5 })
        val weights = score(p.t)
        check(weights.getValue(6).let { it.count == 13 && it.mini in 0.51..0.85 })
        check(weights.getValue(24).let { it.count == 5 && it.mini in 0.15..0.49 })
        val pred = arrayOfNulls<DoubleArray>(3)
        val f = Projection.weekly(p, rows(6, 22, 33, 44, 55, 22, 21), pred, weights)
        for ((i, lead) in listOf(6, 24).withIndex()) {
            val w = weights.getValue(lead).mini
            val pair = f.candidates.getValue(lead)
            check(pred[i]!![1] == pair.personal * (1 - w) + pair.mini * w)
            check(f.future.getValue(p.t + lead*h)[1] == pred[i]!![1])
        }
        check(f.weights.keys == setOf(6, 24))
    }

    @Test fun rejectMissingCorrectedOrExpiredOrigins() {
        val p = series(24, 144*h)
        val a = row(p, 6, 0, true)
        val invalid = listOf(a.copy(epoch = epoch-1), a.copy(provider = "anthropic"), a.copy(model = "old"),
            a.copy(reset = a.reset-1), a.copy(used = 2.0), a.copy(issued = start+901), a.copy(issued = start-1))
        fun score(rows: List<WeeklyBlend.Row>, now: Long = p.t) = WeeklyBlend.weights(p, rows, epoch, "codex", now)
        check(score(invalid).isEmpty())
        check(score(listOf(a), start + 90*Pace.DAY + 1).isEmpty())
        p.breaks.add(start + 300)
        check(score(listOf(a)).isEmpty())
        p.breaks.clear()
        check(score(listOf(a)).getValue(6).count == 1)
        p.used.remove(start)
        check(score(listOf(a)).isEmpty())
    }

    @Test fun renewalOnlyAfterDeadline() {
        val p = series(23, h)
        val pair = row(p, 0, 0, true)
        fun score() = WeeklyBlend.weights(p, listOf(pair), epoch, "codex", p.t)
        val reset = p.reset
        for (i in 1..11) p.add(p.t + 300, 8.0, reset)
        check(score().isEmpty())
        p.add(reset, 0.0, reset + Pace.WEEK)
        check(score().getValue(0).miniMae == 6.0)
        p.used.remove(reset - 300)
        check(score().isEmpty())
    }
}
