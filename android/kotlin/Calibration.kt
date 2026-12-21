package br.com.tchello.pace

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import java.io.IOException

/** A read-only snapshot of live Codex trials, never a source of shares. */
object Calibration {
    data class Entry(val model: String, val operation: String, val train: Int, val pp: Double,
                     val checks: Int, val ready: Boolean)

    fun read(a: Main, short: Boolean): List<Entry>? {
        val sql = "SELECT model,operation,train,pp,checks,ready FROM calibration c " +
            "JOIN pace2 p USING(epoch,collected) JOIN subscription_plan s USING(single) " +
            "JOIN last_good g USING(single) WHERE p.single=1 AND s.provider='codex' AND g.at=c.collected " +
            "AND c.short=? AND c.renewal>? ORDER BY model,operation"
        val entries = ArrayList<Entry>()
        a.s.db.rawQuery(sql, arrayOf(if (short) "1" else "0", a.now().toString())).use { c ->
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
