package br.com.tchello.pace

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import java.io.IOException

/** A read-only snapshot of live Codex trials, never a source of shares. */
object Calibration {
    data class Entry(val model: String, val operation: String, val train: Int, val pp: Double,
                     val checks: Int, val ready: Boolean)

    data class Group(val reason: String, val train: Int, val checks: Int, val assigned: Int,
                     val excluded: Int, val disagreements: Int, val active: Boolean)

    fun group(a: Main, short: Boolean): Group? {
        val sql = "SELECT reason,train,checks,assigned,excluded,disagreements,active FROM attribution_v2 c " +
            "JOIN pace2 p USING(epoch,collected) JOIN subscription_plan s USING(single) " +
            "JOIN last_good g USING(single) WHERE p.single=1 AND s.provider='codex' AND g.at=c.collected " +
            "AND c.short=? AND c.collected<=? AND c.renewal>?"
        val now = a.now().toString()
        return a.s.db.rawQuery(sql, arrayOf(if (short) "1" else "0", now, now)).use { c ->
            if (!c.moveToFirst()) null else Group(c.getString(0), c.getInt(1), c.getInt(2),
                c.getInt(3), c.getInt(4), c.getInt(5), c.getInt(6) == 1)
        }
    }

    fun read(a: Main, short: Boolean): List<Entry>? {
        val sql = "SELECT model,operation,train,pp,checks,ready FROM calibration c " +
            "JOIN pace2 p USING(epoch,collected) JOIN subscription_plan s USING(single) " +
            "JOIN last_good g USING(single) WHERE p.single=1 AND s.provider='codex' AND g.at=c.collected " +
            "AND c.short=? AND c.collected<=? AND c.renewal>? ORDER BY model,operation"
        val entries = ArrayList<Entry>()
        val now = a.now().toString()
        a.s.db.rawQuery(sql, arrayOf(if (short) "1" else "0", now, now)).use { c ->
            while (c.moveToNext()) entries.add(Entry(c.getString(0), c.getString(1), c.getInt(2),
                c.getDouble(3), c.getInt(4), c.getInt(5) == 1))
        }
        return entries.ifEmpty { null }
    }

    // Same public GPT/o slugs and operations as telemetry.label and _features.
    private val modelName = Regex(
        "(?:openai/)?gpt-6(?:-(?:astra|sol|luna)|\\.1-(?:sol|terra)|\\.2-(?:astra|sol)|\\.3-astra)" +
        "|(?:(?:openai/)?gpt-[1-9](?:\\.[0-9]{1,2})?|o[1-9])" +
        "(?:-(?:code|highspeed|mini|pro|codex|nano|preview|turbo|flash|high|lite|max|[0-9]{2,4}[kK]|[0-9]{4}-[0-9]{2}-[0-9]{2})){0,4}")
    private val operations = setOf("principal", "voice_chat", "approval", "background_review",
        "compression", "title_generation", "vision")

    private fun invalid(): Nothing = throw IOException("Calibração incompatível")
    private fun count(n: Any?, range: IntRange): Int = when (n) {
        is Int -> n.takeIf { it in range } ?: invalid()
        is Long -> n.toInt().takeIf { it.toLong() == n && it in range } ?: invalid()
        else -> invalid()
    }

    private val reasons = setOf("collecting", "validating", "ambiguous", "coverage", "insufficient",
        "unstable", "active", "unidentified", "no_activity")

