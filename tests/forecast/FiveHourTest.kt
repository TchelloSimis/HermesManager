package br.com.tchello.pace

/** Synthetic JVM checks. The callback is the only boundary replaced here. */
object FiveHourTest {
    private const val T = 1_700_017_237L // not a UTC bucket boundary
    private const val STEP = 300L
    private const val WINDOW = 18_000L
    private const val DAY = 86_400L
    private val output = arrayOf(floatArrayOf(1f, 2f, 3f), floatArrayOf(4f, 5f, 6f), floatArrayOf(8f, 12f, 120f))
    private val forbidden: (FloatArray) -> Array<FloatArray> = { throw AssertionError("Mini must not run") }

    private fun row(t: Long, used: Double, reset: Long = T + WINDOW) = longArrayOf(t, used.toBits(), reset)
    private fun cycle(start: Long, end: Int, used: (Int) -> Double = { it * .5 }) =
        (0..end).map { row(start + it * STEP, used(it), start + WINDOW) }

    private fun dense(end: Int = 12) =
        cycle(T - 2 * WINDOW, 59) + cycle(T - WINDOW, 59) + cycle(T, end)

    private fun run(rows: List<LongArray>, now: Long = rows.last()[0], mini: ((FloatArray) -> Array<FloatArray>)? = forbidden): FiveHour.Result {
        val r = checkNotNull(FiveHour.predict(rows, now, mini))
        check(r.at <= now && now < r.reset && r.history.lastKey() == r.at && r.history[r.at] == r.left)
        check(r.cycleStart in r.reset - WINDOW..r.at)
        check(r.history.keys.all { it in r.cycleStart..r.at } && r.history.values.all { it in 0.0..100.0 })
        check(r.history.keys.containsAll(r.gaps))
        check(r.sources.keys == r.future.keys && r.linear.keys == r.future.keys)
        check(r.sources.values.none { it.isBlank() } && r.linear.values.all { it in 0.0..r.left })
        check(r.usual.keys.all { it in r.cycleStart until r.reset && (it - r.cycleStart) % STEP == 0L })
        check(r.usual.values.all { it in 0.0..100.0 })
        check(if (r.usual.isEmpty()) r.usualCycles == 0 else r.usualCycles >= 5)
        var prev = DoubleArray(3) { r.left }
        for ((t, band) in r.future) {
            check(t > now && t <= r.reset && (t - r.at) % STEP == 0L)
            check(band.size == 3 && band[0] <= band[1] && band[1] <= band[2])
            check(band.indices.all { band[it] in 0.0..prev[it] })
            prev = band
        }
        return r
    }

    private fun validation() {
        val bad = listOf(longArrayOf(), longArrayOf(T, 0), longArrayOf(T, 0, T + 10, 1),
            row(0, 10.0, 1), row(-5, 0.0, 5), row(T, -1.0), row(T, 100.01), row(T, Double.NaN),
            row(T, Double.POSITIVE_INFINITY), row(T, 0.0, T), row(T, 0.0, T + WINDOW + 1),
            row(T, 1.0, Long.MAX_VALUE), row(T + 1, 0.0))
        check(FiveHour.predict(emptyList(), T, forbidden) == null)
        for (v in bad) check(FiveHour.predict(listOf(v), T, forbidden) == null)
        val first = run(listOf(row(T, 8.2)))
        check(first.history.size == 1 && first.left == 100 - 8.2 && first.future.isEmpty() && !first.stale)
        check(run(listOf(row(T, 0.0))).left == 100.0)
        check(run(cycle(T, 36)).future.isEmpty()) // no other cycle
        val full = run(dense() + row(T + 13 * STEP, 100.0))
        check(full.left == 0.0 && full.future.isEmpty())
        check(FiveHour.predict(dense(), T + WINDOW, forbidden) == null)
        check(FiveHour.predict(listOf(row(T, 2.0), row(T + STEP, 3.0, T + STEP + 1)), T + STEP + 1, forbidden) == null)
    }

