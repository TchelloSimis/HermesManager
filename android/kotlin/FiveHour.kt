package br.com.tchello.pace

import java.time.Instant
import java.time.ZoneId
import java.util.NavigableMap
import java.util.TreeMap
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.ln1p

/** One as-of snapshot. Epoch seconds; percentage points of the short allowance only. */
object FiveHour {
    private const val STEP = 300L
    private const val WINDOW = 18_000L
    private const val DAY = 86_400L
    private const val RECENT = 6
    private val steps = intArrayOf(6, 24, 48)

    private const val MINI = "Chronos-3 Mini"
    private const val PERSONAL = "Histórico pessoal"

    class Result @JvmOverloads constructor(
        @JvmField val at: Long,
        @JvmField val reset: Long,
        @JvmField val left: Double,
        @JvmField val stale: Boolean,
        @JvmField val source: String,
        @JvmField val history: NavigableMap<Long, Double>,
        @JvmField val future: NavigableMap<Long, DoubleArray>,
        @JvmField val gaps: Set<Long>,
        @JvmField val usual: NavigableMap<Long, Double> = TreeMap(),
        @JvmField val usualCycles: Int = 0,
        @JvmField val sources: Map<Long, String> = emptyMap(),
        @JvmField val linear: Map<Long, Double> = emptyMap()
    ) {
        // Body property: the original Java constructor overloads stay unchanged.
        @JvmField var cycleStart: Long = reset - 18_000L
        // Eligibility only: never use the number of prior cycles as a personal prediction.
        internal var contexts = BooleanArray(0)
        internal var continuousSteps = 0
        internal var priorCount = 0
        @JvmField var scores: List<ShortAccuracy.Score> = emptyList()
    }

    private class Reading(val at: Long, val used: Double, val reset: Long) {
        val bucket = at / STEP
        val remaining = reset - at
        var run = 0 // number of consecutive usable deltas ending here, not a cycle ID
        var cycleStart = reset - WINDOW

        fun after(p: Reading) {
            if (Pace.newCycle(p.reset, reset, p.used, used)) {
                // If the nominal window would include an older observation,
                // only the first new reading is a safe lower bound for ranking.
                if (p.at >= cycleStart || at < p.reset) cycleStart = at
                return
            }
            cycleStart = p.cycleStart
            if (continuous(p.at, p.used, at, used)) run = p.run + 1
        }
    }

    // Called only within a single renewal, including in the prospective journal.
    internal fun continuous(previousAt: Long, previous: Double, at: Long, used: Double) =
        at / STEP == previousAt / STEP + 1 && at - previousAt in STEP / 2..STEP + STEP / 2 &&
            previous >= 0 && previous < 100 && used in previous..100.0

    private fun readings(samples: List<LongArray>, now: Long): List<Reading> {
        // Apply the cutoff BEFORE selecting a bucket's newest sample. A later
        // observation in the same bucket must not replace the as-of reading.
        val buckets = TreeMap<Long, Reading>()
        for (row in samples) {
            if (row.size != 3) continue
            val t = row[0]
            if (t !in 1..253_402_300_799L || t > now || now - t >= 70 * DAY) continue
            val used = Double.fromBits(row[1])
            val reset = row[2]
            if (used !in 0.0..100.0 || reset <= t || reset - t > WINDOW) continue
            val key = t / STEP
            if (t > (buckets[key]?.at ?: 0L)) buckets[key] = Reading(t, used, reset)
        }
        val rows = buckets.values.toList()
        for (i in 1 until rows.size) rows[i].after(rows[i - 1])
        return rows
    }

