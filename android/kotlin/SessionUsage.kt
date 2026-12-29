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
    private val meter = a.p
    private val cutoff = meter.t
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
        // A retained alias editor can outlive the image that certified a day.
        val period = if (set.segmented || (!set.preview && a.scope == Screen.DAY && a.hour >= 0 &&
            set.from > 0 && set.to - set.from <= 3600L)
        ) {
            val day = Screen.day(set.from)
            ActivityRows.SetOfRows(set.source, Screen.start(day), Screen.start(day + 1),
                set.filter, false).checkedDay(a)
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
        share = if (set.confidence) {
            row.confidence && row.displayShare.isFinite() && set.sameSegments(period) && period.confidence
        } else shareColumn != "NULL" && (row.partialShare || validTotal(row)) &&
            (set.shortWindow || set.sameSegments(period) && ActivityRows.available(a, period))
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

    // Only a checked daily aggregate may span more than one limit. Individual
    // intervals still go through validShare, including in the breakdown.
    private fun validTotal(row: ActivityRows.Row) =
        row.pp in 0.0..set.ceiling.toDouble() && row.origins == 1 && row.origin == "assinatura"

    fun value(row: ActivityRows.Row, metric: Int): Double {
        if (metric == ActivityRows.API_COST) return row.usd
        if (metric == ActivityRows.WEEKLY) {
            if (!share) return Double.NaN
            if (set.confidence) return row.displayShare
            if (total.partialShare) return row.subtotal
            return if (validTotal(row)) row.pp else Double.NaN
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

    val weeklyDetail get() = shareColumn == "pp" && (cutoff > 0 || set.confidence) &&
        set.from > 0 && set.to != Long.MAX_VALUE && (total.partialShare || !total.displayShare.isFinite())

    fun hasIntervalShare(c: Cursor): Boolean {
        if (!share || c.isNull(7)) return false
        // In confidence mode column 7 is the same checked CASE as the aggregate.
        if (set.confidence) return true
        return set.supports(c.getLong(4), c.getLong(5)) &&
            (!weeklyDetail || c.getLong(5) <= cutoff && c.getType(7) in Cursor.FIELD_TYPE_INTEGER..Cursor.FIELD_TYPE_FLOAT) &&
            SessionSheet.validShare(c.getDouble(7), 1, c.getString(8))
    }

    fun intervalConfidence(c: Cursor) = ActivityRows.confidenceLabel(set.confidence,
        set.confidence && !c.isNull(c.getColumnIndexOrThrow("weekly_hint")))

    // Describe what the meter actually shows around this interval. A missing
    // share alone, a long silence or a correction does not prove a renewal.
    fun missingWeekly(c: Cursor): String {
        when (c.getString(8)) {
            "outro provedor" -> return "Outro provedor"
            "assinatura" -> Unit
            else -> return "Origem não confirmada"
        }
        val first = c.getLong(4)
        val last = c.getLong(5)
        if (last > cutoff) return if (c.isNull(7)) "Aguarda leitura" else "Após a última leitura"
        if (!c.isNull(7)) return "Estimativa indisponível"
        if (meter.used.lowerKey(first) == null) return "Sem leitura anterior"
        // A ledger event at the exact sample second closes the preceding block.
        val end = minOf(cutoff, meter.used.ceilingKey(last) ?: last)
        for (after in meter.breaks.subSet(first, true, end, true)) {
            val before = meter.used.lowerKey(after) ?: continue
            if (after - before > Pace.MAX_GAP) return "Lacuna nas leituras"
            if (ActivityRows.renewal(meter, before, after)) return "Sem estimativa · renovação"
        }
        return "Sem estimativa semanal"
    }

    @JvmOverloads fun intervals(db: SQLiteDatabase, offset: Int, part: Part?, byPerson: Boolean, gapsOnly: Boolean = false): Cursor {
        var match = scope
        var bind = args
        if (gapsOnly) {
            require(weeklyDetail)
            match += " AND ${set.weeklyGap(cutoff)}"
        }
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
        val amount = if (set.confidence) set.displayShare(cutoff) else shareColumn
        val marker = if (set.confidence) ",weekly_hint" else ""
        return db.rawQuery(
            "SELECT a,id,k,${set.model},${set.first},${set.last},$actorColumn,$amount,$fields$marker$match" +
                " ORDER BY 5 DESC,6 DESC,1,2,4,rowid LIMIT ${ActivityRows.PER_PAGE} OFFSET $offset", bind
        )
    }
}
