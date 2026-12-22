package br.com.tchello.pace

import java.util.NavigableMap
import java.util.Random
import java.util.TreeMap

/** Demanda acumulada em p.p., sem limitar ao saldo: o excesso indica risco. */
class Projection private constructor(p: Pace) {
    @JvmField val usual: NavigableMap<Long, Double> = TreeMap()
    @JvmField val future: NavigableMap<Long, DoubleArray> = TreeMap()
    // Proveniência dos marcos efetivamente alcançados na análise semanal.
    @JvmField val sources: NavigableMap<Long, String> = TreeMap()
    @JvmField var basis = "Sem histórico suficiente"
    @JvmField var provisional = false
    @JvmField var usualProvisional = false
    @JvmField var provisionalSource: String? = null
    @JvmField var riskAt = 0L
    @JvmField var centralAt = 0L
    @JvmField var earlyShape = false
    @JvmField var hourly = false
    val raw = mutableMapOf<Int, DoubleArray>()
    val calibration = mutableMapOf<Int, WeeklyBands.Rule>()
    @JvmField var initialBlend = false
    @JvmField val candidates = mutableMapOf<Int, WeeklyBlend.Candidates>()
    @JvmField val weights = mutableMapOf<Int, WeeklyBlend.Weight>()
    private val origin = p.t