    @JvmStatic fun predict(
        samples: List<LongArray>, now: Long, mini: ((FloatArray) -> Array<FloatArray>)?
    ): Result? {
        val rows = readings(samples, now)
        val last = rows.lastOrNull() ?: return null
        if (last.reset <= now) return null // never revive a superseded cycle
        val left = 100 - last.used
        val stale = now - last.at > 900
        val history = TreeMap<Long, Double>()
        val gaps = mutableSetOf<Long>()
        val start = rows.indexOfLast { it.at < last.cycleStart } + 1
        for (i in start..rows.lastIndex) {
            val r = rows[i]
            history[r.at] = 100 - r.used
            if (i > start && r.run == 0) gaps.add(r.at)
        }

        val zone = ZoneId.systemDefault()
        val cycles = priorCycles(rows, last.reset)
        val usual = TreeMap<Long, Double>()
        val support = habitual(rows, cycles, last.cycleStart, zone, usual)
        val future = TreeMap<Long, DoubleArray>()
        val sources = TreeMap<Long, String>()
        val linear = TreeMap<Long, Double>()
        if (!stale && left > 0 && last.run >= RECENT && last.remaining > STEP) {
            val model = if (mini != null && last.remaining >= steps[0] * STEP) chronos(rows, mini) else null
            val rate = (last.used - rows[rows.lastIndex - RECENT].used) / RECENT
            val recent = Rhythm(rows, rows.lastIndex)
            // Insert the three native anchors FIRST. Later, fit each direct
            // estimate inside its two neighbours, never the other way round.
            fun add(h: Int, native: DoubleArray?) {
                val t = last.at + h * STEP
                if (t <= now || t > last.reset) return
                val q = native ?: personal(rows, cycles, h, zone, recent) ?: return
                val ceiling = future.lowerEntry(t)?.value
                val floor = future.higherEntry(t)?.value
                var adjusted = false
                future[t] = DoubleArray(3) { j ->
                    // High demand gives low balance. Clip to the allowance
                    // before checking for a temporal consistency adjustment.
                    val raw = (left - q[2 - j]).coerceAtLeast(0.0)
                    val value = raw.coerceIn(floor?.get(j) ?: 0.0, ceiling?.get(j) ?: left)
                    if (value != raw) adjusted = true
                    value
                }
                linear[t] = (left - h * rate).coerceAtLeast(0.0)
                val method = if (native != null) MINI else PERSONAL
                sources[t] = if (adjusted) "$method · ajustado" else method
            }
            for (i in steps.indices) add(steps[i], model?.get(i))
            val end = ((last.remaining - 1) / STEP).toInt()
            // One independent cumulative estimate per observable five-minute lead.
            // Do not synthesize intermediate points across unsupported periods.
            for (h in 1..end) if (h !in steps) add(h, null)
        }
        val source = when {
            future.isEmpty() -> "Última leitura"
            sources.values.none { it.startsWith(MINI) } -> PERSONAL
            sources.values.none { it.startsWith(PERSONAL) } -> MINI
            else -> "$MINI + histórico pessoal"
        }
        return Result(last.at, last.reset, left, stale, source, history, future, gaps,
            usual, support, sources, linear).also { result ->
            result.cycleStart = last.cycleStart
            result.continuousSteps = last.run
            result.priorCount = cycles.size
            val slots = BooleanArray(336)
            for (i in rows.lastIndex downTo 1) {
                val lag = last.bucket - rows[i].bucket
                if (lag >= slots.size) break
                slots[lag.toInt()] = rows[i].run > 0
            }
            result.contexts = slots
        }
    }

