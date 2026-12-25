package br.com.tchello.pace

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase

/** Two partitions of one ranking row. Never add one axis to the other. */
internal class SessionUsage @JvmOverloads constructor(
    a: Main,
    @JvmField val set: ActivityRows.SetOfRows,
    row: ActivityRows.Row,
    rankingMetric: Int? = null
) {
    @JvmField val total = row
    @JvmField val named = set.filter == 0 || set.filter == 2
    @JvmField val share: Boolean
    @JvmField val initial: Int
    @JvmField val models = mutableListOf<Part>()
    @JvmField val actors = mutableListOf<Part>()

    // The key belongs to one root only. Never use it as a View tag or a label.
    private val byActor = linkedMapOf<String?, Part>()
    private val actorColumn: String
    private val shareColumn: String
    private val cutoff = a.p.t
    private val scope = set.where + set.rowMatch()
    private val args = set.rowArgs(row)

    class Part @JvmOverloads constructor(
        @JvmField val title: String,
        @JvmField val row: ActivityRows.Row,
        @get:JvmSynthetic val actor: String? = null
    ) {
        @JvmField val breakdown = mutableListOf<Part>()
    }

    init {
        // Automatic units come from the ranking before its hour filter. All detail
        // queries still use the original WHERE, including span, t and origin.
        val period = if (!set.preview && a.scope == Screen.DAY && a.hour >= 0 &&
            set.from > 0 && set.to - set.from <= 3600L
        ) {
            val day = Screen.day(set.from)
            ActivityRows.SetOfRows(set.source, Screen.start(day), Screen.start(day + 1),
                set.filter, false)
        } else set
        val db = a.s.db
        val columns = if (set.ledger) db.rawQuery("PRAGMA table_info(ledger)", null).use { c ->
            val name = c.getColumnIndexOrThrow("name")
            buildSet { while (c.moveToNext()) add(c.getString(name)) }
        } else emptySet()
        actorColumn = if (named && "actor" in columns) "actor" else "NULL"
        // The ranking already selected the window-specific aggregate. Raw intervals
        // must use that same window, including on a pre-short_pp database.
        shareColumn = set.shareColumn?.takeIf { it in columns } ?: "NULL"
        share = shareColumn != "NULL" && (row.partialShare || SessionSheet.validShare(row.pp, row.origins, row.origin)) &&
            (set.shortWindow || ActivityRows.available(a, period))
        initial = rankingMetric ?: when {
            set.events -> ActivityRows.EVENTS
            !set.shortWindow && a.metric >= 0 -> a.metric
            share -> ActivityRows.WEEKLY
            row.usd.isFinite() -> ActivityRows.API_COST
            // One incomplete row need not hide usable counters on this sheet.
            set.shortWindow -> if (row.known[2] > 0) 2 else 0
            else -> (ActivityRows.totals(a, period) ?: row).metric(-1)
        }
        if (set.filter != 3 && set.source != "act") readGroups(db)
    }

    private fun readGroups(db: SQLiteDatabase) {
        val select = set.select(cutoff)
        if (actorColumn != "NULL") {
            // Number by first appearance: a different metric may reorder but must
            // not rename participants. Null is unknown; only the empty key is root.
            var number = 0
            db.rawQuery("$select,actor$scope GROUP BY actor ORDER BY 5,actor", args).use { c ->
                while (c.moveToNext()) {
                    val key: String? = c.getString(c.getColumnIndexOrThrow("actor"))
                    val title = when (key) {
                        null -> "Autoria desconhecida"
                        "" -> "Principal"
                        else -> "Subagente ${++number}"
                    }
                    byActor[key] = Part(title, ActivityRows.Row(c), key)
                }
            }
            if (number > 0 || byActor.size > 1) actors.addAll(byActor.values)
        }
        val byModel = linkedMapOf<String, Part>()
        if (total.models == 1) {
            byModel[total.model] = Part(total.model, total)
        } else {
            db.rawQuery("$select$scope GROUP BY ${set.model} ORDER BY 4", args).use { c ->
                while (c.moveToNext()) {
                    val row = ActivityRows.Row(c)
                    byModel[row.model] = Part(row.model, row)
                }
            }
        }
        models.addAll(byModel.values)
        if (actors.isEmpty()) return
        // One cross-section for both directions, not one query per participant or tap.
        when {
            models.size == 1 -> models.first().breakdown.addAll(actors)
            actors.size == 1 -> actors.first().breakdown.addAll(models)
            else -> db.rawQuery("$select,actor$scope GROUP BY actor,${set.model}", args).use { c ->
                while (c.moveToNext()) {
                    val row = ActivityRows.Row(c)
                    val actor = byActor[c.getString(c.getColumnIndexOrThrow("actor"))] ?: continue
                    val model = byModel[row.model] ?: continue
                    actor.breakdown.add(Part(model.title, row))
                    model.breakdown.add(Part(actor.title, row))
                }
            }
        }
    }

    fun value(row: ActivityRows.Row, metric: Int): Double {
        if (metric == ActivityRows.API_COST) return row.usd
        if (metric == ActivityRows.WEEKLY) {
            if (!share) return Double.NaN
            if (total.partialShare) return row.subtotal
            return if (SessionSheet.validShare(row.pp, row.origins, row.origin)) row.pp else Double.NaN
        }
        val field = if (metric == ActivityRows.EVENTS) 0 else metric
        return if (row.known[field] == 0L) Double.NaN else row.values[field].toDouble()
    }

    companion object {
        @JvmStatic fun partial(row: ActivityRows.Row, metric: Int): Boolean {
            if (metric == ActivityRows.WEEKLY || metric == ActivityRows.API_COST) return false
            val field = if (metric == ActivityRows.EVENTS) 0 else metric
            return row.known[field] > 0 && row.known[field] < row.n
        }
    }

    fun ranked(parts: List<Part>, metric: Int): List<Part> = parts.sortedBy { part ->
        val n = value(part.row, metric)
        if (n.isFinite()) -n else Double.POSITIVE_INFINITY
    }

    fun participant(key: String?): String = if (actors.isEmpty()) "" else byActor[key]?.title.orEmpty()

    fun intervals(db: SQLiteDatabase, offset: Int, part: Part?, byPerson: Boolean): Cursor {
        var match = scope
        var bind = args
        if (part != null) {
            if (byPerson && part.actor == null) {
                match += " AND actor IS NULL"
            } else {
                match += " AND ${if (byPerson) "actor" else set.model}=?"
                bind = args + (if (byPerson) requireNotNull(part.actor) else part.row.model)
            }
        }
        // Keep exact counters for lazy expansion. rowid breaks ties for paging.
        val fields = if (set.events) "n" else "origin,task,calls,inp,outp,rd,wr,reason,${ApiCost.interval} AS api_usd"
        return db.rawQuery(
            "SELECT a,id,k,${set.model},${set.first},${set.last},$actorColumn,$shareColumn,$fields$match" +
                " ORDER BY 5 DESC,6 DESC,1,2,4,rowid LIMIT ${ActivityRows.PER_PAGE} OFFSET $offset", bind
        )
    }
}
