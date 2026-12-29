package br.com.tchello.pace

import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

/** A signed cursor names one immutable snapshot. Staging and its checkpoint
 * share the caller's transaction. Only a complete, counted image is visible. */
object SyncImage {
    const val START = "v2-start"
    private const val WINDOW = 90L * 86400
    private const val FIVE_WINDOW = 70L * 86400
    fun fiveCutoff(now: Long) = now - FIVE_WINDOW
    private const val FIVE_LIMIT = 20160
    private val tag = Regex("[0-9a-f]{32}")
    private val labelId = Regex("[0-9a-f]{12}")
    private val keys = arrayOf("samples", "activity", "details", "archive", "ledger", "labels")
    private val tables = arrayOf("usage", "act", "detail", "archive", "ledger", "labels")
    // n = non-negative integer, ? = nullable counter, p = nullable estimate
    private val types = arrayOf("ndn", "nsssn", "nnssssssnnnnnn", "nssssn", "nsssssss??????nnp", "sslsln")

    @JvmStatic
    fun setup(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS ledger(t INTEGER,span TEXT,a TEXT,id TEXT,k TEXT,model TEXT,origin TEXT,task TEXT," +
            "calls INTEGER,inp INTEGER,outp INTEGER,rd INTEGER,wr INTEGER,reason INTEGER,first_at INTEGER,last_at INTEGER,pp REAL,actor TEXT)")
        db.execSQL("CREATE INDEX IF NOT EXISTS ledger_day ON ledger(t,a,id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS ledger_interval ON ledger(first_at,last_at)")
        db.execSQL("CREATE TABLE IF NOT EXISTS transfer(single INTEGER PRIMARY KEY,job TEXT,sizes TEXT,meta TEXT,at INTEGER)")
        db.execSQL("CREATE TABLE pace2(single INTEGER PRIMARY KEY,epoch INTEGER,attempts INTEGER,observed INTEGER,estimate REAL,estimated_at INTEGER,status TEXT,collected INTEGER)")
        db.execSQL("CREATE TABLE IF NOT EXISTS receipt(single INTEGER PRIMARY KEY,summary TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS last_good(single INTEGER PRIMARY KEY,at INTEGER)")
        db.execSQL("CREATE TABLE IF NOT EXISTS labels(a TEXT,id TEXT,title TEXT,channel TEXT,routine TEXT,delegates INTEGER,PRIMARY KEY(a,id))")
    }