    companion object {
        const val PERSONAL = "personal-v2"
        const val MINI = "chronos-3-mini@271f12a8b6142934"
        const val PROJECTED = "projection-v2"
        const val DENSE_ROWS = 7 + 168
        private val HOURS = intArrayOf(6, 24, 48)
        fun scoredHours() = intArrayOf(1, 3, 6, 12, 24, 48, 72, 96)
        @JvmStatic fun horizons() = HOURS + intArrayOf(72, 96)

        fun combine(hours: Int, personal: DoubleArray?, mini: FloatArray?, pred: Array<DoubleArray?>, j: Int): String {
            val history = personal?.takeIf(::valid)
            val model = mini?.takeIf { hours in horizons() && it.size == 3 }
                ?.let { row -> DoubleArray(3) { row[it].toDouble() } }?.takeIf(::valid)
            pred[j] = when {
                model == null -> history
                history == null -> model
                else -> DoubleArray(3) { (history[it] + model[it]) / 2 }
            }
            return when {
                model == null -> PERSONAL
                history == null -> MINI
                else -> "$PERSONAL+$MINI"
            }
        }

        fun issuedSource(source: String, raw: DoubleArray?, shown: DoubleArray?): String = when {
            raw == null -> "$PROJECTED:dias-semelhantes"
            raw.contentEquals(shown) -> source
            else -> "$source+$PROJECTED:monotone"
        }

        @JvmStatic fun weekly(p: Pace, outputs: Array<out FloatArray?>?, pred: Array<DoubleArray?>): Projection =
            weekly(p, outputs, pred, emptyMap())

        private fun quantiles(row: FloatArray?): DoubleArray? = row?.takeIf { it.size == 3 }
            ?.let { DoubleArray(3) { i -> it[i].toDouble() } }?.takeIf(::valid)

        private fun remaining(rows: Array<out FloatArray?>, seconds: Long): DoubleArray? {
            val high = quantiles(rows[5]) ?: return null
            val part = seconds % Pace.HOUR
            if (part == 0L) return high
            val low = if (seconds < Pace.HOUR) DoubleArray(3) else quantiles(rows[6]) ?: return null
            return DoubleArray(3) { low[it] + maxOf(0.0, high[it] - low[it]) * part / Pace.HOUR }
        }

        @JvmStatic @JvmOverloads fun weekly(p: Pace, outputs: Array<out FloatArray?>?, pred: Array<DoubleArray?>,
                              learned: Map<Int, WeeklyBlend.Weight>,
                              rules: Map<Int, WeeklyBands.Rule> = emptyMap()): Projection {
            pred.fill(null)
            val f = Projection(p)
            val points = TreeMap<Long, DoubleArray>()
            val routes = TreeMap<Long, String>()
            val dense = outputs?.takeIf { it.size == DENSE_ROWS && it.all { row -> quantiles(row) != null } }
            val direct = dense ?: outputs?.takeIf { it.size == 7 }
            f.hourly = dense != null
            // Legacy callers supply only three rows. Never interpret a stray fourth row as 72 h.
            val fixed = if (direct != null) horizons() else HOURS
            val seconds = p.reset - p.t
            if (p.t > 0 && seconds in 1..Pace.WEEK && p.left > 0) {
                // For long leads without five intact multi-day windows, the historical
                // comparator can still use independent days. Never seed it with Mini.
                val days by lazy { Projection(p).apply { extend(p, p.t, DoubleArray(3), false) } }
                val initialDays by lazy { p.windows(p.t, Pace.DAY, p.t, false).take(4) }
                fun anchor(h: Int, duration: Long, model: DoubleArray?, index: Int) {
                    val at = p.t + duration
                    val history = if (h == 0) p.forecastDuration(duration) else p.forecast(h)?.takeIf(::valid)
                    val personal = history ?: if (duration > 48 * Pace.HOUR && model != null) days.future[at] else null
                    if (model == null && personal == null) return
                    val source = if (history == null) "$PROJECTED:dias-semelhantes" else PERSONAL
                    val q = when {
                        model == null -> {
                            routes[at] = source
                            requireNotNull(personal)
                        }
                        personal == null -> {
                            // With too few comparable windows to estimate tails, use a
                            // weak daily prior for the centre only. Keep Mini's full range.
                            val prior = if (dense == null) null else dailyMedian(p, initialDays, duration)
                            if (prior == null) {
                                routes[at] = MINI
                                model
                            } else {
                                routes[at] = "$MINI+$PERSONAL:initial"
                                f.initialBlend = true
                                val center = .75 * model[1] + .25 * prior
                                doubleArrayOf(minOf(model[0], center), center, maxOf(model[2], center))
                            }
                        }
                        else -> {
                            routes[at] = "$source+$MINI"
                            val weight = learned[h] ?: WeeklyBlend.Weight(0, 0.0, 0.0)
                            if (h == 0 || h in scoredHours()) {
                                f.candidates[h] = WeeklyBlend.Candidates(personal[1], model[1])
                                f.weights[h] = weight
                            }
                            val share = weight.mini
                            DoubleArray(3) { personal[it] * (1 - share) + model[it] * share }
                        }
                    }
                    points[at] = q
                    if (index in pred.indices) pred[index] = q
                }
                if (dense != null) {
                    for (h in 1..(seconds / Pace.HOUR).toInt()) {
                        anchor(h, h * Pace.HOUR, quantiles(dense[6 + h]), horizons().indexOf(h))
                    }
                } else for ((i, h) in fixed.withIndex()) {
                    val duration = h * Pace.HOUR
                    if (duration <= seconds) anchor(h, duration, quantiles(outputs?.getOrNull(i)), i)
                }
                if (direct != null && p.reset !in points) anchor(0, seconds, remaining(direct, seconds), 5)
            }
            val adjusted = if (dense == null) points else monotone(points)
            if (dense != null && adjusted.isNotEmpty()) {
                for (h in scoredHours()) {
                    val at = p.t + h * Pace.HOUR
                    if (at >= p.reset) continue
                    f.raw[h] = adjusted.getValue(at).clone()
                    rules[h]?.let { f.calibration[h] = it }
                }
                f.calibrate(adjusted, routes)
            }
            f.project(p, adjusted, direct != null)
            if (f.future.isEmpty()) return f
            val anchors = TreeMap<Long, String>()
            for ((at, raw) in points) anchors[at] = issuedSource(routes.getValue(at), raw, f.future.getValue(at))
            if (dense != null) {
                f.sources.putAll(anchors)
                return f
            }
            val checks = if (f.provisional) intArrayOf(1, 3, 6) else horizons()
            for (at in checks.map { p.t + it * Pace.HOUR } + f.future.lastKey()) {
                if (at !in f.future) continue
                f.sources[at] = f.provisionalSource ?: anchors[at] ?: run {
                    // Entre âncoras o perfil pessoal chega à próxima; após a
                    // última, as trajetórias partem da distribuição já exibida.
                    val anchor = anchors.ceilingEntry(at) ?: anchors.floorEntry(at)
                    val prefix = anchor?.let { "${it.value}+" }.orEmpty()
                    prefix + "$PROJECTED:dias-semelhantes"
                }
            }
            return f
        }

        private fun dailyMedian(p: Pace, days: List<Pace.Window>, duration: Long): Double? {
            if (days.size < 2 || days.count { it.total > 0 } < 2) return null
            val full = duration / Pace.DAY
            val part = duration % Pace.DAY
            val totals = DoubleArray(days.size) { i ->
                val day = days[i]
                val partial = (p.used.floorEntry(day.start + part)?.value ?: return null) - day.initial
                full * day.total + partial
            }
            totals.sort()
            return median(totals)
        }

        // Pool adjacent violations independently in each ordered quantile.
        // One high estimate should not set a permanent floor for every later lead.
        private fun monotone(points: TreeMap<Long, DoubleArray>): TreeMap<Long, DoubleArray> {
            val rows = points.values.map { it.clone() }
            val sums = DoubleArray(rows.size)
            val counts = IntArray(rows.size)
            for (q in 0..2) {
                var top = -1
                for (row in rows) {
                    sums[++top] = row[q]
                    counts[top] = 1
                    while (top > 0 && sums[top-1] / counts[top-1] > sums[top] / counts[top]) {
                        sums[top-1] += sums[top]
                        counts[top-1] += counts[top]
                        top--
                    }
                }
                var i = 0
                for (block in 0..top) repeat(counts[block]) { rows[i++][q] = sums[block] / counts[block] }
            }
            val result = TreeMap<Long, DoubleArray>()
            points.keys.forEachIndexed { i, at -> result[at] = rows[i] }
            return result
        }

        private const val PATHS = 201
        private const val STEP = Pace.HOUR / 4

        @JvmStatic
        fun make(p: Pace, pred: Array<out DoubleArray?>?): Projection =
            Projection(p).apply {
                val points = TreeMap<Long, DoubleArray>()
                for (i in HOURS.indices) pred?.getOrNull(i)?.takeIf(::valid)?.let {
                    points[p.t + HOURS[i] * Pace.HOUR] = it
                }
                project(p, points)
            }

        private fun valid(q: DoubleArray): Boolean = q.size == 3 && q[0] >= 0 &&
            q[0] <= q[1] && q[1] <= q[2] && q[2].isFinite()

        private fun traces(p: Pace, days: List<Pace.Window>, duration: Long): Array<Trace> =
            Array(days.size) { Trace(p, days[it], duration) }

        private fun median(sorted: DoubleArray): Double =
            (sorted[sorted.size / 2] + sorted[sorted.lastIndex / 2]) / 2

        // Uma rajada isolada não seleciona a própria previsão. Só restringir a
        // mediana a inícios semelhantes se o ritmo durou duas horas seguidas.
        private fun similarStarts(p: Pace, blocks: List<Pace.Window>): BooleanArray {
            val similar = BooleanArray(blocks.size)
            val now = p.span(p.t - Pace.HOUR, p.t)
            val prior = p.span(p.t - 2 * Pace.HOUR, p.t - Pace.HOUR)
            if (!(now > 0 && prior >= now / 2 && prior <= now * 2)) return similar
            for (i in blocks.indices) {
                val a = blocks[i].start
                val first = p.span(a, a + Pace.HOUR)
                similar[i] = first >= now / 2 && first <= now * 2
            }
            return similar
        }
    }