    private fun gridAndCutoff() {
        val now = T + 12 * STEP
        val rows = cycle(T - 2 * WINDOW, 59) + cycle(T - WINDOW, 25) + cycle(T, 12) { if (it < 12) 8.2 else 8.45 }
        var calls = 0
        val model: (FloatArray) -> Array<FloatArray> = { x ->
            calls++
            check(x.size == 336 && x.count { it.isFinite() } == 96)
            check(x[335] == .25f && (324..334).all { x[it] == 0f })
            check(x[323].isNaN() && x[263].isNaN() && x[262] == .5f)
            check(x.take(204).all { it.isNaN() })
            output
        }
        val extended = rows + row(now + 1, 80.0) + cycle(T, 59).drop(13) + cycle(T + WINDOW, 59)
        val r = run(extended, now, model)
        check(calls == 1 && r.source.contains("Chronos") && r.history.size == 13 && r.gaps.isEmpty())
        check(r.future.keys.toList() == listOf(6, 24, 48).map { now + it * STEP })
        check(r.future.getValue(now + STEP * 6).contentEquals(doubleArrayOf(r.left - 3, r.left - 2, r.left - 1)))
        check(r.future.getValue(r.reset).contentEquals(doubleArrayOf(0.0, r.left - 12, r.left - 8)))
        val cutoff = run(rows, now, model)
        check(cutoff.history == r.history && r.future.all { (t, q) -> q.contentEquals(cutoff.future[t]) })
        check(run(rows.drop(1)).future.isEmpty()) // 95
        check(run(rows, now + 901).let { it.stale && it.future.isEmpty() })
        check(!run(rows, now + 900, model).stale && calls == 3)
    }

    private fun continuity() {
        val rows = dense()
        val t = rows.last()[0]
        val gap = run(rows.dropLast(2) + rows.last())
        check(gap.gaps == setOf(t) && gap.future.isEmpty() && gap.history.size == 12)
        val correction = run(rows.dropLast(1) + row(t, 2.0))
        check(correction.left == 98.0 && correction.gaps == setOf(t) && correction.future.isEmpty())
        val changed = run(rows.dropLast(1) + row(t, 50.0, t + WINDOW))
        check(changed.history == mapOf(t to 50.0) && changed.gaps.isEmpty() && changed.future.isEmpty())
        check(run(rows.dropLast(1) + row(t + 200, 6.0)).gaps == setOf(t + 200))
        val resume = rows + (13..19).map { row(T + it * STEP, 1.0) }
        val resumed = run(resume) { x ->
            check(x[329].isNaN() && x.takeLast(6).all { it == 0f })
            output
        }
        check(resumed.gaps == setOf(t + STEP) && resumed.future.isNotEmpty())
        val exhausted = cycle(T - 3 * WINDOW, 59) { 100.0 } + rows
        val bounded = run(exhausted) { x ->
            check(x.count { it.isFinite() } == 130) // capped silence is missing
            output
        }
        check(bounded.future.isNotEmpty())
    }

    private fun boundaries() {
        val t = T + 13 * STEP
        val prior = dense().dropLast(1) + row(t - STEP, 80.0)
        val early = run(prior + row(t, 3.0))
        check(early.cycleStart == t && early.history == mapOf(t to 97.0) && early.gaps.isEmpty() && early.future.isEmpty())
        val same = run(prior + row(t, 80.0, T + WINDOW + 1))
        check(same.cycleStart == t && same.history == mapOf(t to 20.0) && same.future.isEmpty())
        val idle = run(prior + row(t, 80.0), mini = null) // no observable change
        check(idle.cycleStart == T && idle.history.size == 14 && idle.gaps.isEmpty())
        val correction = run(prior + row(t, 79.9))
        check(correction.cycleStart == T && correction.history.size == 14 && correction.gaps == setOf(t))
        val capped = prior + row(t, 100.0) + row(t + STEP, 100.0)
        check(run(capped).let { it.cycleStart == T && it.gaps == setOf(t + STEP) })
        check(run(capped + row(t + 2 * STEP, 1.0)).cycleStart == t + 2 * STEP)
        for (r in listOf(T + WINDOW, T + WINDOW + 17)) {
            val next = prior + (0..6).map { row(t + it * STEP, 3.0 + it, r) }
            check(run(next.dropLast(1)).future.isEmpty())
            val f = run(next) { x ->
                check(x[329].isNaN() && x[328] == 74.5f && x.takeLast(6).all { it == 1f })
                output
            }
            check(f.cycleStart == t && f.history.size == 7 && f.left == 91.0)
            check(f.linear.getValue(f.at + STEP * 6) == 85.0)
            check(run(next + row(f.at + 3 * STEP, 10.0, r)).let {
                it.cycleStart == t && it.gaps == setOf(it.at) && it.future.isEmpty()
            })
        }
        val week = Pace().apply { add(T, 8.2, T + DAY); add(t, 8.2, T + DAY) }
        check(week.cycleStart == T && early.cycleStart == t)
        week.add(t + STEP, 0.0, week.reset)
        check(week.cycleStart == t + STEP && idle.cycleStart == T)
    }

