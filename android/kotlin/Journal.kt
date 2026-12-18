package br.com.tchello.pace

import android.content.SharedPreferences
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.util.Locale

object Journal {
    @JvmStatic
    fun setup(db: SQLiteDatabase, pref: SharedPreferences) {
        db.beginTransaction()
        try {
            val version = DatabaseUtils.longForQuery(db, "PRAGMA user_version", null)
            check(version <= 2) { "Cache incompatível" }
            if (version < 2) {
                // Clear only display mirrors. A crash retries this migration without
                // losing the link, appearance or pending restart receipt.
                check(pref.edit().remove("coverage_summary").remove("last_good")
                    .remove("last_sync").remove("partial").commit()) { "Cache indisponível" }
                check(DatabaseUtils.longForQuery(db, "PRAGMA secure_delete=ON", null) == 1L)
                for (table in arrayOf(
                    "usage", "act", "detail", "archive", "ledger", "labels", "forecast", "issued",
                    "saved_ledger", "legacy_detail", "legacy_usage", "legacy_act", "transfer", "receipt",
                    "last_good", "pace2", "incoming_usage", "incoming_act", "incoming_detail",
                    "incoming_archive", "incoming_ledger", "incoming_labels", "five_hour", "incoming_five_hour",
                    "short_issued"
                )) db.execSQL("DROP TABLE IF EXISTS $table")
                create(db)
                db.execSQL("PRAGMA user_version=2")
            }
            db.execSQL("CREATE TABLE IF NOT EXISTS subscription_plan(single INTEGER PRIMARY KEY,provider TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS cost_source(single INTEGER PRIMARY KEY,model TEXT NOT NULL)")
            db.execSQL("INSERT OR IGNORE INTO subscription_plan SELECT single,'codex' FROM pace2 WHERE single=1")
            db.execSQL("CREATE TABLE IF NOT EXISTS applied(single INTEGER PRIMARY KEY,epoch INTEGER,collected INTEGER,generation TEXT)")

            // An older V2 reader could acknowledge a generation while ignoring
            // either extension. Keep its receipt, nicknames and resumable staging.
            val oldLedger = addActor(db, "ledger")
            addActor(db, "incoming_ledger")
            val oldPlan = DatabaseUtils.longForQuery(db,
                "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='five_hour'", null) == 0L
            if (oldLedger || oldPlan) db.execSQL("DELETE FROM applied")
            for (table in arrayOf("five_hour", "incoming_five_hour")) {
                db.execSQL("CREATE TABLE IF NOT EXISTS $table(t INTEGER PRIMARY KEY,bits INTEGER NOT NULL,r INTEGER NOT NULL)")
            }
            ShortAccuracy.setup(db)
            SyncImage.setupShares(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun addActor(db: SQLiteDatabase, table: String): Boolean {
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            if (!c.moveToFirst()) return false // staging doesn't exist until first transfer
            do {
                if (c.getString(1) == "actor") return false
            } while (c.moveToNext())
        }
        db.execSQL("ALTER TABLE $table ADD COLUMN actor TEXT")
        return true
    }

    private fun create(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE usage(t INTEGER PRIMARY KEY,u REAL,r INTEGER)")
        db.execSQL("CREATE TABLE act(t INTEGER,a TEXT,id TEXT,k TEXT,n INTEGER,PRIMARY KEY(t,a,id))")
        db.execSQL("CREATE TABLE forecast(t INTEGER,h INTEGER,v REAL,m TEXT,PRIMARY KEY(t,h))")
        SyncImage.setup(db)
        db.execSQL("CREATE TABLE IF NOT EXISTS archive(t INTEGER,a TEXT,id TEXT,k TEXT,model TEXT,n INTEGER,PRIMARY KEY(t,a,id))")
        db.execSQL("CREATE TABLE IF NOT EXISTS detail(seq INTEGER PRIMARY KEY,t INTEGER,a TEXT,id TEXT,k TEXT,model TEXT,origin TEXT,task TEXT,calls INTEGER,inp INTEGER,outp INTEGER,rd INTEGER,wr INTEGER,reason INTEGER)")
        db.execSQL("CREATE INDEX IF NOT EXISTS day_idx ON detail(t)")
        db.execSQL("CREATE TABLE IF NOT EXISTS issued(t INTEGER,issued_at INTEGER,h INTEGER,due INTEGER,v REAL,m TEXT,lo REAL,hi REAL,renewal INTEGER,balance REAL,PRIMARY KEY(t,h))")
    }

    @JvmStatic
    @Throws(Exception::class)
    fun merge(db: SQLiteDatabase, j: JSONObject) = SyncImage.merge(db, j)

    @JvmStatic
    @Suppress("EXPOSED_PARAMETER_TYPE") // The isolated Java reference has package-private Pace.
    fun issue(db: SQLiteDatabase, p: Pace, h: Int, q: DoubleArray?, model: String) {
        val now = System.currentTimeMillis() / 1000
        val due = p.t + h * 3600L
        if (now < p.t || now - p.t > 900 || now >= due || due >= p.reset || q == null) return
        db.execSQL("INSERT OR IGNORE INTO issued VALUES(?,?,?,?,?,?,?,?,?,?)",
            arrayOf(p.t, now, h, due, p.left - q[1], model, q[0], q[2], p.reset, p.left))
    }

    @JvmStatic
    fun stats(a: Main, from: Long): Boolean {
        val col = arrayOf("id", "a", "id", "model")[a.group]
        val kind = when (a.group) {
            0 -> " AND k='chat'"
            2 -> " AND k='rotina'"
            else -> ""
        }
        val args = arrayOf(from.toString(), (from + 86400).toString())
        val sql = "SELECT $col,origin,sum(inp),sum(outp),sum(rd),sum(wr),sum(reason)," +
            "sum(CASE WHEN task='principal' THEN calls ELSE 0 END)," +
            "sum(CASE WHEN task='auxiliar' THEN calls ELSE 0 END) FROM detail WHERE t>=? AND t<?$kind " +
            "GROUP BY 1,2 ORDER BY sum(inp+outp) DESC LIMIT 30"
        a.s.db.rawQuery(sql, args).use { c ->
            if (c.count == 0) return false
            a.line("Tokens registrados", 18)
            a.line("Contadores do Hermes por intervalo de coleta. Tokens não medem a parcela da franquia.", 14)
            val prefix = if (col == "id") "#" else ""
            while (c.moveToNext()) {
                a.line("$prefix${c.getString(0)} · ${c.getString(1)}", 17)
                a.line(String.format(Locale.forLanguageTag("pt-BR"),
                    "%,d entrada · %,d saída\nCache: %,d lidos · %,d gravados\nRaciocínio: %,d\nChamadas: %,d principais · %,d auxiliares",
                    c.getLong(2), c.getLong(3), c.getLong(4), c.getLong(5), c.getLong(6), c.getLong(7), c.getLong(8)), 14)
            }
        }
        return true
    }
}
