package br.com.tchello.pace

import android.database.sqlite.SQLiteDatabase
import java.time.Clock
import java.util.TreeMap
import kotlin.math.abs

/** Local forecasts only. The short series and this journal never enter the weekly estimator. */
object ShortAccuracy {
    class Score(
        @JvmField val minutes: Int,
        @JvmField val count: Int,
        @JvmField val cycles: Int,
        @JvmField val mae: Double,
        @JvmField val baseline: Double
    )

    private const val STEP = 300L
    private const val WINDOW = 18_000L
    // A five-minute estimate is useful only if issued within the first minute.
    private fun minimumLead(seconds: Long) = if (seconds == STEP) 240L else STEP

    fun setup(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS short_issued(" +
            "t INTEGER NOT NULL,h INTEGER NOT NULL,issued_at INTEGER NOT NULL,due INTEGER NOT NULL," +
            "epoch INTEGER NOT NULL,provider TEXT NOT NULL,r INTEGER NOT NULL,bits INTEGER NOT NULL," +
            "v REAL NOT NULL,linear REAL NOT NULL,source TEXT NOT NULL,invalid INTEGER NOT NULL DEFAULT 0," +
            "PRIMARY KEY(t,h))")
    }

    // Called ONLY for a verified complete image, before swapping the two tables. The old
    // collection watermark distinguishes new observations from backfills after a missed target.
    fun replacing(db: SQLiteDatabase, epoch: Long, provider: String, collected: Long, present: Boolean) {
        if (!present) {
            db.execSQL("DELETE FROM short_issued")
            return
        }
        db.execSQL("DELETE FROM short_issued WHERE epoch<>? OR provider<>?", arrayOf(epoch, provider))
        val first = db.rawQuery("SELECT min(t) FROM short_issued WHERE invalid=0", null).use {
            if (!it.moveToFirst() || it.isNull(0)) return
            it.getLong(0)
        }
        // Include the six observed deltas used for the control. Never let a later image
        // 'repair' a rejected pair, even if it restores the old rows verbatim.
        val start = maxOf((first / STEP - 6) * STEP, SyncImage.fiveCutoff(collected))
        val differences = "SELECT o.t FROM five_hour o LEFT JOIN incoming_five_hour n ON n.t=o.t " +
            "WHERE o.t>=? AND (n.t IS NULL OR o.bits<>n.bits OR o.r<>n.r) UNION ALL " +
            "SELECT t FROM incoming_five_hour WHERE t>=? AND t<=(SELECT collected FROM pace2 WHERE single=1) " +
            "AND t NOT IN (SELECT t FROM five_hour)"
        val changed = ArrayList<Long>()
        db.rawQuery(differences, arrayOf(start.toString(), start.toString())).use { c ->
            while (c.moveToNext()) changed.add(c.getLong(0))
        }
        for (at in changed) {
            // A correction strictly after the first target reading does not affect that pair.
            db.execSQL("UPDATE short_issued SET invalid=1 WHERE invalid=0 AND t BETWEEN ? AND ? " +
                "AND ?<=due+300 AND NOT EXISTS(SELECT 1 FROM five_hour WHERE t>=short_issued.due AND t<?)",
                arrayOf(at - WINDOW, (at / STEP + 7) * STEP - 1, at, at))
        }
    }

    private fun follows(a: LongArray, b: LongArray): Boolean {
        val prior = Double.fromBits(a[1])
        val used = Double.fromBits(b[1])
        return a[2] == b[2] && a[2] - a[0] in 1L..WINDOW && b[0] < b[2] &&
            FiveHour.continuous(a[0], prior, b[0], used)
    }

    // Validate the snapshot again under the transaction: a different Activity can commit
    // an image during inference. Do not issue against staging or an already known outcome.
    private fun current(db: SQLiteDatabase, epoch: Long, provider: String, rows: List<LongArray>, now: Long): Boolean {
        db.rawQuery("SELECT epoch,provider,collected FROM pace2 JOIN subscription_plan USING(single) " +
            "WHERE single=1 AND NOT EXISTS(SELECT 1 FROM transfer)", null).use { c ->
            if (!c.moveToFirst() || c.getLong(0) != epoch || c.getString(1) != provider ||
                c.getLong(2) !in rows.last()[0]..now) return false
        }
        db.rawQuery("SELECT t,bits,r FROM five_hour ORDER BY t", null).use { c ->
            for (row in rows) if (!c.moveToNext() || c.getLong(0) != row[0] ||
                c.getLong(1) != row[1] || c.getLong(2) != row[2]) return false
            return !c.moveToNext()
        }
    }

