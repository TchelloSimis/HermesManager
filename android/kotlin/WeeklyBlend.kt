package br.com.tchello.pace

import kotlin.math.abs

/** Prospective paired comparisons only. Horizon zero means the last balance before reset. */
object WeeklyBlend {
    val version = "weekly-1:${Projection.PERSONAL}:${Projection.MINI}"
    data class Candidates(val personal: Double, val mini: Double)
    data class Row(val t: Long, val issued: Long, val horizon: Int, val reset: Long,
                   val used: Double, val pair: Candidates, val epoch: Long, val provider: String,
                   val model: String = version) {
        val due get() = if (horizon == 0) reset else t + horizon * Pace.HOUR
    }
    data class Weight(val count: Int, val personalMae: Double, val miniMae: Double) {
        // Inverse MAE with a one-point floor, four neutral pseudo-observations and a safety cap.
        val mini: Double get() = if (count < 3) 0.5 else {
            val share = (personalMae + 1) / (personalMae + miniMae + 2)
            (0.5 + (share - 0.5) * count / (count + 4.0)).coerceIn(0.15, 0.85)
        }
    }

    @JvmStatic fun weights(p: Pace, rows: List<Row>, epoch: Long, provider: String, now: Long): Map<Int, Weight> {
        if (epoch <= 0 || provider !in listOf("codex", "anthropic")) return emptyMap()
        val cutoff = minOf(now, p.t)
        val hours = Projection.scoredHours()
        val scores = mutableMapOf<Int, Weight>()
        val until = mutableMapOf<Int, Long>()
        for (row in rows.sortedBy { it.t }) {
            val h = row.horizon
            val t = row.t
            val due = row.due
            if (row.model != version || row.epoch != epoch || row.provider != provider ||
                h != 0 && h !in hours || t <= epoch || t < now - 90 * Pace.DAY ||
                t < (until[h] ?: 0L) || row.issued - t !in 0L..900L || row.issued >= due ||
                row.reset - t !in 1..Pace.WEEK || due > row.reset || due > cutoff ||
                p.used[t] != row.used || p.deadline(t) != row.reset) continue
            // Fixed leads use the first reading at/after the target. Never borrow a new cycle's
            // balance: for renewal use a close pre-reset observation only after the deadline.
            val end = if (due == row.reset) p.used.lowerKey(due) else p.used.ceilingKey(due)
            if (end == null || end > cutoff || end <= row.issued || abs(end - due) > 360 ||
                end >= row.reset || p.deadline(end) != row.reset) continue
            val actual = p.span(t, end)
            if (!actual.isFinite() || p.used.getValue(end) >= 100) continue
            val (personal, mini) = row.pair
            if (!personal.isFinite() || !mini.isFinite() || personal < 0 || mini < 0) continue
            val old = scores[h] ?: Weight(0, 0.0, 0.0)
            val n = old.count + 1
            scores[h] = Weight(n, old.personalMae + (abs(personal - actual) - old.personalMae) / n,
                old.miniMae + (abs(mini - actual) - old.miniMae) / n)
            until[h] = maxOf(end, due)
        }
        return scores
    }
}