    private fun twoRestorations() {
        val t = T + STEP
        val rows = listOf(row(T, 90.0), row(t, 0.0)) + (1..5).map { row(t + it * STEP, it.toDouble()) } +
            row(t + 6 * STEP, 0.0)
        val week = Pace()
        for (i in 0..7) week.add(T + i * STEP, 0.0, T + 7 * DAY)
        val first = run(rows, t)
        val second = run(rows)
        check(first.left == 100.0 && first.cycleStart == t)
        check(second.cycleStart == t + 6 * STEP && second.history == mapOf(second.at to 100.0))
        check(week.cycleStart == T && week.left == 100.0 && week.breaks.isEmpty())

        val weekly = Pace().apply {
            add(T, 90.0, T + DAY)
            add(t, 0.0, t + 7 * DAY)
            check(cycleStart == t && left == 100.0)
            for (i in 1..5) add(t + i * STEP, i.toDouble(), reset)
            add(t + 6 * STEP, 0.0, reset)
        }
        check(weekly.cycleStart == weekly.t && weekly.left == 100.0 && weekly.breaks.size == 2)
        check(weekly.span(t, t + 5 * STEP) == 5.0 && weekly.span(t, weekly.t).isNaN())
        val untouched = run(cycle(T, 7) { 0.0 })
        check(untouched.cycleStart == T && untouched.history.size == 8 && untouched.gaps.isEmpty())
    }

    private fun resetHabit() {
        // Historical drops cannot contribute two different phases of one
        // nominal cycle, nor count twice to meet the five-cycle threshold.
        val history = (28 downTo 1).flatMap { d ->
            cycle(T - d * DAY, 59) { k -> if (k < 18) 50.0 + k else 1.0 }
        }
        val t = T + 12 * STEP + 7
        val rows = history + row(T, 77.0) + (0..6).map { row(t + it * STEP, 2.0 + it) }
        val first = run(rows.dropLast(6), mini = null)
        val f = run(rows, mini = null)
        check(f.cycleStart == t && f.history.firstKey() == t && first.usual == f.usual)
        check(f.usual.firstKey() == t && f.usual[t] == 50.0 && f.usual.lastKey() == t + 17 * STEP)
        check(f.future.lastKey() == t + 17 * STEP && f.future.values.last()[1] == 81.0)
        val normal = run(history + cycle(T, 6) { 2.0 + it }, mini = null)
        check(normal.usual.lastKey() == T + 17 * STEP && normal.future.lastKey() == T + 17 * STEP)
    }

    private fun horizons() {
        for ((last, n) in listOf(6 to 3, 12 to 3, 13 to 2, 36 to 2, 37 to 1, 54 to 1)) {
            val r = run(dense(last)) { output }
            check(r.future.size == n && r.future.lastKey() == r.at + listOf(6, 24, 48)[n - 1] * STEP)
        }
        check(run(dense(55)).future.isEmpty())
        check(run(dense(5)).future.isEmpty())
        val crossed = run(dense()) { arrayOf(output[0], floatArrayOf(0f, 0f, 1f), output[2]) }
        check(crossed.future.values.first().contentEquals(crossed.future.values.elementAt(1)))
    }