    private fun chronos(rows: List<Reading>, infer: (FloatArray) -> Array<FloatArray>): List<DoubleArray>? {
        val x = FloatArray(336) { Float.NaN }
        var observed = 0
        for (i in rows.lastIndex downTo 1) {
            val r = rows[i]
            val lag = rows.last().bucket - r.bucket
            if (lag >= x.size) break
            if (r.run == 0) continue
            x[x.lastIndex - lag.toInt()] = (r.used - rows[i - 1].used).toFloat()
            observed++
        }
        if (observed < 96) return null // last.run already guarantees the six most recent
        return try {
            val raw = infer(x)
            if (raw.size != steps.size) return null
            raw.map { q ->
                if (q.size != 3 || !(q[0] >= 0 && q[0] <= q[1] && q[1] <= q[2] && q[2].isFinite())) return null
                DoubleArray(3) { q[it].toDouble() }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    // One contiguous block per renewal. Choose non-overlapping windows
    // before looking at the values, including when the provider moved a reset.
    private fun priorCycles(rows: List<Reading>, reset: Long): List<IntRange> {
        val cycles = mutableListOf<IntRange>()
        var cutoff = reset - WINDOW
        // A UTC bucket straddling the boundary can be overwritten by a
        // current-cycle reading. Do not depend on it for the frozen sample.
        var i = rows.indexOfLast { it.bucket < cutoff / STEP }
        while (i >= 0) {
            val renewal = rows[i].reset
            // A shortened suffix no longer represents the original phases.
            // Keep the intact prefix; never count the same nominal window twice.
            while (i >= 0 && rows[i].reset == renewal && rows[i].cycleStart > renewal - WINDOW) i--
            val end = i
            while (i >= 0 && rows[i].reset == renewal) i--
            if (end == i || renewal > cutoff) continue
            // Freeze the retention edge too: use only windows still retained
            // on the last second of the current cycle.
            if (renewal - WINDOW < reset - 70 * DAY) continue
            cycles.add(i + 1..end)
            cutoff = renewal - WINDOW
        }
        return cycles
    }

    private class Local(at: Long, zone: ZoneId) {
        private val time = Instant.ofEpochSecond(at).atZone(zone)
        private val weekend = time.dayOfWeek.value >= 6
        private val second = time.toLocalTime().toSecondOfDay()

        fun weight(other: Local, age: Long): Double {
            if (weekend != other.weekend) return 0.0
            val diff = abs(second - other.second)
            val clock = minOf(diff, 86_400 - diff)
            if (clock > 4 * 3600) return 0.0
            return exp(-ln(2.0) * (age / (14.0 * DAY) + clock / 7200.0))
        }
    }

    private class Point(val value: Double, val weight: Double)

    private fun quantiles(points: MutableList<Point>, levels: DoubleArray): DoubleArray? {
        if (points.size < 5) return null
        val total = points.sumOf { it.weight }
        val effective = total * total / points.sumOf { it.weight * it.weight }
        if (effective < 4.0) return null
        points.sortBy { it.value }
        val out = DoubleArray(levels.size)
        var k = 0
        var mass = 0.0
        for (p in points) {
            mass += p.weight
            while (k < levels.size && mass >= total * levels[k]) out[k++] = p.value
        }
        return out
    }

    // A separate cross-section per phase, NOT a projection from today's
    // balance. No complete-window requirement, no filling or joining gaps.
    private fun habitual(
        rows: List<Reading>, cycles: List<IntRange>, start: Long, zone: ZoneId,
        usual: NavigableMap<Long, Double>
    ): Int {
        if (cycles.size < 5) return 0
        val phases = Array((WINDOW / STEP).toInt()) { mutableListOf<Point>() }
        val clocks = Array(phases.size) { Local(start + it * STEP, zone) }
        for (cycle in cycles) {
            val prior = rows[cycle.first].reset - WINDOW
            var previousPhase = -1
            for (i in cycle.reversed()) {
                val r = rows[i]
                val phase = ((r.at - prior) / STEP).toInt()
                if (phase == previousPhase) continue // newest observation in this phase
                previousPhase = phase
                val w = clocks[phase].weight(Local(r.at, zone), start - prior)
                if (w > 0) phases[phase].add(Point(100 - r.used, w))
            }
        }
        var support = Int.MAX_VALUE
        for ((phase, points) in phases.withIndex()) {
            if (start + phase * STEP >= rows.last().reset) break
            val median = quantiles(points, doubleArrayOf(.5)) ?: continue
            usual[start + phase * STEP] = median[0]
            support = minOf(support, points.size)
        }
        return if (usual.isEmpty()) 0 else support
    }

    // Two ordered quarter hours distinguish acceleration from deceleration.
    // Compare the latest quarter to the peak rolling quarter over at most
    // one hour of the current unbroken run, not to unobserved wall time.
    private class Rhythm(rows: List<Reading>, i: Int) {
        private fun pace(rows: List<Reading>, end: Int) = ln1p(rows[end].used - rows[end - 3].used)
        private val before = pace(rows, i - 3)
        private val latest = pace(rows, i)
        private val offPeak = (i - minOf(12, rows[i].run) + 3..i).maxOf { pace(rows, it) } - latest

        fun similarity(other: Rhythm): Double {
            val distance = abs(before - other.before) + abs(latest - other.latest) + abs(offPeak - other.offPeak)
            return if (distance > 3.0) 0.0 else exp(-distance)
        }
    }

    private fun personal(
        rows: List<Reading>, cycles: List<IntRange>, h: Int, zone: ZoneId, recent: Rhythm
    ): DoubleArray? {
        if (cycles.size < 5) return null
        val last = rows.last()
        val local = Local(last.at, zone)
        // Match elapsed phase from the new baseline, not time already spent
        // before an early boundary. The actual deadline still caps the horizon.
        val phaseRemaining = WINDOW - (last.at - last.cycleStart)
        val paths = mutableListOf<Point>()
        for (cycle in cycles) {
            // Freeze the latest eligible origin BEFORE inspecting the outcome.
            // A gap cannot move it back. At reset itself only an earlier
            // phase can have an endpoint still within the historical cycle.
            val i = cycle.lastOrNull { rows[it].remaining >= phaseRemaining && rows[it].remaining > h * STEP }
                ?: continue
            val origin = rows[i]
            if (origin.remaining - phaseRemaining > STEP || i + h > cycle.last) continue
            val target = rows[i + h]
            if (target.run < RECENT + h) continue
            val w = local.weight(Local(origin.at, zone), last.at - origin.at)
            if (w == 0.0) continue
            val weight = w * recent.similarity(Rhythm(rows, i))
            if (weight > 0.0) paths.add(Point(target.used - origin.used, weight))
        }
        return quantiles(paths, doubleArrayOf(.1, .5, .9))
    }
}