    // App 1.1 had actor but no separate short-window attribution. Upgrade
    // both sides of an in-flight snapshot atomically. Never move weekly pp.
    @JvmStatic fun setupShares(db: SQLiteDatabase) {
        // A previous reader could have acknowledged an image while ignoring
        // calibration. Keep the last good data, but fetch the full image once.
        if (scalar(db, "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='calibration'") == 0L) {
            db.execSQL("CREATE TABLE calibration(epoch INTEGER,collected INTEGER,renewal INTEGER,short INTEGER," +
                "model TEXT,operation TEXT,train INTEGER,pp REAL,checks INTEGER,ready INTEGER," +
                "PRIMARY KEY(short,model,operation))")
            db.execSQL("DELETE FROM applied")
        }
        if (scalar(db, "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='attribution_v2'") == 0L) {
            db.execSQL("CREATE TABLE attribution_v2(epoch INTEGER,collected INTEGER,renewal INTEGER,short INTEGER PRIMARY KEY," +
                "reason TEXT,train INTEGER,checks INTEGER,assigned INTEGER,excluded INTEGER,disagreements INTEGER,active INTEGER)")
            db.execSQL("DELETE FROM applied")
        }
        // Journal.create only runs for a new cache. A V2 cache upgraded by
        // 1.8.0 can already have both columns but lack the publication marker.
        // Force a complete image once, without losing the visible receipt.
        if (scalar(db, "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='weekly_capability'") == 0L) {
            db.execSQL("CREATE TABLE weekly_capability(single INTEGER PRIMARY KEY)")
            db.execSQL("DELETE FROM applied")
        }
        var replay = false
        for (table in arrayOf("ledger", "incoming_ledger")) {
            val names = db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(1)) }
            }
            if (names.isEmpty()) continue
            if ("short_pp" !in names) {
                db.execSQL("ALTER TABLE $table ADD COLUMN short_pp REAL")
                replay = true
            }
            if ("weekly_hint" !in names) {
                db.execSQL("ALTER TABLE $table ADD COLUMN weekly_hint REAL")
                replay = true
            }
        }
        if (replay) {
            // Even a resumed pre-upgrade image cannot authorize a conditional
            // request: the old reader may have ignored a parallel field.
            db.execSQL("DELETE FROM applied")
            db.execSQL("UPDATE transfer SET meta='replay:' || meta WHERE meta NOT LIKE 'replay:%'")
        }
    }

    @JvmStatic
    fun cursor(db: SQLiteDatabase): String = db.rawQuery("SELECT job FROM transfer WHERE single=1", null).use {
        if (it.moveToFirst()) it.getString(0) else START
    }

    private fun conditional(epoch: Long, at: Long, generation: String) = "$START-$epoch-$at-$generation"

    // A checkpoint always takes precedence over the last complete receipt.
    @JvmStatic
    fun request(db: SQLiteDatabase): String {
        val job = cursor(db)
        if (job != START) return job
        val sql = "SELECT epoch,collected,generation FROM applied JOIN pace2 USING(single,epoch,collected) " +
            "JOIN last_good USING(single) JOIN receipt USING(single) WHERE single=1 AND at=collected"
        db.rawQuery(sql, null).use { c ->
            if (!c.moveToFirst()) return START
            val generation = c.getString(2) ?: return START
            return if (tag.matches(generation)) conditional(c.getLong(0), c.getLong(1), generation) else START
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun confirm(db: SQLiteDatabase, job: String, data: JSONObject) {
        valid(db.inTransaction() && data.opt("unchanged") == true && data.opt("more") == false)
        valid(count(data.opt("protocol")) == 2L && count(data.opt("failed")) == 0L && data.opt("next") == "")
        val generation = token(data.opt("generation"))
        val epoch = count(data.opt("epoch"))
        val at = count(data.opt("collected"))
        val now = System.currentTimeMillis() / 1000
        valid(epoch > 0 && epoch <= at && at <= now + 90 && now - at <= 900)
        valid(count(data.opt("frozen")) in now - 90..now + 90)
        valid(job == conditional(epoch, at, generation) && job == request(db))
        valid(keys.none(data::has) && !data.has("actors") && !data.has("short_pp") &&
            !data.has("weekly_hint") && !data.has("five_hour") &&
            !data.has("calibration") && !data.has("attribution_v2") && !data.has("image") &&
            !data.has("expired") && !data.has("pace2"))
    }

    @JvmStatic
    fun expired(db: SQLiteDatabase, job: String) {
        db.beginTransaction()
        try {
            if (job != START && cursor(db) == job) discard(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun discard(db: SQLiteDatabase) {
        db.execSQL("DELETE FROM transfer")
        db.execSQL("DELETE FROM incoming_five_hour")
        for (table in tables) db.execSQL("DELETE FROM incoming_$table")
    }

    private fun scalar(db: SQLiteDatabase, sql: String): Long = DatabaseUtils.longForQuery(db, sql, null)

    // Last valid second, inclusive. Forecasts/issued rows derive from weekly samples only.
    @JvmStatic
    fun nextPrune(db: SQLiteDatabase): Long = scalar(db,
        "SELECT coalesce(min(x),9223372036854775807) FROM (" +
            "SELECT min(t)+$WINDOW x FROM usage UNION ALL SELECT min(t)+$WINDOW FROM act " +
            "UNION ALL SELECT min(t)+$WINDOW FROM detail UNION ALL SELECT min(t)+$WINDOW FROM archive " +
            "UNION ALL SELECT min(first_at)+$WINDOW FROM ledger " +
            "UNION ALL SELECT observed+$WINDOW FROM pace2 WHERE observed>0 " +
            "UNION ALL SELECT estimated_at+$WINDOW FROM pace2 WHERE estimated_at>0 " +
            "UNION ALL SELECT at+$WINDOW FROM last_good UNION ALL SELECT at+900 FROM transfer " +
            "UNION ALL SELECT min(first_at)+$FIVE_WINDOW FROM ledger WHERE short_pp IS NOT NULL " +
            "UNION ALL SELECT min(t)+$FIVE_WINDOW FROM five_hour " +
            "UNION ALL SELECT min(renewal)-1 FROM calibration " +
            "UNION ALL SELECT min(renewal)-1 FROM attribution_v2 " +
            "UNION ALL SELECT min(t)+$WINDOW FROM weekly_raw " +
            "UNION ALL SELECT min(t)+$WINDOW FROM weekly_pairs " +
            "UNION ALL SELECT min(t)+$FIVE_WINDOW FROM short_issued)")

    @JvmStatic
    fun prune(db: SQLiteDatabase, now: Long) {
        val cutoff = now - WINDOW
        // Local-only expiry must not invalidate the remote generation.
        db.execSQL("DELETE FROM calibration WHERE renewal<=$now")
        db.execSQL("DELETE FROM attribution_v2 WHERE renewal<=$now")
        db.execSQL("DELETE FROM short_issued WHERE t<${fiveCutoff(now)}")
        db.execSQL("DELETE FROM weekly_raw WHERE t<$cutoff")
        db.execSQL("DELETE FROM weekly_pairs WHERE t<$cutoff")
        if (scalar(db, "SELECT count(*) FROM transfer WHERE at<${now - 900}") > 0) discard(db)
        var before = scalar(db, "SELECT total_changes()")
        for (table in arrayOf("usage", "act", "detail", "archive", "forecast", "issued")) {
            db.execSQL("DELETE FROM $table WHERE t<$cutoff")
        }
        db.execSQL("DELETE FROM ledger WHERE first_at<$cutoff")
        db.execSQL("DELETE FROM five_hour WHERE t<${fiveCutoff(now)}")
        db.execSQL("UPDATE ledger SET short_pp=NULL WHERE short_pp IS NOT NULL AND first_at<${fiveCutoff(now)}")
        val removed = scalar(db, "SELECT total_changes()") != before
        // Child-only labels may have no visible parent. Removing them is a
        // deterministic image filter, not a time-based invalidation.
        db.execSQL("DELETE FROM labels WHERE (a,id) NOT IN (SELECT a,id FROM ledger UNION SELECT a,id FROM archive UNION SELECT a,id FROM act UNION SELECT a,id FROM detail)")
        before = scalar(db, "SELECT total_changes()")
        // Preserve the fixed epoch and replay fence even after the last expiry.
        db.execSQL("UPDATE pace2 SET observed=0,attempts=0 WHERE observed>0 AND observed<$cutoff")
        db.execSQL("UPDATE pace2 SET estimate=NULL,estimated_at=0 WHERE estimated_at>0 AND estimated_at<$cutoff")
        db.execSQL("UPDATE pace2 SET status='' WHERE collected<$cutoff")
        db.execSQL("DELETE FROM last_good WHERE at<$cutoff")
        db.execSQL("DELETE FROM receipt WHERE NOT EXISTS(SELECT 1 FROM last_good)")
        if (removed || scalar(db, "SELECT total_changes()") != before) db.execSQL("DELETE FROM applied")
    }

    private fun invalid(): Nothing = throw IOException("Imagem parcial ou incompatível")
    private fun valid(ok: Boolean) { if (!ok) invalid() }
    private fun count(value: Any?): Long {
        val n = when (value) {
            is Int -> value.toLong()
            is Long -> value
            else -> invalid()
        }
        valid(n >= 0)
        return n
    }

    private fun percentage(value: Any?): Double {
        val d = (value as? Number)?.toDouble() ?: invalid()
        valid(d.isFinite() && d >= 0.0 && d <= 100.0)
        return d
    }

    private fun token(value: Any?): String = (value as? String)?.takeIf(tag::matches) ?: invalid()

    private fun bind(st: SQLiteStatement, column: Int, type: Char, v: Any?, label: Boolean) {
        when {
            (type == '?' || type == 'p') && v === JSONObject.NULL -> st.bindNull(column)
            type == 's' || type == 'l' -> {
                val text = v as? String ?: invalid()
                valid(text.length <= if (type == 'l') 320 else 128)
                if (label) valid(text.codePoints().noneMatch { ch ->
                    Character.isISOControl(ch) || (Character.getType(ch) == Character.FORMAT.toInt() &&
                        ch != 0x200c && ch != 0x200d)
                })
                st.bindString(column, text)
            }
            type == 'p' || type == 'd' -> st.bindDouble(column, percentage(v))
            else -> st.bindLong(column, count(v))
        }
    }

    private fun insert(db: SQLiteDatabase, index: Int, rows: JSONArray, actors: JSONArray?, shares: JSONArray?,
                       hints: JSONArray?, epoch: Long, at: Long) {
        if (rows.length() == 0) return
        val format = types[index]
        // The wire ledger stays at 17 columns; actor and estimates are parallel.
        val columns = format.length + if (index == 4) 3 else 0
        val args = List(columns) { "?" }.joinToString(",")
        db.compileStatement("INSERT INTO incoming_${tables[index]} VALUES($args)").use { st ->
            for (i in 0 until rows.length()) {
                val r = rows.optJSONArray(i) ?: invalid()
                valid(r.length() == format.length)
                for (j in format.indices) bind(st, j + 1, format[j], r.opt(j), index == 5)
                when (index) {
                    in 0..3 -> {
                        val t = r.getLong(if (index == 2) 1 else 0)
                        valid(t > epoch && t <= at)
                    }
                    4 -> {
                        val t = r.getLong(0)
                        val first = r.getLong(14)
                        val last = r.getLong(15)
                        // t is the calendar bucket, not the start of consumption.
                        valid(first > epoch && first <= last && last <= at)
                        valid(when (r.getString(1)) {
                            "unknown" -> t == 0L
                            "hour" -> t > epoch && t <= first && last - t < 3600
                            "day" -> t > epoch && t <= first && last - t < 90000
                            else -> false
                        })
                        valid(r.isNull(16) || r.getString(6) == "assinatura")
                        val actor = if (actors == null) JSONObject.NULL else actors.opt(i)
                        if (actor === JSONObject.NULL) st.bindNull(columns - 2)
                        else {
                            if (actor !is String || (actor.isNotEmpty() && !tag.matches(actor))) invalid()
                            st.bindString(columns - 2, actor)
                        }
                        val share = if (shares == null) JSONObject.NULL else shares.opt(i)
                        if (share === JSONObject.NULL) st.bindNull(columns - 1)
                        else {
                            valid(r.getString(6) == "assinatura" && first >= fiveCutoff(at))
                            st.bindDouble(columns - 1, percentage(share))
                        }
                        val hint = if (hints == null) JSONObject.NULL else hints.opt(i)
                        if (hint === JSONObject.NULL) st.bindNull(columns)
                        else {
                            val value = percentage(hint)
                            // A repeated pp is a confidence marker, not additional spend.
                            valid(value > 0 && (r.isNull(16) || value == r.getDouble(16)))
                            valid(r.getString(6) == "assinatura" && r.getString(4) in listOf("chat", "rotina"))
                            valid(count(r.opt(8)) > 0 && (9..13).all { count(r.opt(it)) <= (1L shl 53) })
                            valid((9..11).any { r.getLong(it) > 0 } && r.getLong(12) == 0L && r.getLong(13) <= r.getLong(10))
                            st.bindDouble(columns, value)
                        }
                    }
                    5 -> valid(r.getString(0).isNotEmpty() && labelId.matches(r.getString(1)) && r.getLong(5) <= Int.MAX_VALUE)
                }
                st.executeInsert()
            }
        }
    }

    // This local checksum binds the validated first-page triples to the
    // checkpoint across process death. It is not a seventh wire size or a MAC.
    private class FiveDigest {
        private val digest = MessageDigest.getInstance("SHA-256")
        private val row = ByteBuffer.allocate(24)
        private var size = 0
        fun add(t: Long, bits: Long, reset: Long) {
            row.clear()
            row.putLong(t).putLong(bits).putLong(reset)
            digest.update(row.array())
            valid(++size <= FIVE_LIMIT)
        }
        fun finish(): String = if (size == 0) "-" else "$size.${Base64.getEncoder().encodeToString(digest.digest())}"
    }

    private fun stageFive(db: SQLiteDatabase, page: JSONObject, provider: String, epoch: Long, at: Long): String {
        db.execSQL("DELETE FROM incoming_five_hour")
        if (!page.has("five_hour")) return "-"
        valid(provider != "none")
        val rows = page.optJSONArray("five_hour") ?: invalid()
        valid(rows.length() in 1..FIVE_LIMIT)
        val digest = FiveDigest()
        var previousBucket = -1L
        db.compileStatement("INSERT INTO incoming_five_hour(t,bits,r) VALUES(?,?,?)").use { st ->
            for (i in 0 until rows.length()) {
                val row = rows.optJSONArray(i) ?: invalid()
                valid(row.length() == 3)
                val t = count(row.opt(0))
                val bits = percentage(row.opt(1)).toBits()
                val reset = count(row.opt(2))
                valid(t > epoch && t <= at && t >= at - FIVE_WINDOW && t / 300 > previousBucket)
                valid(reset > t && reset <= t + 18000)
                previousBucket = t / 300
                digest.add(t, bits, reset)
                st.bindLong(1, t)
                st.bindLong(2, bits)
                st.bindLong(3, reset)
                st.executeInsert()
            }
        }
        return digest.finish()
    }

    private fun verifyFive(db: SQLiteDatabase, expected: String) {
        val digest = FiveDigest()
        db.rawQuery("SELECT t,bits,r FROM incoming_five_hour ORDER BY t", null).use { c ->
            while (c.moveToNext()) digest.add(c.getLong(0), c.getLong(1), c.getLong(2))
        }
        valid(digest.finish() == expected)
    }

    private class Plan(meta: JSONObject, epoch: Long, at: Long) {
        val provider = if (meta.has("provider")) meta.opt("provider") as? String ?: invalid() else "codex"
        val costing = if (meta.has("cost_model")) meta.opt("cost_model") as? String ?: invalid() else ""
        val claude = provider == "anthropic" && costing == "claude-v1"
        val costAllowed = claude || provider == "codex"
        val attempts = count(meta.opt("attempts"))
        val observed = count(meta.opt("observed"))
        val estimated = count(meta.opt("estimated_at"))
        val estimate = if (meta.isNull("estimate")) null else percentage(meta.opt("estimate"))
        val status = meta.opt("status") as? String ?: invalid()
        val stamp: String

        init {
            valid(provider == "codex" || provider == "anthropic" || provider == "none")
            valid(claude || costing.isEmpty())
            valid(attempts == 0L && observed == 0L || attempts > 0 && observed > epoch && observed <= at)
            valid(meta.has("estimate"))
            if (estimate == null) valid(estimated == 0L)
            else valid(costAllowed && estimated > epoch && estimated <= at)
            valid(status.length <= 256 && status.codePoints().noneMatch { Character.isISOControl(it) })
            val prefix = if (provider == "codex") "" else "p:$provider:"
            stamp = (if (claude) "claude-v1:" else "") + prefix +
                "$epoch:$at:$attempts:$observed:$estimate:$estimated:$status"
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun merge(db: SQLiteDatabase, page: JSONObject) {
        valid(db.inTransaction() && !page.has("unchanged") && !page.has("expired"))
        valid(count(page.opt("protocol")) == 2L && count(page.opt("failed")) == 0L)
        val image = token(page.opt("image"))
        val total = count(page.opt("total"))
        val offset = count(page.opt("offset"))
        val sizes = page.optJSONArray("sizes") ?: invalid()
        valid(sizes.length() == keys.size && offset <= total)
        valid(offset == 0L || !page.has("five_hour") && !page.has("calibration") && !page.has("attribution_v2"))
        val now = System.currentTimeMillis() / 1000
        val at = count(page.opt("collected"))
        val epoch = count(page.opt("epoch"))
        valid(epoch > 0 && epoch <= at && at <= now + 90 && now - at <= 900)
        val frozen = if (page.has("frozen")) count(page.opt("frozen")) else null
        if (frozen != null) valid(frozen in now - 600..now + 90)
        val generation = if (page.has("generation")) token(page.opt("generation")) else null
        if (generation != null) valid(frozen != null)
        db.rawQuery("SELECT epoch,collected FROM pace2 WHERE single=1", null).use { c ->
            if (c.moveToFirst()) valid(epoch == c.getLong(0) && at >= c.getLong(1))
        }
        val meta = page.optJSONObject("pace2") ?: invalid()
        val plan = Plan(meta, epoch, at)
        // Missing provider is the legacy Codex default, not evidence of the
        // source of a new extension. The bridge emits it only for explicit plans.
        val explicitProvider = meta.has("provider")
        if (page.has("five_hour")) valid(explicitProvider)
        db.rawQuery("SELECT provider FROM subscription_plan WHERE single=1", null).use { c ->
            if (c.moveToFirst()) valid(plan.provider == c.getString(0))
        }
        if (plan.provider == "none") valid(count(sizes.opt(0)) == 0L)
        var stamp = plan.stamp
        if (generation != null) stamp = "g:$generation:$frozen:$stamp"
        val actors = if (page.has("actors")) page.optJSONArray("actors") ?: invalid() else null
        if (actors != null) {
            valid(actors.length() == page.optJSONArray("ledger")?.length())
            stamp = "actors:$stamp" // presence includes empty and all-null pages
        }
        val shares = if (page.has("short_pp")) page.optJSONArray("short_pp") ?: invalid() else null
        if (shares != null) {
            valid(explicitProvider && plan.costAllowed && shares.length() == page.optJSONArray("ledger")?.length())
            stamp = "short_pp:$stamp"
        }
        val hints = if (page.has("weekly_hint")) page.optJSONArray("weekly_hint") ?: invalid() else null
        if (hints != null) {
            valid(explicitProvider && plan.provider == "codex" && hints.length() == page.optJSONArray("ledger")?.length())
            stamp = "weekly_hint:$stamp"
        }
        val base = "ledger-$image-"
        valid(cursor(db) == if (offset == 0L) START else "$base$offset")
        fun checkpoint(digest: String): String {
            if (digest == "-") return "five:-:$stamp"
            valid(explicitProvider && plan.provider != "none")
            return "five:$digest:$frozen:$stamp"
        }
        // Keep the bounded first-page extension in the existing transactional
        // checkpoint. Only validated public slugs (no colons) enter this prefix.
        var calibration = ""
        var progress: Map<Boolean, List<Calibration.Entry>> = emptyMap()
        fun loadProgress(rows: JSONArray) {
            valid(explicitProvider && plan.provider == "codex")
            progress = Calibration.decode(rows)
            calibration = rows.toString()
            valid(calibration.length <= 24576 && ':' !in calibration)
        }
        if (page.has("calibration")) loadProgress(page.optJSONArray("calibration") ?: invalid())
        var attribution = ""
        var groups: Map<Boolean, Calibration.Group> = emptyMap()
        fun loadGroups(rows: JSONArray) {
            valid(explicitProvider && plan.provider == "codex")
            groups = Calibration.decodeGroups(rows)
            attribution = rows.toString()
            valid(attribution.length <= 256 && ':' !in attribution)
        }
        if (page.has("attribution_v2")) loadGroups(page.optJSONArray("attribution_v2") ?: invalid())
        fun prefix(key: String, payload: String): String {
            if (payload.isEmpty()) return "$key:-::"
            val hash = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray())
            return "$key:${Base64.getEncoder().encodeToString(hash)}:$payload:"
        }
        var replay = false
        var oldReader = false
        var hasCal = true
        var legacy = false
        val five = if (offset == 0L) stageFive(db, page, plan.provider, epoch, at) else {
            db.rawQuery("SELECT sizes,meta,at FROM transfer WHERE single=1", null).use { c ->
                valid(c.moveToFirst() && sizes.toString() == c.getString(0) && at == c.getLong(2))
                var stored = c.getString(1) ?: invalid()
                replay = stored.startsWith("replay:")
                if (replay) stored = stored.removePrefix("replay:")
                fun restore(key: String, limit: Int, load: (JSONArray) -> Unit) {
                    val raw = stored.substringAfter("$key:").substringAfter(':').substringBefore(':')
                    valid(raw.length <= limit)
                    if (raw.isNotEmpty()) load(try { JSONArray(raw) } catch (_: org.json.JSONException) { invalid() })
                }
                oldReader = !stored.startsWith("attr2:")
                if (!oldReader) {
                    restore("attr2", 256, ::loadGroups)
                    val header = prefix("attr2", attribution)
                    valid(stored.startsWith(header))
                    stored = stored.removePrefix(header)
                }
                hasCal = stored.startsWith("cal1:")
                valid(oldReader || hasCal)
                if (hasCal) {
                    restore("cal1", 24576, ::loadProgress)
                    val header = prefix("cal1", calibration)
                    valid(stored.startsWith(header))
                    stored = stored.removePrefix(header)
                }
                // A pre-upgrade checkpoint may have skipped the extension. Finish
                // the old transfer, but force a new full read before accepting 304s.
                legacy = !hasCal && stored == stamp
                if (legacy) "-" else {
                    val digest = stored.removePrefix("five:").substringBefore(':')
                    valid(stored == checkpoint(digest))
                    digest
                }
            }
        }
        var expected = 0L
        var end = offset
        for (i in keys.indices) {
            val start = expected
            val size = count(sizes.opt(i))
            valid(size <= total - expected)
            expected += size
            if (offset == 0L) {
                db.execSQL("CREATE TABLE IF NOT EXISTS incoming_${tables[i]} AS SELECT * FROM ${tables[i]} WHERE 0")
                db.execSQL("DELETE FROM incoming_${tables[i]}")
            }
            val rows = page.optJSONArray(keys[i]) ?: invalid()
            if (rows.length() > 0) valid(end >= start && rows.length() <= expected - end)
            end += rows.length()
            insert(db, i, rows, actors, shares, hints, epoch, at)
        }
        valid(expected == total && (end > offset || total == 0L))
        valid(page.opt("more") == (end < total))
        valid(page.opt("next") == if (end < total) "$base$end" else "")
        if (end < total) {
            val saved = buildString {
                if (replay) append("replay:")
                if (!oldReader) append(prefix("attr2", attribution))
                if (hasCal) append(prefix("cal1", calibration))
                append(if (legacy) stamp else checkpoint(five))
            }
            db.execSQL("INSERT OR REPLACE INTO transfer VALUES(1,?,?,?,?)",
                arrayOf("$base$end", sizes.toString(), saved, at))
            return
        }

        val text = page.opt("coverage_summary") as? String ?: invalid()
        valid(text.length <= 512)
        if (plan.claude && plan.estimate != null) valid(sizes.getLong(0) > 0)
        if (!plan.costAllowed || plan.claude && sizes.getLong(0) < 2) {
            valid(scalar(db, "SELECT count(*) FROM incoming_ledger WHERE pp IS NOT NULL") == 0L)
        }
        if (offset != 0L) verifyFive(db, five)
        if (shares != null) {
            valid(five != "-" && scalar(db, "SELECT count(*) FROM incoming_five_hour") >= 2L)
            // Only one current window is attributed. Reject unanchored, future
            // or oversized totals even when they are split over many pages.
            var oldest = 0L
            var base = 0.0
            var latest = 0L
            var observed = 0.0
            // The producer never carries shares across even a small correction.
            // Read at most one window plus its predecessor. An initial balance
            // is not attributable, even if it was already partially consumed.
            db.rawQuery("SELECT t,bits,r FROM incoming_five_hour ORDER BY t DESC LIMIT 62", null).use { c ->
                valid(c.moveToFirst())
                latest = c.getLong(0)
                observed = Double.fromBits(c.getLong(1))
                val reset = c.getLong(2)
                valid(at < reset && at - latest <= 900 && observed < 100)
                oldest = latest
                base = observed
                while (c.moveToNext()) {
                    val used = Double.fromBits(c.getLong(1))
                    if (c.getLong(2) != reset || used > base) break
                    oldest = c.getLong(0)
                    base = used
                }
            }
            valid(scalar(db, "SELECT count(*) FROM incoming_ledger WHERE short_pp IS NOT NULL AND " +
                "(first_at<=$oldest OR last_at>$latest)") == 0L)
            db.rawQuery("SELECT coalesce(sum(short_pp),0) FROM incoming_ledger", null).use { c ->
                valid(c.moveToFirst() && c.getDouble(0) <= observed - base + 1e-6)
            }
        }
        for (i in tables.indices) valid(scalar(db, "SELECT count(*) FROM incoming_${tables[i]}") == sizes.getLong(i))
        Calibration.replace(db, progress, epoch, at)
        Calibration.replaceGroups(db, groups, epoch, at)
        ShortAccuracy.replacing(db, epoch, plan.provider, at, five != "-")
        for (name in tables + "five_hour") {
            db.execSQL("DELETE FROM $name")
            db.execSQL("INSERT INTO $name SELECT * FROM incoming_$name")
            db.execSQL("DELETE FROM incoming_$name")
        }
        db.execSQL("DELETE FROM transfer")
        WeeklyJournal.replaced(db, epoch, plan.provider)
        for (table in arrayOf("forecast", "issued")) db.execSQL("DELETE FROM $table WHERE t NOT IN (SELECT t FROM usage)")
        // Never score or reissue an old forecast after an in-place origin correction.
        // Preserve its primary key as a tombstone even if the original value returns.
        db.execSQL("UPDATE issued SET balance=NULL WHERE balance IS NOT NULL AND NOT EXISTS " +
            "(SELECT 1 FROM usage u WHERE u.t=issued.t AND u.r=issued.renewal AND issued.balance=100.0-u.u)")
        db.execSQL("INSERT OR REPLACE INTO pace2 VALUES(1,?,?,?,?,?,?,?)",
            arrayOf(epoch, plan.attempts, plan.observed, plan.estimate, plan.estimated, plan.status, at))
        db.execSQL("INSERT OR REPLACE INTO cost_source VALUES(1,?)", arrayOf(plan.costing))
        db.execSQL("INSERT OR REPLACE INTO subscription_plan VALUES(1,?)", arrayOf(plan.provider))
        // An all-null vector still declares confidence semantics. Change the
        // marker only on atomic publication, never while receiving pages.
        db.execSQL("DELETE FROM weekly_capability")
        if (hints != null && !oldReader && !replay) db.execSQL("INSERT INTO weekly_capability VALUES(1)")
        db.execSQL("INSERT OR REPLACE INTO receipt VALUES(1,?)", arrayOf(text))
        db.execSQL("INSERT OR REPLACE INTO last_good VALUES(1,?)", arrayOf(at))
        db.execSQL("DELETE FROM applied")
        if (generation != null && !oldReader && !replay) db.execSQL("INSERT INTO applied VALUES(1,?,?,?)", arrayOf(epoch, at, generation))
        prune(db, now)
    }
}