    private fun miniFailures() {
        val rows = dense()
        for (bad in listOf(floatArrayOf(0f), floatArrayOf(-1f, 1f, 2f), floatArrayOf(1f, 3f, 2f),
            floatArrayOf(1f, Float.NaN, 3f), floatArrayOf(0f, 1f, Float.POSITIVE_INFINITY))) {
            check(run(rows) { arrayOf(output[0], bad, output[2]) }.future.isEmpty())
        }
        check(run(rows) { arrayOf(output[0]) }.future.isEmpty())
        check(run(rows) { throw IllegalArgumentException() }.future.isEmpty())
        check(run(rows) { throw UnsatisfiedLinkError() }.future.isEmpty())
        val cancelled = java.util.concurrent.CancellationException()
        check(runCatching { run(rows) { throw cancelled } }.exceptionOrNull() === cancelled)
    }

    private fun profile(start: Long, rising: Boolean, end: Int) = cycle(start, end) { k ->
        // Same spend at step 18; only the ordering of the last two quarters of an hour differs.
        val a = if (rising) 0.0 else 3.0
        val b = 3.0 - a
        a * (k - 12).coerceIn(0, 3) + b * (k - 15).coerceIn(0, 3) +
            (if (rising) 1.5 else .25) * (k - 18).coerceAtLeast(0)
    }

    private fun personal() {
        val history = (21 downTo 1).flatMap { profile(T - it * DAY, it % 2 == 0, 59) }
        val rising = profile(T, true, 18)
        val falling = profile(T, false, 18)
        val a = run(history + rising)
        val b = run(history + falling, mini = null)
        check(a.source.contains("pessoal", true) && a.left == b.left && a.history.size == rising.size)
        check(a.future.lastKey() == a.reset - STEP)
        check(a.future.keys.map { (it - a.at) / 60 } == (5L..205L step 5L).toList())
        check(a.future.getValue(a.at + 6 * STEP)[1] == a.left - 9.0)
        check(b.future.getValue(b.at + 6 * STEP)[1] == b.left - 1.5)
        check(run(history.take(4 * 60) + rising).future.isEmpty())
        val partial = history.filterNot { (it[0] - T).mod(DAY) == 30 * STEP }
        check(run(partial + rising).future.lastKey() == a.at + 11 * STEP)
        val holes = history.filterNot { (it[0] - T).mod(DAY) == 21 * STEP }
        check(run(holes + rising).future.keys.toList() == (1..2).map { a.at + it * STEP })
        val missingEndpoint = history.filterNot { (it[0] - T).mod(DAY) == 24 * STEP }
        check(run(missingEndpoint + rising).future.keys.toList() == (1..5).map { a.at + it * STEP }) // don't shift origin to avoid the missing target
        check(run(history + rising.dropLast(2) + rising.last()).future.isEmpty())
        check(run(history + rising, a.at + 901).future.isEmpty())
        val expired = (80 downTo 71).flatMap { profile(T - it * DAY, true, 59) }
        check(run(expired + rising).future.isEmpty())
        val both = history + dense().dropLast(13) + rising
        var failures = 0
        val fallback = run(both) { failures++; throw IllegalStateException() }
        check(failures == 1 && fallback.source == a.source && fallback.future.isNotEmpty())
        check(run(both) { output }.source.contains("Chronos"))
    }

    private fun retention() {
        val history = (335 downTo 1).flatMap { cycle(T - it * WINDOW, 59) }
        val rows = history + cycle(T, 59)
        check(rows.size == 20160)
        val now = T + 12 * STEP
        val a = run(rows, now, null)
        check(a.future.size == 48 && a.future.lastKey() == a.reset)
        check(a.future.getValue(a.reset).all { it == a.left - 24.0 })
        val b = run(rows, now) { x ->
            check(x.count { it.isNaN() } == 6 && x.filter { it.isFinite() }.all { it == .5f })
            output
        }
        check(b.source.contains("Chronos") && b.history == a.history)
    }

