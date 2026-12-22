package br.com.tchello.pace

import android.content.Context
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WeeklyJournalTest {
    @Test fun issueLearnCorrectAndPrune() {
        val start = 1_700_017_200L
        val epoch = start - 1
        val reset = start + Pace.WEEK
        val pref = RuntimeEnvironment.getApplication().getSharedPreferences("weekly-test", Context.MODE_PRIVATE)
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            Journal.setup(db, pref)
            Journal.setup(db, pref)
            db.execSQL("INSERT INTO pace2(single,epoch,collected) VALUES(1,$epoch,$start)")
            db.execSQL("INSERT INTO subscription_plan VALUES(1,'codex')")
            val p = Pace()
            fun sample(i: Int) {
                val used = i / 36.0
                p.add(start + i * 300, used, reset)
                db.execSQL("INSERT INTO usage VALUES(?,?,?)", arrayOf<Any>(p.t, used, reset))
            }
            fun count() = DatabaseUtils.longForQuery(db, "SELECT count(*) FROM weekly_pairs", null)
            fun issue(delay: Long = 0) {
                val f = Projection.make(p, null)
                f.candidates[6] = WeeklyBlend.Candidates(15.0, 2.0)
                f.raw[6] = doubleArrayOf(0.0, 5.0, 9.0)
                WeeklyJournal.issue(db, p, epoch, "codex", f,
                    Clock.fixed(Instant.ofEpochSecond(p.t + delay), ZoneOffset.UTC))
            }
            sample(0)
            issue(901)
            check(count() == 0L)
            issue(); issue()
            for (i in 1..216) {
                sample(i)
                if (i == 1 || i == 72 || i == 144) issue()
            }
            check(count() == 3L)
            fun rawCount() = DatabaseUtils.longForQuery(db, "SELECT count(*) FROM weekly_raw", null)
            check(rawCount() == 3L)
            val sample = WeeklyJournal.calibration(db, p, epoch, "codex", p.t)
            check(sample.getValue(6).count == 3 && !sample.getValue(6).active)
            check(WeeklyJournal.calibration(db, p, epoch, "codex", p.t-1).getValue(6).count == 2)
            check(WeeklyJournal.calibration(db, p, epoch, "anthropic", p.t).isEmpty())
            val scores = WeeklyJournal.learn(db, p, epoch, "codex", p.t)
            check(scores.getValue(6).let { it.count == 3 && it.mini > 0.5 })
            check(WeeklyJournal.learn(db, p, epoch, "anthropic", p.t).isEmpty())
            db.execSQL("UPDATE usage SET u=1 WHERE t=$start")
            WeeklyJournal.replaced(db, epoch, "codex")
            check(count() == 2L && rawCount() == 2L)
            SyncImage.prune(db, p.t + 90 * Pace.DAY + 1)
            check(count() == 0L && rawCount() == 0L)
        }
    }
}