    private fun calibrate(points: TreeMap<Long, DoubleArray>, routes: TreeMap<Long, String>) {
        if (calibration.values.none { it.active }) return
        val adjustments = TreeMap<Long, DoubleArray>()
        adjustments[origin] = DoubleArray(3)
        adjustments[points.lastKey()] = DoubleArray(3)
        for ((h, q) in raw) {
            val next = calibration[h]?.apply(q) ?: q
            adjustments[origin + h * Pace.HOUR] = DoubleArray(3) { next[it] - q[it] }
        }
        // Taper to zero at the next unsupported lead. Never project a short
        // correction through the tail or beyond the last scored horizon.
        val last = origin + scoredHours().last() * Pace.HOUR
        for ((at, q) in points) {
            if (at > last) break
            val a = adjustments.floorEntry(at) ?: continue
            val b = adjustments.ceilingEntry(at) ?: continue
            val part = if (a.key == b.key) 0.0 else (at-a.key).toDouble() / (b.key-a.key)
            val corrected = DoubleArray(3) { maxOf(0.0, q[it] + a.value[it]*(1-part) + b.value[it]*part) }
            corrected[0] = minOf(corrected[0], corrected[1])
            corrected[2] = maxOf(corrected[2], corrected[1])
            if (!corrected.contentEquals(q)) {
                routes[at] = routes.getValue(at) + ":calibrated"
                points[at] = corrected
            }
        }
        // Do not let pooling spread a correction across an untouched checkpoint.
        // Clamp each run to its fixed neighbours before fitting its interior.
        val fixed = adjustments.filterValues { v -> v.all { it == 0.0 } }.keys.toSortedSet()
        for ((a, b) in fixed.zipWithNext()) {
            val low = points[a] ?: DoubleArray(3)
            val high = points.getValue(b)
            for (q in points.subMap(a, false, b, false).values) {
                for (i in q.indices) q[i] = q[i].coerceIn(low[i], high[i])
            }
        }
        points.putAll(monotone(points))
    }