    private fun anchors() {
        val history = (21 downTo 2).flatMap { cycle(T - it * DAY, 59) { k -> k.toDouble() } }
        val native = run(dense()) { output }
        val both = run(history + dense()) { output }
        check(both.future.size == 48 && both.sources.size == both.future.size)
        for ((t, q) in native.future) {
            check(both.future.getValue(t).contentEquals(q))
            check(both.sources.getValue(t).contains("Chronos"))
        }
        val near = both.at + 3 * STEP
        check(both.sources.getValue(near).contains("ajust"))
        check(both.future.getValue(near).contentEquals(doubleArrayOf(both.left - 3, both.left - 2, both.left - 1)))
        check(both.sources.filterKeys { it !in native.future }.values.none { it.contains("Chronos") })
        for ((t, v) in both.linear) check(v == both.left - .5 * ((t - both.at) / STEP))
        val crossed = run(history + dense()) { arrayOf(output[0], floatArrayOf(0f, 0f, 1f), output[2]) }
        check(crossed.sources.getValue(both.at + 24 * STEP).contains("ajust"))
        val later = run(history + dense(), both.at + 900) { output }
        check(near !in later.future && later.future.firstKey() == both.at + 4 * STEP)
        val two = run(history + dense(36)) { output }
        check(two.future.keys.toList() == (1..24).map { two.at + it * STEP })
        check(two.sources.values.count { it.startsWith("Chronos") } == 2)
        check(two.future.getValue(two.at + STEP)[1] != two.future.getValue(two.at + 2 * STEP)[1])
        // 6 valid recent deltas with slight collection jitter, still >270 min left.
        fun early(t: Long, n: Int) = cycle(t, n).onEach { if (it[0] > t) it[0] -= 30 }
        val long = run((21 downTo 1).flatMap { early(T - it * DAY, 60) } + early(T, 6), mini = null)
        check(long.future.keys.map { (it - long.at) / 60 } == (5L..270L step 5L).toList())
        check(long.future.lastKey() < long.reset && long.future.getValue(long.future.lastKey())[1] == long.left - 27)
        val tail = run(history + cycle(T, 57), mini = null)
        check(tail.future.keys == setOf(tail.at + STEP, tail.at + 2 * STEP))
        check(run(history + cycle(T, 59), mini = null).future.isEmpty())
    }

    private fun habitual() {
        val history = (21 downTo 1).flatMap { d ->
            cycle(T - d * DAY, 44) { k -> if (d == 1) 99.0 else k.toDouble() }
                .filterIndexed { k, _ -> k in 10..20 || k >= 25 }
        }
        val first = run(history + row(T, 80.0))
        check(first.future.isEmpty() && first.usual.keys.map { (it - T) / STEP } ==
            (10L..20L).toList() + (25L..44L).toList())
        check(first.usual.all { (t, v) -> v == 100.0 - (t - T) / STEP })
        val changed = run(history + cycle(T, 30) { 100.0 })
        val missing = run(history + row(T + 31 * STEP, .25))
        val stale = run(history + row(T, 3.0), T + 901)
        for (other in listOf(changed, missing, stale)) {
            check(first.usual == other.usual && first.usualCycles == other.usualCycles)
        }
        val future = run(history + profile(T, false, 59), T + 18 * STEP)
        check(first.usual == future.usual)
        // A fifth reset overlapping the current window is not another independent cycle.
        val overlap = listOf(1, 2, 7, 8).flatMap { cycle(T - it * DAY, 59) } + cycle(T - 3 * 3600, 30)
        check(run(overlap + row(T, 1.0)).usual.isEmpty())
        // Many distinct cycles, but one has most of the mass.
        val weak = listOf(1, 56, 57, 58, 63, 64, 65).flatMap { cycle(T - it * DAY, 59) }
        val unsupported = run(weak + cycle(T, 12))
        check(unsupported.usual.isEmpty() && unsupported.future.isEmpty())
    }

    private fun localTime() {
        val zone = java.time.ZoneId.systemDefault()
        val day = java.time.LocalDate.of(2025, 4, 9) // Wednesday
        fun start(d: Int, h: Int, m: Int) = day.minusDays(d.toLong()).atTime(h, m).atZone(zone).toEpochSecond()
        val t = start(0, 0, 10)
        val current = cycle(t, 12)
        val weekends = (1..28).filter { day.minusDays(it.toLong()).dayOfWeek.value >= 6 }
        val otherDays = weekends.flatMap { cycle(start(it, 0, 10), 59) }
        val otherHours = (1..28).flatMap { cycle(start(it, 12, 10), 59) }
        val unrelated = run(otherDays + otherHours + current, mini = null)
        check(unrelated.usual.isEmpty() && unrelated.future.isEmpty())
        val close = (2..28).flatMap { cycle(start(it, 23, 50), 59) }
        val midnight = run(close + current, mini = null)
        check(midnight.usual[t] == 100.0 && midnight.future.isNotEmpty())
        val all = run(close + otherHours + current, mini = null)
        check(all.usual == midnight.usual && all.usualCycles == midnight.usualCycles)
    }