    @JvmStatic fun issue(
        db: SQLiteDatabase, epoch: Long, provider: String, rows: List<LongArray>, clock: Clock,
        at: Long, reset: Long, future: Map<Long, DoubleArray>, linear: Map<Long, Double>, sources: Map<Long, String>
    ) {
        if (future.isEmpty() || rows.size < 7 || epoch <= 0 || at <= epoch ||
            provider != "codex" && provider != "anthropic" || clock.instant().epochSecond - at !in 0L..STEP ||
            reset - at !in 1L..WINDOW || rows.last()[0] != at || rows.last()[2] != reset) return
        for (i in rows.lastIndex - 5..rows.lastIndex) if (!follows(rows[i-1], rows[i])) return
        val bits = rows.last()[1]
        val left = 100 - Double.fromBits(bits)
        if (left <= 0) return
        db.beginTransaction()
        try {
            if (current(db, epoch, provider, rows, clock.instant().epochSecond)) {
                // Reading the clock *after* waiting for the writer and rechecking the image
                // prevents lock contention from giving an old forecast artificial lead.
                val now = clock.instant().epochSecond
                for ((due, q) in future) {
                    val h = due - at
                    val base = linear[due] ?: continue
                    val source = sources[due] ?: continue
                    if (now - at !in 0L..STEP || due >= reset || due - now < minimumLead(h) || h % STEP != 0L || h <= 0 ||
                        q.size != 3 || q[0] !in 0.0..q[1] || q[1] !in 0.0..q[2] || q[2] !in 0.0..left ||
                        base !in 0.0..left || source.isBlank()) continue
                    db.execSQL("INSERT OR IGNORE INTO short_issued(t,h,issued_at,due,epoch,provider,r,bits,v,linear,source) " +
                        "VALUES(?,?,?,?,?,?,?,?,?,?,?)", arrayOf(at, h / 60, now, due, epoch, provider, reset,
                        bits, q[1], base, source))
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private class Bucket {
        var until = 0L
        var count = 0
        val cycles = HashSet<Long>()
        var error = 0.0
        var control = 0.0
    }

    /** A read-only join, not a replay of the predictor. Adjacent windows may share an endpoint. */
    @JvmStatic fun scores(
        db: SQLiteDatabase, epoch: Long, provider: String, rows: List<LongArray>, now: Long
    ): List<Score> {
        if (rows.isEmpty() || epoch <= 0 || provider != "codex" && provider != "anthropic") return emptyList()
        val index = HashMap<Long, Int>(rows.size)
        val segment = IntArray(rows.size)
        val cycle = LongArray(rows.size)
        for (i in rows.indices) {
            val row = rows[i]
            index[row[0] / STEP] = i
            if (i == 0) continue
            val prev = rows[i - 1]
            segment[i] = if (follows(prev, row)) segment[i - 1] else i
            // A gap or a tiny correction is not another independent cycle.
            cycle[i] = if (Pace.newCycle(prev[2], row[2], Double.fromBits(prev[1]), Double.fromBits(row[1])))
                row[0] else cycle[i - 1]
        }
        val stats = TreeMap<Int, Bucket>()
        val sql = "SELECT t,h,issued_at,due,r,bits,v,linear FROM short_issued " +
            "WHERE invalid=0 AND epoch=? AND provider=? AND t>=? AND due<=? ORDER BY t,h"
        val args = arrayOf(epoch.toString(), provider, SyncImage.fiveCutoff(now).toString(), now.toString())
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val at = c.getLong(0)
                val minutes = c.getInt(1)
                if (at < (stats[minutes]?.until ?: 0L)) continue
                val issued = c.getLong(2)
                val due = c.getLong(3)
                val reset = c.getLong(4)
                if (at <= epoch || issued - at !in 0L..STEP || due - issued < minimumLead(due - at) ||
                    due != at + minutes * 60L || due >= reset) continue
                val start = index[at / STEP] ?: continue
                val origin = rows[start]
                if (origin[0] != at || origin[1] != c.getLong(5) || origin[2] != reset) continue
                // At most one sample per UTC bucket. If the first bucket's observation was
                // early, check the next; never search past a bad reading for a nicer one.
                var end = index[due / STEP] ?: continue
                if (rows[end][0] < due) end++
                val actual = rows.getOrNull(end) ?: continue
                val read = actual[0]
                if (read !in due..due + STEP || read > now || read >= reset || segment[end] > start) continue
                val seen = 100 - Double.fromBits(actual[1])
                val bucket = stats.getOrPut(minutes) { Bucket() }
                bucket.until = read
                bucket.count++
                bucket.cycles.add(cycle[start])
                bucket.error += abs(c.getDouble(6) - seen)
                bucket.control += abs(c.getDouble(7) - seen)
            }
        }
        return stats.map { (h, b) -> Score(h, b.count, b.cycles.size, b.error / b.count, b.control / b.count) }
    }
}