    private fun project(p: Pace, points: TreeMap<Long, DoubleArray>, direct: Boolean = false) {
        if (origin == 0L) return
        if (p.reset <= origin || p.reset - origin > Pace.WEEK) {
            basis = "Renovação não confirmada"
            return
        }
        // Congelar a referência antes do ciclo que ela vai ajudar a comparar.
        if (p.cycleStart > 0 && origin - p.cycleStart <= Pace.WEEK) {
            extend(p, p.cycleStart, DoubleArray(3), reference = true)
        }
        if (p.left <= 0) {
            riskAt = origin
            basis = "Sem saldo na última leitura"
            return
        }
        if (usual.isEmpty()) earlyHabit(p)
        var start = origin
        var base = DoubleArray(3)
        for ((end, q) in points) {
            if (end > p.reset) break
            // Horizontes independentes podem divergir. Manter a âncora mais
            // próxima e não permitir que o consumo acumulado diminua.
            val target = DoubleArray(3) { maxOf(base[it], q[it]) }
            connect(p, start, end, base, target, direct)
            base = target
            start = end
        }
        if (start < p.reset) extend(p, start, base, reference = false)
        if (future.isEmpty()) {
            earlyForecast(p)
        } else {
            basis = when {
                p.reset !in future -> "Histórico insuficiente até a renovação"
                start == origin && origin - p.begin < 6 * Pace.HOUR -> "Horários semelhantes · ritmo recente incompleto"
                start == origin -> "Dias semelhantes · faixa experimental"
                start < p.reset -> "Após ${(start - origin) / Pace.HOUR} h, dias semelhantes · faixa experimental"
                else -> "Faixa experimental"
            }
        }
        riskAt = crossing(p.left, 2)
        centralAt = crossing(p.left, 1)
    }

