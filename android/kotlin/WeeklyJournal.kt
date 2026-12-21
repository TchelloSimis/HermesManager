package br.com.tchello.pace

import android.database.sqlite.SQLiteDatabase
import java.time.Clock

/** Local paired predictions. Outcomes are always rechecked against the current complete image. */
object WeeklyJournal {
    fun setup(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS weekly_pairs(" +
            "t INTEGER NOT NULL,h INTEGER NOT NULL,issued_at INTEGER NOT NULL,due INTEGER NOT NULL," +
            "epoch INTEGER NOT NULL,provider TEXT NOT NULL,r INTEGER NOT NULL,u REAL NOT NULL," +
            "personal REAL NOT NULL,mini REAL NOT NULL,model TEXT NOT NULL,PRIMARY KEY(t,h))")
    }

    /** Called after the replacement of usage, in the same transaction. */
    @JvmStatic fun replaced(db: SQLiteDatabase, epoch: Long, provider: String) {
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

    fun issue(db: SQLiteDatabase, p: Pace, epoch: Long, provider: String, f: Projection, clock: Clock) {
        if (f.candidates.isEmpty() || epoch <= 0 || epoch >= p.t || provider !in listOf("codex", "anthropic")) return
        db.beginTransaction()
        try {
            val sql = "SELECT u.t,u.u,u.r FROM usage u JOIN pace2 p ON p.single=1 " +
                "JOIN subscription_plan s ON s.single=p.single WHERE p.epoch=? AND s.provider=? ORDER BY u.t DESC LIMIT 1"
            val used = p.used.getValue(p.t)
            db.rawQuery(sql, arrayOf(epoch.toString(), provider)).use { c ->
                if (!c.moveToFirst() || c.getLong(0) != p.t || c.getDouble(1) != used || c.getLong(2) != p.reset) return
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