    internal fun decodeGroups(rows: JSONArray): Map<Boolean, Group> {
        if (rows.length() !in 1..2) invalid()
        val result = mutableMapOf<Boolean, Group>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONArray(i) ?: invalid()
            if (row.length() != 8) invalid()
            val short = when (row.opt(0)) { "week" -> false; "5h" -> true; else -> invalid() }
            val reason = row.opt(1) as? String ?: invalid()
            val active = row.opt(7) as? Boolean ?: invalid()
            if (short in result || reason !in reasons || active != (reason == "active")) invalid()
            fun n(index: Int) = count(row.opt(index), 0..1_000_000)
            val group = Group(reason, n(2), n(3), n(4), n(5), n(6), active)
            if ((group.checks > 0 || reason == "validating") && group.train < 6 || active && group.checks < 3) invalid()
            result[short] = group
        }
        return result
    }

    internal fun decode(rows: JSONArray): Map<Boolean, List<Entry>> {
        if (rows.length() !in 1..128) invalid()
        val result = mutableMapOf<Boolean, MutableList<Entry>>()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONArray(i) ?: invalid()
            if (row.length() != 7) invalid()
            val short = when (row.opt(0)) { "week" -> false; "5h" -> true; else -> invalid() }
            val model = row.opt(1) as? String ?: invalid()
            val operation = row.opt(2) as? String ?: invalid()
            if (model.length > 80 || !modelName.matches(model) || operation !in operations) invalid()
            val train = count(row.opt(3), 1..48)
            val pp = (row.opt(4) as? Number)?.toDouble() ?: invalid()
            val checks = count(row.opt(5), 0..6)
            val ready = row.opt(6) as? Boolean ?: invalid()
            if (!pp.isFinite() || pp <= 0 || pp >= 100 || checks > 0 && (train < 6 || pp < 6) ||
                ready && checks < 3) invalid()
            val entries = result.getOrPut(short) { mutableListOf() }
            if (entries.size >= 64 || entries.any { it.model == model && it.operation == operation }) invalid()
            entries.add(Entry(model, operation, train, pp, checks, ready))
        }
        return result
    }

    // Mirror groupfit's chronological boundaries, not its private route tests.
    // Even a flat meter can train. Gaps interrupt a block; a new cycle or a
    // correction also clears the fit. Weekly shares may span earlier cycles.
    private fun evidence(db: SQLiteDatabase, short: Boolean, at: Long, group: Group): Long {
        val table = if (short) "incoming_five_hour" else "incoming_usage"
        val value = if (short) "bits" else "u"
        val share = if (short) "short_pp" else "pp"
        val duration = if (short) 18_000L else 604_800L
        val width = if (short) 900L else 7200L
        val low = at - if (short) duration else 90L * 86400L
        var renewal = 0L
        var prev = 0L
        var used = 0.0
        var start = 0L
        var base = 0.0
        var blocks = 0
        var assigned = 0
        val sql = "SELECT first_at,last_at,$share FROM incoming_ledger WHERE origin='assinatura' " +
            "AND first_at>? ORDER BY first_at"
        db.rawQuery(sql, arrayOf(low.toString())).use { jobs ->
            var next = jobs.moveToFirst()
            db.rawQuery("SELECT t,$value,r FROM $table WHERE t>=? ORDER BY t", arrayOf(low.toString())).use { c ->
                while (c.moveToNext()) {
                    val t = c.getLong(0)
                    val u = if (short) Double.fromBits(c.getLong(1)) else c.getDouble(1)
                    val reset = c.getLong(2)
                    val same = reset == renewal && reset > t && reset <= prev + duration && used <= u && u < 100
                    val continuous = if (short) t / 300 == prev / 300 + 1 && t - prev in 150L..450L
                        else t - prev in 1L..900L
                    if (!same || !continuous) {
                        if (!same) {
                            blocks = 0
                            if (short) assigned = 0
                        }
                        start = t
                        base = u
                    } else if (t - start >= width) {
                        var count = 0
                        var estimated = false
                        while (next && jobs.getLong(0) <= t) {
                            if (jobs.getLong(0) > start && jobs.getLong(1) <= t) {
                                count++
                                if (!jobs.isNull(2)) estimated = true
                            }
                            next = jobs.moveToNext()
                        }
                        if (count >= 2) {
                            blocks++
                            if (estimated && u > base) assigned++
                        }
                        start = t
                        base = u
                    }
                    prev = t
                    used = u
                    renewal = reset
                }
            }
        }
        if (renewal <= at || renewal > prev + duration || used >= 100 || short && at - prev > 900) invalid()
        // Prospective checks may also receive shares. Don't add those counts.
        if (group.train + group.checks > blocks || group.assigned > assigned) invalid()
        return renewal
    }

    internal fun replaceGroups(db: SQLiteDatabase, groups: Map<Boolean, Group>, epoch: Long, at: Long) {
        db.execSQL("DELETE FROM attribution_v2")
        for ((short, group) in groups) {
            val renewal = evidence(db, short, at, group)
            db.execSQL("INSERT INTO attribution_v2 VALUES(?,?,?,?,?,?,?,?,?,?,?)", arrayOf<Any>(epoch, at,
                renewal, if (short) 1 else 0, group.reason, group.train, group.checks, group.assigned,
                group.excluded, group.disagreements, if (group.active) 1 else 0))
        }
    }

    /** Bound the disclosure by the same image's readings and subscription work.
     * Don't refit on the phone: private route evidence is deliberately absent. */
    internal fun replace(db: SQLiteDatabase, data: Map<Boolean, List<Entry>>, epoch: Long, at: Long) {
        db.execSQL("DELETE FROM calibration")
        for ((short, entries) in data) {
            val table = if (short) "incoming_five_hour" else "incoming_usage"
            val value = if (short) "bits" else "u"
            val duration = if (short) 18000L else 604800L
            var renewal = 0L
            var latest = 0L
            var oldest = 0L
            var intervals = -1
            var used = 0.0
            var base = 0.0
            db.rawQuery("SELECT t,$value,r FROM $table ORDER BY t DESC", null).use { c ->
                while (c.moveToNext()) {
                    val t = c.getLong(0)
                    val u = if (short) Double.fromBits(c.getLong(1)) else c.getDouble(1)
                    if (intervals < 0) {
                        latest = t
                        renewal = c.getLong(2)
                        used = u
                        if (renewal <= at || used >= 100 || short && at - t > 900) invalid()
                    } else if (c.getLong(2) != renewal || u > base || oldest - t > 900 ||
                        short && (oldest / 300 != t / 300 + 1 || oldest - t !in 150L..450L)) break
                    if (renewal > t + duration) break
                    oldest = t
                    base = u
                    intervals++
                }
            }
            val need = entries.groupBy { it.model }.mapValues { (_, rows) -> rows.sumOf { it.train + it.checks } }
            // Ready trials also needed at least 2 pp after the frozen train.
            val minimum = entries.sumOf { it.pp + if (it.ready) 2.0 else 0.0 }
            if (intervals < need.values.sum() || minimum > used - base + 1e-6) invalid()
            val work = mutableMapOf<String, Int>()
            db.rawQuery("SELECT model,count(*) FROM incoming_ledger WHERE origin='assinatura' " +
                "AND first_at>$oldest AND last_at<=$latest GROUP BY model", null).use { c ->
                while (c.moveToNext()) if (c.getString(0) in need) work[c.getString(0)] = c.getInt(1)
            }
            if (need.any { (model, n) -> (work[model] ?: 0) < n }) invalid()
            for (e in entries) db.execSQL("INSERT INTO calibration VALUES(?,?,?,?,?,?,?,?,?,?)",
                arrayOf(epoch, at, renewal, if (short) 1 else 0, e.model, e.operation,
                    e.train, e.pp, e.checks, if (e.ready) 1 else 0))
        }
    }
}
