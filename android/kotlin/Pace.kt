package br.com.tchello.pace

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.NavigableSet
import java.util.TreeMap
import java.util.TreeSet

/** Leituras em segundos Unix; as chaves de consumo horário são horas UTC. */
open class Pace {
    companion object {
        const val HOUR = 3600L
        const val DAY = 24 * HOUR
        const val WEEK = 7 * DAY
        const val MAX_GAP = 900

        // V2 supplies a Unix deadline, not a formatted countdown. Even an
        // unchanged balance cannot cross a different deadline. Returning to
        // full (even from 95%) or a large drop also needs a new baseline.
        // These are comparison boundaries, not proof of a credit or its cause.
        internal fun newCycle(previousReset: Long, renewal: Long, previous: Double, used: Double) =
            renewal != previousReset || (previous > 0 && used == 0.0) || previous - used > 5.0

        // Os gráficos compartilham o mesmo deslocamento durante todo o processo.
        // Os intervalos UTC só coincidem com horas locais inteiras nesses fusos.
        @JvmField val REPORT_OFFSET: ZoneOffset = ZoneId.systemDefault().rules
            .getOffset(Instant.now()).takeIf { it.totalSeconds % 3600 == 0 } ?: ZoneOffset.UTC

        private fun weekend(time: Long): Boolean {
            val day = Math.floorDiv(time + REPORT_OFFSET.totalSeconds, DAY)
            return Math.floorMod(day + 3, 7L) >= 5
        }
    }

    @JvmField val used = TreeMap<Long, Double>()
    @JvmField val hourly = TreeMap<Long, Double>()
    @JvmField val gaps: MutableSet<Long> = HashSet()
    private val calendarGaps = HashSet<Long>()
    // A timely full-to-empty renewal leaves no unobserved positive delta
    // between the two endpoints. Forecast spans still break at the reset.
    internal fun calendarCovered(h: Long) = h < t / HOUR && h !in calendarGaps && observed(h).isFinite()
    @JvmField val breaks: NavigableSet<Long> = TreeSet()
    @JvmField var t = 0L
    @JvmField var reset = 0L
    @JvmField var begin = 0L
    @JvmField var cycleStart = 0L
    @JvmField var left = 0.0
    private var previousUsed = 0.0
    private val deadlines = TreeMap<Long, Long>()
    internal fun deadline(at: Long) = deadlines.floorEntry(at)?.value
    // Only deadlines that fell between two samples. A floor lookup within
    // MAX_GAP can otherwise borrow the old balance after expiry.
    private val expiresAfter = HashMap<Long, Long>()

    internal fun sameSeries(other: Pace) = t == other.t && reset == other.reset &&
        cycleStart == other.cycleStart && used == other.used && breaks == other.breaks &&
        expiresAfter == other.expiresAfter && deadlines == other.deadlines

    open fun add(at: Long, u: Double, renewal: Long) {
        require(at > t && u.isFinite() && u >= 0 && u <= 100) {
            "Leitura inválida ou fora de ordem"
        }
        // A small correction, a gap and capped silence break a comparison
        // without erasing the beginning of the observed cycle.
        val changed = t == 0L || newCycle(reset, renewal, previousUsed, u)
        if (changed) {
            cycleStart = at
            deadlines[at] = renewal
        }
        if (t > 0L && reset > t && reset < at) expiresAfter[t] = reset
        if (changed || at - t > MAX_GAP || u < previousUsed || previousUsed >= 100 || renewal <= at) {
            val saturatedReset = t != 0L && previousUsed == 100.0 && u == 0.0 &&
                renewal != reset && renewal > at && reset > t && at - t <= 450
            if (!saturatedReset) {
                if (t != 0L) calendarGaps.add(t / HOUR)
                if (at % HOUR != 0L) calendarGaps.add(at / HOUR)
            }
            if (t != 0L) {
                breaks.add(at)
                gaps.add(t / HOUR) // cauda incompleta, mesmo após dias sem leitura
            }
            if (at % HOUR != 0L) gaps.add(at / HOUR)
            begin = at
        } else {
            // Cada delta entra uma vez, no fechamento (h, h+1], sem rateio à meia-noite.
            hourly.merge((at - 1) / HOUR, u - previousUsed) { sum, delta -> sum + delta }
        }
        previousUsed = u
        t = at
        reset = renewal
        left = 100 - u
        used[at] = u
    }

