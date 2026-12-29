package br.com.tchello.pace

/** Optimistic observation times, not forecast values. Assumes uninterrupted five-minute
 * collection and a usable model. Only actual timestamped forecasts count as active. */
internal object ForecastReadiness {
    private const val H = Pace.HOUR
    private const val D = Pace.DAY
    private const val STEP = 300L
    data class Slot(val label: String, val time: Long?, val reason: String)
    data class Window(val title: String, val active: List<String>, val origin: String,
                      val pending: List<Slot>, val history: List<Pair<String, String>>)

    private fun stopped(title: String, message: String) =
        Window(title, emptyList(), message, emptyList(), emptyList())

    // Preserve the moving 336-step window: a newly observed step can displace a valid one.
    internal fun firstReady(valid: BooleanArray, run: Int): Int {
        var seen = valid.count { it }
        for (i in 0..96) {
            if (seen >= 96 && run + i >= 6) return i
            if (!valid[valid.lastIndex - i]) seen++
        }
        return 96
    }

    private fun minimum(count: Int) = "$count (mínimo: 96)"

    fun short(f: FiveHour.Result, now: Long, mini: Boolean): Window {
        val title = "Janela de 5 h"
        if (now !in f.at until f.reset || f.stale || now - f.at > 900) return stopped(title, "Leitura desatualizada")
        if (f.left <= 0) return stopped(title, "Saldo esgotado")
        val active = mutableListOf<String>()
        val waiting = mutableListOf<Slot>()
        val slots = f.contexts
        val steps = if (mini && slots.size == 336) firstReady(slots, f.continuousSteps) else null
        val begins = steps?.takeIf { it > 0 }?.let { maxOf(now, f.at + it * STEP) }
        for ((h, label) in listOf(6 to "30 min", 24 to "2 h", 48 to "4 h")) {
            val target = f.at + h * STEP
            when {
                target > f.reset -> waiting.add(Slot(label, null, "Fora desta janela"))
                f.future.containsKey(target) -> active.add(label)
                begins != null && begins + h * STEP > f.reset -> waiting.add(Slot(label, null, "Próxima janela"))
                else -> waiting.add(Slot(label, begins, when {
                    steps == 0 -> "Sem resultado"
                    begins != null -> "Chronos-3 Mini"
                    else -> "Histórico pessoal"
                }))
            }
        }
        val personal = f.sources.any { (t, source) -> t > now && !source.startsWith("Chronos-3 Mini") }
        if (personal) active.add("A cada 5 min")
        else waiting.add(Slot("A cada 5 min", null, if (f.priorCount < 5) "Faltam ciclos" else "Sem ciclo semelhante"))
        val history = mutableListOf("Intervalos seguidos de 5 min" to "${minOf(6, f.continuousSteps)} de 6",
            "Ciclos anteriores" to f.priorCount.toString())
        if (mini) history.add("Intervalos de 5 min" to minimum(slots.count { it }))
        return Window(title, active, if (active.isEmpty()) "Aguardando dados" else f.source, waiting, history)
    }

    /** Check a historical portion only. Everything after the last observation is a
     * coverage assumption. No fabricated readings are inserted into the time series. */
    private class Coverage(val p: Pace) {
        private val first = p.used.firstKey()
        fun covers(start: Long, end: Long): Boolean {
            if (start >= p.t) return true
            if (start < first) return false
            if (end >= p.t) return start >= p.begin
            return p.span(start, end).isFinite()
        }
        fun days(start: Long, duration: Long, cut: Long, recent: Boolean): Int {
            var n = 0
            val lookback = if (recent && covers(cut - 6 * H, cut)) 6 * H else 0L
            val earliest = maxOf(first, cut - 90 * D)
            for (t in start - D downTo earliest step D) {
                if (t + duration > cut) continue
                if (covers(t - lookback, t + duration) && ++n >= 5) break
            }
            return n
        }
        // A block that has already ended cannot acquire consumption in the future.
        fun initial(t: Long): Long {
            if (p.reset - t < 900) return 0
            for (hours in intArrayOf(6, 3, 1)) {
                val duration = hours * H
                val earliest = maxOf(p.begin, t - D)
                var positive = 0
                for (n in 1..8) {
                    val from = t - n * duration
                    if (from < earliest) break
                    val end = from + duration
                    if (end > p.t || p.span(from, end) > 0) positive++
                    if (n >= 3 && positive >= 2) return minOf(p.reset, t + duration)
                }
            }
            return 0
        }
        fun miniStarts(): LongArray {
            // Different offsets from the hour can yield different valid intervals at gaps.
            return LongArray(12) { phase ->
                val t = p.t + phase * STEP
                val valid = BooleanArray(336) { i -> covers(t - (i + 1) * H, t - i * H) }
                val run = valid.indexOfFirst { !it }.let { if (it < 0) valid.size else it }
                t + firstReady(valid, run) * H
            }
        }
        // After the last direct anchor, each additional day must be independently supported.
        fun reaches(t: Long, anchor: Long, target: Long): Boolean {
            var at = anchor
            while (at < target) {
                val end = minOf(p.reset, at + D)
                if (days(at, end - at, t, at == t) < 5) return false
                at = end
            }
            return true
        }
    }