    // Entre totais conhecidos, seguir a fração da demanda histórica ponderada
    // até cada horário. Sem perfil, manter apenas o ponto com suporte.
    private fun connect(p: Pace, a: Long, b: Long, low: DoubleArray, high: DoubleArray, direct: Boolean) {
        val days = p.windows(a, b - a, origin, a == origin)
        val total = days.sumOf { it.weight * it.total }
        if (days.size >= 5 && total > 0) {
            val traces = traces(p, days, b - a)
            for (at in a + STEP until b step STEP) {
                val part = traces.sumOf { it.day.weight * it.at(at - a) }
                val fraction = minOf(1.0, part / total)
                future[at] = DoubleArray(3) { low[it] + fraction * (high[it] - low[it]) }
            }
        } else if (direct && b - a <= Pace.DAY) {
            // Early profile: estimate timing only, never a new total. Count each
            // active day once, so one large job cannot dictate the whole shape.
            val active = days.filter { it.total > 0 }
            if (active.size >= 2 && b - a > STEP) {
                earlyShape = true
                val profiles = traces(p, active, b - a)
                for (at in a + STEP until b step STEP) {
                    val elapsed = at - a
                    val observed = profiles.sumOf { (it.at(elapsed) / it.day.total).coerceIn(0.0, 1.0) }
                    // One uniform pseudo-day softens the effect of isolated bursts.
                    val fraction = (observed + elapsed.toDouble() / (b - a)) / (active.size + 1)
                    future[at] = DoubleArray(3) { low[it] + fraction * (high[it] - low[it]) }
                }
            }
        }
        // Hourly anchors are observed model outputs, not fabricated historical
        // samples. Where the clock profile is absent, interpolate only inside
        // this one hour; never count the quarters as independent predictions.
        if (hourly && b - a <= Pace.HOUR && a + STEP !in future) {
            for (at in a + STEP until b step STEP) {
                val fraction = (at - a).toDouble() / (b - a)
                future[at] = DoubleArray(3) { low[it] + fraction * (high[it] - low[it]) }
            }
        }
        future[b] = high
    }

    // Uma passagem por janela validada. Não antecipar leituras nem repartir
    // linearmente um delta horário ao avançar até uma fração da hora.
    private class Trace(p: Pace, val day: Pace.Window, duration: Long) {
        private val readings = p.used.subMap(day.start, false, day.start + duration, true).entries.iterator()
        private var next = if (readings.hasNext()) readings.next() else null
        private var value = 0.0

        fun at(elapsed: Long): Double {
            while (true) {
                val reading = next ?: break
                if (reading.key > day.start + elapsed) break
                value = reading.value - day.initial
                next = if (readings.hasNext()) readings.next() else null
            }
            return value
        }
    }

    // Sem referência anterior ao ciclo, comparar a partir do saldo medido.
    // Exigir exemplos completos de 24 h mesmo que a renovação venha antes.
    private fun earlyHabit(p: Pace) {
        val days = p.windows(origin, Pace.DAY, origin, false)
        if (days.size < 2) return
        val traces = traces(p, days, Pace.DAY)
        val values = DoubleArray(traces.size)
        usualProvisional = true
        usual[origin] = p.left
        val end = minOf(origin + Pace.DAY, p.reset)
        var at = origin
        while (at < end) {
            at = minOf(end, at + Pace.HOUR)
            for (i in traces.indices) values[i] = traces[i].at(at - origin)
            values.sort()
            usual[at] = maxOf(0.0, p.left - median(values))
        }
    }