    private fun directQuantiles() {
        // Different times of a burst; all trajectories converge at 30 min.
        // Neither interpolating the endpoints nor summing marginal quantiles
        // can recover this pair of distributions.
        val past = (35 downTo 1).flatMap { d ->
            cycle(T - d * DAY, 59) { k ->
                when {
                    k <= 12 -> k * .5
                    k <= 15 -> 6.0 + d % 3
                    else -> 18.0
                }
            }
        }
        val r = run(past + cycle(T, 12))
        check(r.future.getValue(r.at + 3 * STEP).contentEquals(doubleArrayOf(92.0, 93.0, 94.0)))
        check(r.future.getValue(r.at + 6 * STEP).all { it == 82.0 })
        check(r.sources.values.none { it.contains("ajust") })
        val stopped = past.onEach { if ((it[0] - T).mod(DAY) == 16 * STEP) it[1] = 100.0.toBits() }
        check(run(stopped + cycle(T, 12)).future.keys.toList() == (1..4).map { r.at + it * STEP })
    }

    private fun peak() {
        // Same recent quarters and balance; one trace just came down from a spike.
        fun burst(t: Long, high: Boolean, n: Int) = cycle(t, n) { k ->
            val prior = if (high) 4.0 * (k - 9).coerceIn(0, 3) else 12.0
            prior + (k - 12).coerceIn(0, 6) + (if (high) .25 else 1.0) * (k - 18).coerceAtLeast(0)
        }
        val history = (28 downTo 1).flatMap { burst(T - it * DAY, it % 2 == 0, 59) }
        val a = run(history + burst(T, true, 18))
        val b = run(history + burst(T, false, 18))
        check(a.left == b.left && a.linear == b.linear && a.usual == b.usual)
        check(a.future.getValue(a.at + 12 * STEP)[1] == a.left - 3)
        check(b.future.getValue(b.at + 12 * STEP)[1] == b.left - 12)
    }

    private fun rollingOrigins() {
        // One origin per held-out cycle. No part of that cycle after the origin
        // is supplied to predict. Compare against the same measured endpoints.
        val trace = (35 downTo 0).map { d ->
            cycle(T - d * DAY, 59) { k ->
                k.coerceAtMost(12) * 1.5 + (k - 12).coerceAtLeast(0) * (.25 + (d % 3) * .125)
            }
        }
        val errors = sortedMapOf<Int, DoubleArray>()
        for (i in trace.size - 7 until trace.size) {
            val rows = trace.take(i).flatten() + trace[i].take(13)
            val r = run(rows, mini = null)
            val cut = run(trace.flatten(), r.at, null)
            check(r.future.isNotEmpty() && r.future.keys == cut.future.keys && r.usual == cut.usual)
            for ((t, band) in r.future) {
                check(band.contentEquals(cut.future.getValue(t)))
                val target = trace[i].firstOrNull { it[0] == t } ?: continue // no measurement at reset
                val truth = 100 - Double.fromBits(target[1])
                val e = errors.getOrPut(((t - r.at) / 60).toInt()) { DoubleArray(3) }
                e[0]++; e[1] += kotlin.math.abs(truth - band[1]); e[2] += kotlin.math.abs(truth - r.linear.getValue(t))
            }
        }
        check(errors.keys.toList() == (5..235 step 5).toList())
        for ((h, e) in errors) {
            check(e[0] == 7.0 && e[1] < e[2])
            println("Synthetic +${h}m n=${e[0].toInt()} MAE(pp) personal=${e[1]/e[0]} linear=${e[2]/e[0]}")
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        val cases = listOf(::validation, ::gridAndCutoff, ::continuity, ::boundaries, ::twoRestorations, ::resetHabit, ::horizons, ::miniFailures,
            ::personal, ::retention, ::anchors, ::habitual, ::localTime, ::directQuantiles, ::peak, ::rollingOrigins)
        for (case in cases) case()
        println("FiveHourTest OK (${cases.size} synthetic groups)")
    }
}