    open fun observed(h: Long): Double = hourly[h] ?: Double.NaN

    open fun sum(h: Long, n: Int): Double {
        if (n <= 0 || h > t / HOUR - n) return Double.NaN
        var total = 0.0
        for (j in 0 until n) {
            if (h + j in gaps) return Double.NaN
            total += observed(h + j)
            if (!total.isFinite()) return Double.NaN
        }
        return total
    }

    // Nunca escolher uma leitura posterior ao instante consultado. A grade do
    // Mini e os períodos comparáveis ficam alinhados ao minuto real da emissão.
    open fun span(from: Long, to: Long): Double {
        if (from >= to || to > t) return Double.NaN
        val a = used.floorEntry(from) ?: return Double.NaN
        val b = used.floorEntry(to) ?: return Double.NaN
        if (from - a.key > MAX_GAP || to - b.key > MAX_GAP || b.key <= a.key) return Double.NaN
        if (to > b.key && (b.value >= 100 || to >= (expiresAfter[b.key] ?: Long.MAX_VALUE))) return Double.NaN
        val cut = breaks.higher(a.key)
        if (cut != null && cut <= b.key) return Double.NaN
        return b.value - a.value
    }

    open fun context(): FloatArray? {
        if (left <= 0 || begin > t - 6 * HOUR) return null
        val x = FloatArray(336)
        var seen = 0
        for (i in x.indices) {
            val end = t - (x.lastIndex - i) * HOUR
            x[i] = span(end - HOUR, end).toFloat()
            if (x[i].isFinite()) seen++ else if (i >= x.size - 6) return null
        }
        return x.takeIf { seen >= 96 }
    }

    class Window(
        @JvmField val start: Long,
        @JvmField val initial: Double,
        @JvmField val total: Double,
        @JvmField val weight: Double
    )

    // Um candidato por dia local, com meia-vida de 14 dias. Favorecer dias do
    // mesmo tipo e, quando houver dados, uma carga recente semelhante.
    open fun windows(start: Long, duration: Long, cutoff: Long, recent: Boolean): MutableList<Window> {
        val days = ArrayList<Window>()
        if (duration <= 0 || cutoff > t || used.isEmpty()) return days
        val now = if (recent) span(cutoff - 6 * HOUR, cutoff) else Double.NaN
        val first = maxOf(cutoff - 90 * DAY, used.firstKey())
        for (a in start - DAY downTo first step DAY) {
            if (a + duration > cutoff) continue
            val total = span(a, a + duration)
            if (!total.isFinite()) continue
            var weight = Math.exp(-Math.log(2.0) * (cutoff - a) / (14 * DAY))
            if (weekend(start) != weekend(a)) weight *= 0.5
            if (now.isFinite()) {
                val before = span(a - 6 * HOUR, a)
                if (!before.isFinite()) continue
                weight *= Math.exp(-Math.abs(Math.log1p(before) - Math.log1p(now)))
            }
            val initial = used.floorEntry(a)?.value ?: continue
            days.add(Window(a, initial, total, weight))
        }
        return days
    }

    // Blocos disjuntos até a emissão, restritos ao último trecho contínuo.
    open fun recentBlocks(duration: Long): MutableList<Window> {
        val blocks = ArrayList<Window>()
        if (duration <= 0 || t - begin < 3 * duration) return blocks
        val first = maxOf(begin, t - DAY)
        for (a in t - duration downTo first step duration) {
            if (blocks.size >= 8) break
            val total = span(a, a + duration)
            if (!total.isFinite()) break
            val initial = used.floorEntry(a)?.value ?: break
            blocks.add(Window(a, initial, total, 1.0))
        }
        return blocks
    }

    open fun forecast(n: Int): DoubleArray? {
        if (n !in 1..168 || left <= 0) return null
        return forecastDuration(n * HOUR)
    }

    internal fun forecastDuration(seconds: Long): DoubleArray? {
        if (seconds !in 1..WEEK || left <= 0) return null
        val days = windows(t, seconds, t, true)
        if (days.size < 5) return null
        days.sortBy { it.total }
        val weight = days.sumOf { it.weight }
        val q = doubleArrayOf(0.1, 0.5, 0.9)
        var i = 0
        var cumulative = 0.0
        for (day in days) {
            cumulative += day.weight
            while (i < q.size && cumulative >= weight * q[i]) q[i++] = day.total
        }
        return q
    }
}