    // Início sem histórico: repetir trajetórias observadas, sem extrapolar
    // uma taxa curta até a renovação. Com até oito trajetórias, os extremos
    // são P10/P90 empíricos; coincidência não implica faixa calibrada.
    private fun earlyForecast(p: Pace) {
        if (p.reset - origin < STEP) return
        for (hours in intArrayOf(6, 3, 1)) {
            val duration = hours * Pace.HOUR
            val blocks = p.recentBlocks(duration)
            if (blocks.size < 3 || blocks.count { it.total > 0 } < 2) continue
            // Períodos no mesmo horário só refinam um horizonte já sustentado.
            val recent = blocks.size
            for (day in p.windows(origin, duration, origin, false)) {
                if (blocks.size >= 8 || blocks.size == recent + 3) break
                if (day.start + duration > blocks[recent - 1].start) continue
                blocks.add(day)
            }
            val similar = similarStarts(p, blocks)
            val matched = DoubleArray(similar.count { it })
            val traces = traces(p, blocks, duration)
            val values = DoubleArray(traces.size)
            val end = minOf(origin + duration, p.reset)
            var at = origin
            while (at < end) {
                at = minOf(end, at + STEP)
                var m = 0
                for (i in traces.indices) {
                    values[i] = traces[i].at(at - origin)
                    if (similar[i]) matched[m++] = values[i]
                }
                values.sort()
                matched.sort()
                val center = median(if (matched.size >= 2) matched else values)
                future[at] = doubleArrayOf(values.first(), center, values.last())
            }
            provisional = true
            provisionalSource = "projection-v210:recent-${hours}h"
            basis = "Provisória · ${blocks.size} períodos de $hours h"
            return
        }
    }

    // Repetir blocos diários inteiros. Estratificar cada sorteio, permutar
    // entre dias e calcular quantis dos totais de trajetórias, não das horas.
    private fun extend(p: Pace, start: Long, base: DoubleArray, reference: Boolean) {
        val cutoff = if (reference) p.cycleStart else origin
        // A troca pode ter ocorrido entre leituras. Congelar a referência no
        // primeiro saldo medido, nunca em um crédito presumido de 100%.
        val referenceBalance = if (reference) 100.0 - p.used.getValue(start) else 0.0
        val rng = Random(0L)
        val order = IntArray(PATHS) { it }
        val sample = DoubleArray(PATHS)
        val prior = DoubleArray(PATHS) { i ->
            // A distribuição inicial só tem três pontos. Não inventar caudas.
            val rank = ((i - 20) / 80.0).coerceIn(0.0, 2.0)
            val j = if (rank < 1) 0 else 1
            base[j] + (rank - j) * (base[j + 1] - base[j])
        }
        for (a in start until p.reset step Pace.DAY) {
            val end = minOf(p.reset, a + Pace.DAY)
            val days = p.windows(a, end - a, cutoff, !reference && a == origin)
            if (days.size < 5) return
            if (reference && a == start) usual[start] = referenceBalance
            val draw = IntArray(PATHS)
            val increments = DoubleArray(days.size)
            val weight = days.sumOf { it.weight }
            var k = 0
            var cumulative = days[0].weight
            for (i in draw.indices) {
                while (cumulative < weight * (i + 0.5) / PATHS) cumulative += days[++k].weight
                val swap = rng.nextInt(i + 1)
                draw[i] = draw[swap]
                draw[swap] = k
            }
            val traces = traces(p, days, end - a)
            val step = if (reference) Pace.HOUR else STEP
            var at = a
            while (at < end) {
                val next = minOf(end, a + ((at - a) / step + 1) * step)
                at = if (reference && at < origin && origin < next) origin else next
                for (i in traces.indices) increments[i] = traces[i].at(at - a)
                for (i in sample.indices) {
                    sample[i] = prior[i] + increments[draw[i]]
                    if (at == end) prior[i] = sample[i]
                }
                // Atualizar só a ordem dos índices para preservar a identidade
                // de cada trajetória do primeiro ao último bloco.
                for (i in 1 until PATHS) {
                    val path = order[i]
                    var j = i
                    while (j > 0 && sample[order[j - 1]] > sample[path]) {
                        order[j] = order[j - 1]
                        j--
                    }
                    order[j] = path
                }
                val center = sample[order[100]]
                if (reference) usual[at] = maxOf(0.0, referenceBalance - center)
                else future[at] = doubleArrayOf(sample[order[20]], center, sample[order[180]])
            }
        }
    }

    private fun crossing(balance: Double, quantile: Int): Long {
        // Primeiro cruzamento com suporte, sem interpolar pontos ausentes.
        for ((at, q) in future) if (q[quantile] >= balance) return at
        return 0L
    }
}