    fun weekly(p: Pace, projection: Projection?, now: Long, mini: Boolean, engine: String): Window {
        val title = "Semana"
        if (p.t <= 0 || p.used.isEmpty()) return stopped(title, "Sem leitura")
        if (now < p.t || now - p.t > 900 || now >= p.reset) return stopped(title,"Leitura desatualizada")
        if (p.left <= 0) return stopped(title, "Saldo esgotado")
        if (p.reset - p.t > Pace.WEEK) return stopped(title,"Renovação não confirmada")
        val coverage = Coverage(p)
        val future = projection?.future.orEmpty()
        val active = mutableListOf<String>()
        val pending = mutableListOf<Slot>()
        val missing = mutableListOf<Int>()
        val early = projection == null || projection.provisional || future.isEmpty()
        val leads = if (projection?.hourly == true) Projection.scoredHours() else intArrayOf(1, 3, 6, 24, 48, 72, 96)
        for (h in leads) {
            val target = p.t + h * H
            if (target > p.reset || (h < 6 && !early && projection?.hourly != true)) continue
            if (target in future) active.add("$h h") else missing.add(h)
        }
        if (p.reset in future) active.add("Até a renovação") else missing.add(0)
        val starts = if (mini && missing.isNotEmpty()) coverage.miniStarts() else LongArray(12) { Long.MAX_VALUE }
        fun miniAt(t: Long) = starts[((t - p.t) / STEP % 12).toInt()]
        val first = mutableMapOf<Int, Long>()
        val initial = mutableSetOf<Int>()
        // The eligibility of a duration may disappear as the remaining window shrinks.
        // Search forward on the acquisition grid instead of extrapolating a rate of use.
        for (t in p.t + STEP until p.reset step STEP) {
            if (missing.isEmpty()) break
            if (t < now) continue
            val remaining = p.reset - t
            val miniAt = miniAt(t)
            var anchor = t
            for (h in intArrayOf(48, 24, 6)) {
                if (h * H <= remaining && (t >= miniAt || coverage.days(t, h * H, t, true) >= 5)) {
                    anchor = t + h * H
                    break
                }
            }
            val earlyEnd = if (anchor == t && coverage.days(t, minOf(remaining, D), t, true) < 5)
                coverage.initial(t) else 0L
            val it = missing.iterator()
            while (it.hasNext()) {
                val h = it.next()
                val target = if (h == 0) p.reset else t + h * H
                if (target > p.reset) continue
                val short = target <= earlyEnd
                val fits = when {
                    (h == 0 || h >= 6) && t >= miniAt -> true
                    short -> true
                    h in 1..3 -> false
                    target == anchor -> true
                    target < anchor -> t >= miniAt || coverage.days(t, h * H, t, true) >= 5
                    else -> coverage.reaches(t, anchor, target)
                }
                if (fits) {
                    if (short && (h in 1..3 || t < miniAt)) initial.add(h)
                    first[h] = t
                    it.remove()
                }
            }
        }
        for (h in (first.keys + missing).sortedBy { if (it == 0) 169 else it }) {
            val label = if (h == 0) "Até a renovação" else "$h h"
            val reason = when {
                h in initial -> "Ritmo recente"
                first[h]?.let { it >= miniAt(it) } == true -> "Chronos-3 Mini"
                h == 0 || h > 48 -> "Dias semelhantes"
                else -> "Histórico pessoal"
            }
            pending.add(Slot(label, first[h], reason))
        }
        val valid = (0 until 336).count { p.span(p.t - (it + 1) * H, p.t - it * H).isFinite() }
        val history = mutableListOf<Pair<String,String>>()
        if (mini) {
            if (projection?.hourly == true) history.add("Previsões" to "Hora a hora")
            history.add("Horas com dados" to minimum(valid))
            history.add("Horas seguidas" to "${minOf(6L, (p.t - p.begin) / H)} de 6")
        }
        history.add("Dias comparáveis" to "${coverage.days(p.t, D, p.t, true)} de 5")
        val method = when {
            engine.contains("indisponível") && projection?.provisional == true -> "Ritmo recente · Mini indisponível"
            engine.contains("indisponível") -> engine
            projection?.provisional == true -> "Ritmo recente"
            active.isEmpty() -> "Aguardando dados"
            else -> engine
        }
        return Window(title, active, method, pending, history)
    }
}