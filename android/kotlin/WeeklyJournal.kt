package br.com.tchello.pace

import android.database.sqlite.SQLiteDatabase
import java.time.Clock

/** Local paired predictions. Outcomes are always rechecked against the current complete image. */
object WeeklyJournal {
    fun setup(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS weekly_raw(" +
            "t INTEGER NOT NULL,h INTEGER NOT NULL,issued INTEGER NOT NULL,due INTEGER NOT NULL," +
            "epoch INTEGER NOT NULL,provider TEXT NOT NULL,r INTEGER NOT NULL,u REAL NOT NULL," +
            "lo REAL NOT NULL,mid REAL NOT NULL,hi REAL NOT NULL,model TEXT NOT NULL,PRIMARY KEY(h,t))")
        db.execSQL("CREATE TABLE IF NOT EXISTS weekly_pairs(" +
            "t INTEGER NOT NULL,h INTEGER NOT NULL,issued_at INTEGER NOT NULL,due INTEGER NOT NULL," +
            "epoch INTEGER NOT NULL,provider TEXT NOT NULL,r INTEGER NOT NULL,u REAL NOT NULL," +
            "personal REAL NOT NULL,mini REAL NOT NULL,model TEXT NOT NULL,PRIMARY KEY(t,h))")
    }

    /** Called after the replacement of usage, in the same transaction. */
    @JvmStatic fun replaced(db: SQLiteDatabase, epoch: Long, provider: String) {
        db.execSQL("DELETE FROM weekly_raw WHERE epoch<>? OR provider<>? OR NOT EXISTS " +
            "(SELECT 1 FROM usage WHERE t=weekly_raw.t AND r=weekly_raw.r AND u=weekly_raw.u)",
            arrayOf<Any>(epoch, provider))
        db.execSQL("DELETE FROM weekly_pairs WHERE epoch<>? OR provider<>? OR NOT EXISTS " +
            "(SELECT 1 FROM usage WHERE t=weekly_pairs.t AND r=weekly_pairs.r AND u=weekly_pairs.u)",
            arrayOf<Any>(epoch, provider))
    }

    fun learn(db: SQLiteDatabase, p: Pace, epoch: Long, provider: String, now: Long): Map<Int, WeeklyBlend.Weight> {
        val rows = ArrayList<WeeklyBlend.Row>()
        val sql = "SELECT t,issued_at,h,r,u,personal,mini FROM weekly_pairs " +
            "WHERE epoch=? AND provider=? AND model=? AND t>=? AND due<=? ORDER BY t"
        val args = arrayOf(epoch.toString(), provider, WeeklyBlend.version, (now - 90 * Pace.DAY).toString(),
            minOf(now, p.t).toString())
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) rows.add(WeeklyBlend.Row(c.getLong(0), c.getLong(1), c.getInt(2),
                c.getLong(3), c.getDouble(4), WeeklyBlend.Candidates(c.getDouble(5), c.getDouble(6)), epoch, provider))
        }
        return WeeklyBlend.weights(p, rows, epoch, provider, now)
    }

    fun calibration(db: SQLiteDatabase, p: Pace, epoch: Long, provider: String, now: Long): Map<Int, WeeklyBands.Rule> {
        if (epoch <= 0 || provider !in listOf("codex", "anthropic")) return emptyMap()
        val cutoff = minOf(now, p.t)
        val cases = mutableMapOf<Int, MutableList<WeeklyBands.Case>>()
        val until = mutableMapOf<Int, Long>()
        val sql = "SELECT t,h,issued,due,r,u,lo,mid,hi FROM weekly_raw WHERE epoch=? AND provider=? " +
            "AND model=? AND t>=? AND due<=? ORDER BY t"
        db.rawQuery(sql, arrayOf(epoch.toString(), provider, WeeklyBlend.version,
            (now - 90 * Pace.DAY).toString(), cutoff.toString())).use { c ->
            while (c.moveToNext()) {
                val t = c.getLong(0); val h = c.getInt(1); val issued = c.getLong(2)
                val due = c.getLong(3); val reset = c.getLong(4); val used = c.getDouble(5)
                if (h !in Projection.scoredHours() || t <= epoch || t < (until[h] ?: 0L) ||
                    issued - t !in 0L..900L || issued >= due || due != t + h * Pace.HOUR ||
                    due >= reset || reset-t !in 1..Pace.WEEK || p.used[t] != used || p.deadline(t) != reset) continue
                val end = p.used.ceilingKey(due) ?: continue
                if (end > cutoff || end >= reset || end-due > 360 || p.deadline(end) != reset) continue
                val actual = p.span(t,end)
                val lo = c.getDouble(6); val mid = c.getDouble(7); val hi = c.getDouble(8)
                if (!actual.isFinite() || !(lo >= 0 && lo <= mid && mid <= hi && hi.isFinite())) continue
                cases.getOrPut(h) { mutableListOf() }.add(WeeklyBands.Case(reset,100-used,lo,mid,hi,actual))
                until[h] = end
            }
        }
        return cases.mapValues { WeeklyBands.learn(it.value) }
    }

    fun issue(db: SQLiteDatabase, p: Pace, epoch: Long, provider: String, f: Projection, clock: Clock) {
        if ((f.candidates.isEmpty() && f.raw.isEmpty()) || epoch <= 0 || epoch >= p.t || provider !in listOf("codex", "anthropic")) return
        db.beginTransaction()
        try {
            val sql = "SELECT u.t,u.u,u.r FROM usage u JOIN pace2 p ON p.single=1 " +
                "JOIN subscription_plan s ON s.single=p.single WHERE p.epoch=? AND s.provider=? ORDER BY u.t DESC LIMIT 1"
            val used = p.used.getValue(p.t)
            db.rawQuery(sql, arrayOf(epoch.toString(), provider)).use { c ->
                if (!c.moveToFirst() || c.getLong(0) != p.t || c.getDouble(1) != used || c.getLong(2) != p.reset) return
            }
            // Keep a shadow of the issued, uncalibrated curve; never train on a
            // corrected value. One pending observation per horizon and segment.
            for ((h, q) in f.raw) {
                val due = p.t + h * Pace.HOUR
                val now = clock.instant().epochSecond
                if (now-p.t !in 0L..900L || now >= due || due >= p.reset) continue
                db.execSQL("INSERT OR IGNORE INTO weekly_raw SELECT ?,?,?,?,?,?,?,?,?,?,?,? WHERE NOT EXISTS " +
                    "(SELECT 1 FROM weekly_raw WHERE h=? AND t>=? AND due>? AND model=? AND epoch=? AND provider=?)",
                    arrayOf<Any>(p.t,h,now,due,epoch,provider,p.reset,used,q[0],q[1],q[2],WeeklyBlend.version,
                        h,p.begin,p.t,WeeklyBlend.version,epoch,provider))
            }
            for ((h, pair) in f.candidates) {
                val due = if (h == 0) p.reset else p.t + h * Pace.HOUR
                val now = clock.instant().epochSecond
                if (now - p.t !in 0L..900L || now >= due || due > p.reset) continue
                // One outstanding pair per horizon and uninterrupted segment, not one per refresh.
                db.execSQL("INSERT OR IGNORE INTO weekly_pairs SELECT ?,?,?,?,?,?,?,?,?,?,? WHERE NOT EXISTS " +
                    "(SELECT 1 FROM weekly_pairs WHERE t>=? AND h=? AND due>? AND model=? AND epoch=? AND provider=?)",
                    arrayOf<Any>(p.t, h, now, due, epoch, provider, p.reset, used, pair.personal, pair.mini, WeeklyBlend.version,
                        p.begin, h, p.t, WeeklyBlend.version, epoch, provider))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
