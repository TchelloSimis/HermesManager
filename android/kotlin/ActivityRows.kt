package br.com.tchello.pace

import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import java.util.TreeSet
import java.util.regex.Pattern

/** Each ranking uses a single accounting source. Assistant events are not calls. */
object ActivityRows {
    @JvmField val FIELDS = arrayOf("calls", "inp", "outp", "rd", "wr", "reason")
    @JvmField val LABELS = arrayOf("Chamadas", "Entrada sem cache", "Saída", "Cache lido", "Cache gravado", "Raciocínio")
    @JvmField val METRICS = arrayOf(
        "Chamadas", "Entrada sem cache", "Tokens de saída", "Cache lido", "Cache gravado",
        "Raciocínio", "Registros do assistente"
    )
    const val EVENTS = 6
    const val WEEKLY = 7
    const val API_COST = 8 // append: IDs are persisted
    private const val SHORT_METRIC = "short_usage_metric"
    const val PER_PAGE = 18
    private const val OUTPUT = 2
    private const val CALLS = 0
    private const val PREVIEW = 3
    private val priority = intArrayOf(OUTPUT, CALLS, 1, 3, 4, 5)

    @JvmStatic fun compact(n: Long): String {
        if (n < 10000) return count(n)
        val factor = when {
            n < 999950 -> 1e3
            n < 999950000 -> 1e6
            else -> 1e9
        }
        val scaled = Math.round(n * 10.0 / factor) / 10.0
        val unit = when (factor) {
            1e3 -> "mil"
            1e6 -> if (scaled == 1.0) "milhão" else "milhões"
            else -> if (scaled == 1.0) "bilhão" else "bilhões"
        }
        val format = if (scaled == Math.floor(scaled)) "%,.0f" else "%,.1f"
        return String.format(Main.PT, format, scaled) + "\u00a0" + unit
    }

    @JvmStatic fun name(agent: String?): String =
        if (agent.isNullOrEmpty()) "Agente não informado" else agent.replaceFirstChar { it.uppercaseChar() }

    @JvmStatic fun key(a: String, id: String) = "local_name:$a:$id"

    // Reject the entire label rather than displaying even a fragment of a credential.
    private val privateLabel = Pattern.compile(
        """(?iu)(?:https?://|www\.|(?:senha|password|passwd|secret|api[_ -]?key|token|authorization|cookie|bearer|chave privada)\s*[:= ]\s*\S+|""" +
            """(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-|AKIA|AIza)[\w-]{8,}|[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}|""" +
            """[\w-]{30,}|(?:\d[ ()+.-]*){10,}|-----BEGIN|eyJ[\w-]+\.[\w-]+\.|[\r\n])"""
    )
    private val controls = Regex("""[\p{Cc}\p{Cf}]""")
    private val whitespace = Regex("""\s+""")

    @JvmStatic fun safe(raw: String?): String {
        if (raw == null || raw.length > 512 || privateLabel.matcher(raw).find()) return ""
        val cleaned = raw.replace(controls, "").trim().replace(whitespace, " ")
        return if (raw != cleaned && privateLabel.matcher(cleaned).find()) "" else cleaned
    }

    @JvmStatic fun alias(a: Main, agent: String, id: String): String {
        val key = key(agent, id)
        // A recreation can render a row while commit() is still waiting for disk.
        val draft = a.reading.editor
        if (draft != null && draft.receipt != null && draft.key == key && draft.epoch == a.s.epoch &&
            draft.provider == a.s.planProvider) return draft.original
        return safe(a.s.pref.getString(key, ""))
    }
    @JvmStatic fun label(a: Main, agent: String, id: String) =
        alias(a, agent, id).ifEmpty { safe(a.s.title(agent, id)) }
    @JvmStatic fun channel(a: Main, agent: String, id: String) = safe(a.s.channel(agent, id))
    @JvmStatic fun count(n: Long): String = String.format(Main.PT, "%,d", n)

    @JvmStatic fun exists(db: SQLiteDatabase, table: String): Boolean =
        DatabaseUtils.longForQuery(db, "SELECT count(*) FROM sqlite_master WHERE type IN ('table','view') AND name=?", arrayOf(table)) > 0 &&
            DatabaseUtils.longForQuery(db, "SELECT EXISTS(SELECT 1 FROM $table)", null) != 0L

    @JvmStatic fun accounting(db: SQLiteDatabase) = when {
        exists(db, "ledger") -> "ledger"
        exists(db, "detail") -> "detail"
        else -> ""
    }

    @JvmStatic fun assistant(db: SQLiteDatabase) = when {
        exists(db, "archive") -> "archive"
        exists(db, "act") -> "act"
        else -> ""
    }

    // Stop at the second distinct profile. Models and delegates are not profiles.
    @JvmStatic fun agentMode(db: SQLiteDatabase, table: String, from: Long, to: Long): Int {
        if (table.isEmpty()) return -1
        val rows = SetOfRows(table, from, to, 1, false)
        return db.rawQuery("SELECT DISTINCT a${rows.where} LIMIT 2", rows.args).use { c ->
            when {
                !c.moveToFirst() -> -1
                c.moveToNext() -> 1
                else -> 0
            }
        }
    }

    @JvmStatic fun multipleAgents(a: Main, from: Long, to: Long): Boolean {
        val db = a.s.db
        if (a.metric != EVENTS) {
            val source = accounting(db)
            // Match the prospective Agentes page, not the outgoing day or hour.
            val mode = agentMode(db, source, from, to)
            if (mode >= 0 || a.metric in 0..API_COST) return mode == 1
        }
        return from != 0L && agentMode(db, assistant(db), from, to) == 1
    }

    class SetOfRows private constructor(
        @JvmField val source: String, @JvmField val from: Long, @JvmField val to: Long,
        @JvmField val filter: Int, @JvmField val preview: Boolean,
        private val hourly: Boolean, @JvmField val shortWindow: Boolean, hasShortShare: Boolean,
        private val segments: WeeklySegments? = null,
        private val display: WeeklyDisplay? = null
    ) {
        constructor(name: String, from: Long, to: Long, type: Int, home: Boolean) :
            this(name, from, to, type, home, false, false, false)

        companion object {
            // Without a schema check the only safe fallback is counters.
            @JvmStatic @JvmOverloads fun shortWindow(source: String, from: Long, until: Long, hasShortShare: Boolean = false) =
                SetOfRows(source, from, until, 0, true, false, true, hasShortShare)
        }

        @JvmField val events = source == "archive" || source == "act"
        @JvmField val ledger = source == "ledger"
        @JvmField val shareColumn = when {
            !ledger -> null
            !shortWindow -> "pp"
            hasShortShare -> "short_pp"
            else -> null
        }
        @JvmField val first = if (ledger) "first_at" else "t"
        @JvmField val last = if (ledger) "last_at" else "t"
        @JvmField val model = if (source == "act") "'Sem modelo'" else "coalesce(nullif(model,''),'Sem modelo')"
        @JvmField val group = when (filter) { 1 -> "a"; 3 -> model; else -> "a,id,k" }
        @JvmField val where: String
        @JvmField val args: Array<String>
        // Each paged list owns its own sequence of duplicate titles.
        @JvmField val fallbackCounts: MutableMap<String, Int> = HashMap()

        init {
            val kind = when (filter) { 0 -> " AND k='chat'"; 2 -> " AND k='rotina'"; else -> "" }
            val match = if (from == 0L && to == 1L) {
                args = emptyArray()
                "t=0"
            } else {
                args = arrayOf(from.toString(), to.toString())
                if (!ledger) "t>=? AND t<?" else buildString {
                    append("first_at>=? AND last_at>=first_at AND last_at<?")
                    if (to == Long.MAX_VALUE) append(" AND t>0")
                    if (hourly) append(" AND span='hour' AND t>0")
                }
            }
            where = " FROM $source WHERE $match$kind"
        }

        // Same interval and schema check as the chat list, especially on 5 h.
        internal fun routines() = SetOfRows(source, from, to, 2, preview, false, shortWindow, shareColumn != null)

        // A retained editor needs the predicate, not the page's list of titles.
        internal fun predicate() = SetOfRows(source, from, to, filter, preview, hourly, shortWindow, shareColumn != null, segments, display)

        fun hour(index: Int): SetOfRows {
            val at = from + index * 3600L
            return SetOfRows(source, at, minOf(at + 3600, to), filter, false, true, shortWindow, shareColumn != null, segments, display)
        }

        internal fun checkedDay(a: Main): SetOfRows {
            if (!ledger || shortWindow || hourly || from <= 0 || to == Long.MAX_VALUE) return this
            val proof = if (!preview && a.scope == Screen.DAY && to - from == Pace.DAY) weeklySegments(a, this) else null
            val strict = if (proof == null) this else SetOfRows(source, from, to, filter, preview, false, false, false, proof)
            if (a.s.planProvider != "codex" || !hasConfidence(a.s.db)) return strict
            return SetOfRows(source, from, to, filter, preview, false, false, false, proof,
                WeeklyDisplay(a.p.t, available(a, strict)))
        }

        internal val confidence get() = display != null
        internal val metered get() = display?.metered ?: true
        // A prediction may lie beyond the last reading or in an unclosed reset.
        // Never use it to confer support on an unrelated, unverified pp.
        internal fun displayShare(cutoff: Long): String {
            val strict = if (display?.metered == true) known(cutoff) else "0"
            return "CASE WHEN $HINT THEN weekly_hint WHEN weekly_hint IS NULL AND $strict THEN pp END"
        }

        internal val segmented get() = segments != null
        internal fun sameSegments(period: SetOfRows) = segments == period.segments
        internal val ceiling get() = segments?.ceiling ?: 100
        internal fun supports(first: Long, last: Long) = segments?.ranges?.any { first in it && last in it } ?: true
        internal fun known(cutoff: Long) = knownWeekly(cutoff) + when {
            segments == null -> ""
            segments.ranges.isEmpty() -> " AND 0"
            else -> segments.ranges.joinToString(" ", " AND CASE ", " ELSE 0 END") {
                "WHEN first_at>=${it.first} AND last_at<=${it.last} THEN 1"
            }
        }

        internal fun weeklyGap(cutoff: Long) =
            if (confidence) "(${displayShare(cutoff)}) IS NULL AND NOT coalesce((${pendingWeekly(cutoff)}),0)"
            else "NOT coalesce((${known(cutoff)}) OR (${pendingWeekly(cutoff)}),0)"

        @JvmOverloads fun hoursSql(cutoff: Long = 0): String {
            // Unplaceable intervals count towards the day, never an individual bar.
            val slot = "($first-$from)/3600"
            val bucket = if (ledger) "CASE WHEN span='hour' AND t>0 AND $slot=(last_at-$from)/3600 THEN $slot ELSE -1 END" else slot
            return "${select(cutoff)},$bucket AS slot$where GROUP BY slot"
        }

        @JvmOverloads fun select(cutoff: Long = 0) = buildString {
            append("SELECT min(a),min(id),min(k),min($model),min($first),max($last),count(*)")
            for (field in FIELDS) {
                val x = if (!events) field else if (field == "calls") "n" else "NULL"
                append(",sum($x),count($x)")
            }
            append(",count(distinct $model)")
            append(if (events) ",'',0" else ",min(origin),count(distinct origin)")
            append(",count(distinct a),count(distinct id)")
            // Column 24 must stay NULL when even one component is unknown.
            val x = shareColumn
            if (x != null) {
                val valid = if (segmented) known(if (cutoff > 0) cutoff else Long.MAX_VALUE)
                    else "origin='assinatura' AND typeof($x) IN ('integer','real') AND $x BETWEEN 0 AND 100"
                append(",CASE WHEN min(CASE WHEN $valid THEN 1 ELSE 0 END)=1")
                append(" AND sum($x)<=$ceiling THEN sum($x) END")
            } else append(",NULL")
            append(if (events) ",NULL AS api_usd" else ",${ApiCost.aggregate} AS api_usd")
            // Display only. Keep column 24 strict for charts and reconciliation.
            if (display != null) {
                val at = display.cutoff
                val share = displayShare(at)
                append(",sum($share),$at,count($share)")
                append(",count(CASE WHEN weekly_hint IS NULL AND ${pendingWeekly(at)} THEN 1 END)")
                append(",count(CASE WHEN $HINT THEN 1 END) AS hint_count")
            } else if (ledger && !shortWindow && cutoff > 0) {
                val known = known(cutoff)
                val sum = "sum(CASE WHEN $known THEN pp END)"
                append(",CASE WHEN $sum<=$ceiling THEN $sum END")
                append(",$cutoff,count(CASE WHEN $known THEN 1 END)")
                append(",count(CASE WHEN ${pendingWeekly(cutoff)} THEN 1 END)")
            } else append(",NULL,0,0,0")
        }

        fun rowMatch() = when (filter) {
            1 -> " AND a=?"
            3 -> " AND $model=?"
            else -> " AND a=? AND id=? AND k=?"
        }

        fun rowArgs(row: Row): Array<String> = when (filter) {
            1 -> args + row.agent
            3 -> args + row.model
            else -> args + arrayOf(row.agent, row.id, row.kind)
        }

        @JvmOverloads fun rank(metric: Int, offset: Int, limit: Int, cutoff: Long = 0): String {
            val order = when {
                events -> 8
                metric == WEEKLY && confidence -> 27
                metric == WEEKLY -> 25
                metric == API_COST -> 26
                else -> 8 + metric * 2
            }
            return "${select(cutoff)}$where GROUP BY $group ORDER BY $order DESC,8 DESC,6 DESC,1,2,3,4 LIMIT $limit OFFSET $offset"
        }
    }

    class Row(c: Cursor) {
        @JvmField val agent = c.getString(0).orEmpty()
        @JvmField val id = c.getString(1).orEmpty()
        @JvmField val kind = c.getString(2).orEmpty()
        @JvmField val model = c.getString(3).orEmpty()
        @JvmField val first = c.getLong(4)
        @JvmField val last = c.getLong(5)
        @JvmField val n = c.getLong(6)
        @JvmField val values = LongArray(6) { c.getLong(7 + it * 2) }
        @JvmField val known = LongArray(6) { c.getLong(8 + it * 2) }
        @JvmField val models = c.getInt(19)
        @JvmField val origin = c.getString(20).orEmpty()
        @JvmField val origins = c.getInt(21)
        @JvmField val agents = c.getInt(22)
        @JvmField val roots = c.getInt(23)
        @JvmField val pp = if (c.isNull(24)) Double.NaN else c.getDouble(24)

        @JvmField val usd = if (c.isNull(25)) Double.NaN else c.getDouble(25)

        val subtotal = if (c.isNull(26)) Double.NaN else c.getDouble(26)
        private val hintCount = c.getColumnIndex("hint_count").let { if (it < 0) -1L else c.getLong(it) }
        val confidence get() = hintCount >= 0
        val provisional get() = hintCount > 0
        val displayShare get() = if (confidence || !pp.isFinite()) subtotal else pp
        val partialShare get() = subtotal.isFinite() && if (confidence) estimated < n else !pp.isFinite()
        private val cutoff = c.getLong(27)
        private val estimated = c.getLong(28)
        private val pending = c.getLong(29)
        // Count ledger intervals, not calls or percentage points. A later pending
        // interval must never turn an earlier gap into a supported prefix.
        val weeklyGaps = if (confidence || cutoff > 0) n - estimated - pending else 0L
        val waiting get() = pending > 0 && pending == n
        fun weeklyCoverage(): String {
            if (waiting) return "Aguarda leitura"
            if (weeklyGaps == 0L || n == 1L) return ""
            val coverage = "${count(estimated)} de ${count(n)} intervalos"
            return when (pending) {
                0L -> coverage
                1L -> "$coverage · 1 pendente"
                else -> "$coverage · ${count(pending)} pendentes"
            }
        }
        fun shareCoverage(a: Main) = when {
            !partialShare -> ""
            !provisional && cutoff > 0 && weeklyGaps == 0L -> "até ${a.date(cutoff, "HH:mm")}"
            else -> "parcial"
        }
        fun displayLabel(a: Main): String {
            if (!displayShare.isFinite()) return if (waiting) "Aguarda leitura" else "—"
            val number = weekly(a, displayShare)
            val coverage = shareCoverage(a)
            return if (coverage.isEmpty()) number else "$number $coverage"
        }
        fun subtotalLabel(a: Main) = displayLabel(a)

        fun metric(chosen: Int): Int {
            if (chosen in 0 until EVENTS) return chosen
            return priority.firstOrNull { values[it] > 0 } ?: priority.firstOrNull { known[it] > 0 } ?: CALLS
        }

        fun value(metric: Int, shortForm: Boolean): String {
            if (known[metric] == 0L) return "—"
            val str = if (shortForm) compact(values[metric]) else count(values[metric])
            return if (known[metric] < n) "$str parcial" else str
        }

        fun modality() = when {
            origins > 1 -> "$origins origens"
            origin == "não confirmado" -> "origem incerta"
            else -> origin
        }
        fun models() = if (models > 1) "$models modelos" else model

        fun title(a: Main, source: SetOfRows): String {
            if (source.filter == 1) return name(agent)
            if (source.filter == 3) return model
            val custom = label(a, agent, id)
            if (custom.isNotEmpty()) return custom
            val place = channel(a, agent, id)
            val generic = kind == "chat" && (place.isEmpty() || place.equals("Conversa", true))
            var who = when {
                generic -> "Conversa"
                place.isNotEmpty() -> "$place · ${name(agent)}"
                kind == "rotina" -> "Rotina · ${name(agent)}"
                else -> name(agent)
            }
            if (first > 0) {
                val multi = generic || source.preview || source.to - source.from > 86400
                who += " · " + a.date(first, if (multi) "dd/MM HH:mm" else "HH:mm")
                if (!multi && last / 60 > first / 60 && source.ledger) who += "–" + a.date(last, "HH:mm")
            } else if (generic || place.isEmpty()) who += " · sem horário"
            return who
        }
    }

    @JvmStatic fun totals(a: Main, set: SetOfRows): Row? {
        if (set.source.isEmpty()) return null
        return a.s.db.rawQuery(set.select(a.p.t) + set.where, set.args).use { c ->
            if (c.moveToFirst() && c.getLong(6) > 0) Row(c) else null
        }
    }

    @JvmStatic fun apply(a: Main, metric: Int) {
        a.metric = metric
        a.s.pref.edit().putInt("usage_metric", metric).apply()
        a.show()
    }

    @JvmStatic fun link(a: Main, label: String, tap: Runnable): TextView =
        PaceUI.weight(a.label(label, 14, a.accent), 550).also {
            it.minimumWidth = a.dp(48)
            SessionViews.action(it)
            a.touch(it, Color.TRANSPARENT, 12, tap)
        }

    internal fun link(a: Main, label: String, @DrawableRes mark: Int, tap: Runnable): TextView =
        link(a, label, tap).also { PaceUI.endIcon(a, it, mark) }

    @JvmStatic fun options(a: Main, source: SetOfRows, total: Row?, hasArchive: Boolean, shares: Boolean) {
        val body = a.box(false)
        val current = if (source.shortWindow) a.s.pref.getInt(SHORT_METRIC, -1) else a.metric
        for (i in intArrayOf(-1, WEEKLY, API_COST, OUTPUT, 1, CALLS, 3, 4, 5, EVENTS)) {
            if (i != current && ((i == EVENTS && !hasArchive) || (i == WEEKLY && !shares))) continue
            val selected = i == current
            val title = when {
                i < 0 -> "Automático"
                i == WEEKLY && source.shortWindow -> "Uso de 5 h estimado"
                else -> unitName(i)
            }
            val label = PaceUI.weight(a.label(title, 16, if (selected) a.accent else a.fg), if (selected) 620 else 400)
            val preview = when {
                total == null -> null
                i == EVENTS && source.events -> total.value(CALLS, true)
                source.events -> null
                i in 0 until EVENTS -> total.value(i, true)
                i == API_COST && total.usd.isFinite() -> ApiCost.usd(total.usd)
                i == WEEKLY && (shares || total.waiting) -> total.displayLabel(a)
                else -> null
            }
            val line = if (preview != null) {
                val amount = a.label(preview, 14, a.muted)
                amount.contentDescription = when {
                    preview == "—" -> "Sem dados"
                    i in 0 until EVENTS -> total?.value(i, false)
                    i == EVENTS -> total?.value(CALLS, false)
                    else -> preview
                }
                SessionViews.pair(a, label, amount)
            } else a.box(false).apply { addView(label, -1, -2) }
            SessionViews.action(line)
            line.isScreenReaderFocusable = true
            line.tag = "usage-option-$i"
            line.isSelected = selected
            line.setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(4))
            a.touch(line, if (selected) a.soft else Color.TRANSPARENT, 16) {
                a.dialog?.dismiss()
                if (source.shortWindow) {
                    a.s.pref.edit().putInt(SHORT_METRIC, i).apply()
                    a.show()
                } else apply(a, i)
            }
            body.addView(line, -1, -2)
        }
        PaceUI.sheet(a, "Ordenar por", body)
    }

    private data class WeeklyDisplay(val cutoff: Long, val metered: Boolean)
    private const val HINT = "origin='assinatura' AND k IN ('chat','rotina') AND calls>0 AND " +
        "typeof(weekly_hint) IN ('integer','real') AND weekly_hint>0 AND weekly_hint<=100 AND " +
        "(pp IS NULL OR pp=weekly_hint)"

    // A migrated column alone does not certify a legacy image.
    internal fun hasConfidence(db: SQLiteDatabase): Boolean {
        val column = db.rawQuery("PRAGMA table_info(ledger)", null).use { c ->
            val name = c.getColumnIndexOrThrow("name")
            while (c.moveToNext()) if (c.getString(name) == "weekly_hint") return@use true
            false
        }
        if (!column) return false
        if (DatabaseUtils.longForQuery(db, "SELECT count(*) FROM sqlite_master WHERE type='table' AND name='weekly_capability'", null) > 0L &&
            DatabaseUtils.longForQuery(db, "SELECT count(*) FROM weekly_capability WHERE single=1", null) > 0L) return true
        return DatabaseUtils.longForQuery(db, "SELECT EXISTS(SELECT 1 FROM ledger WHERE $HINT)", null) != 0L
    }

    private fun knownWeekly(cutoff: Long) =
        "origin='assinatura' AND typeof(pp) IN ('integer','real') AND pp BETWEEN 0 AND 100 AND last_at<=$cutoff"

    private fun pendingWeekly(cutoff: Long) = "origin='assinatura' AND pp IS NULL AND last_at>$cutoff"

    internal fun renewal(p: Pace, before: Long, after: Long): Boolean {
        val old = p.deadline(before) ?: return false
        val next = p.deadline(after) ?: return false
        return old > before && next > maxOf(old, after) &&
            (old <= after || p.used[after] == 0.0 && p.used.getValue(before) > 0)
    }

    private data class WeeklySegments(val ranges: List<LongRange> = emptyList(), val ceiling: Int = 0)

    // Check only vetoed days and amounts above one window. A range is (base,end];
    // never apportion an interval across a gap, correction or renewal.
    private fun weeklySegments(a: Main, set: SetOfRows): WeeklySegments? {
        val p = a.p
        if (p.used.size < 2 || (p.breaks.ceiling(set.from) ?: Long.MAX_VALUE) >= set.to) return null
        val sql = " FROM ledger WHERE first_at>=?1 AND first_at<?2 AND last_at>=first_at AND last_at<?2 AND ${knownWeekly(p.t)}"
        if (weeklyPeriod(p, set)) {
            a.s.db.rawQuery("SELECT sum(pp)$sql", set.args).use { c ->
                if (!c.moveToFirst() || c.isNull(0) || c.getDouble(0) <= 100) return null
            }
        }
        // A gap splits comparable readings but never replenishes the budget.
        // Include all roots, routines and dates in the overlapping cycles.
        val resets = p.breaks.filterTo(TreeSet()) { renewal(p, p.used.lowerKey(it), it) }
        val from = resets.floor(set.from) ?: p.used.firstKey()
        val until = resets.ceiling(set.to) ?: (p.t + 1)
        val args = arrayOf(from.toString(), until.toString())
        val amounts = mutableMapOf<Long, Double>()
        fun end(base: Long) = p.used.lowerKey(p.breaks.higher(base) ?: (p.t + 1)) ?: base
        a.s.db.rawQuery("SELECT first_at,last_at,pp$sql", args).use { c ->
            while (c.moveToNext()) {
                val first = c.getLong(0)
                val base = p.breaks.lower(first) ?: p.used.firstKey()
                if (first <= base || c.getLong(1) > end(base)) continue
                amounts[base] = (amounts[base] ?: 0.0) + c.getDouble(2)
            }
        }
        val ranges = mutableListOf<LongRange>()
        val spent = mutableMapOf<Long, Double>()
        for ((base, amount) in amounts) {
            val last = end(base)
            if ((p.deadline(base) ?: 0L) <= last) continue
            val cycle = resets.floor(base) ?: from
            val total = (spent[cycle] ?: 0.0) + amount
            if (total > 100 || !(amount <= p.span(base, last))) return WeeklySegments()
            spent[cycle] = total
            if (last >= set.from && base < set.to) ranges.add(base + 1..last)
        }
        return WeeklySegments(ranges, 100 * spent.size)
    }

    @JvmStatic fun available(a: Main, set: SetOfRows): Boolean {
        if (set.shareColumn == null || set.from <= 0 || set.to == Long.MAX_VALUE || set.to <= set.from) return false
        if (!set.shortWindow && !weeklyPeriod(a.p, set)) return false
        if (!set.shortWindow) {
            val sql = "SELECT sum(pp)${set.where} AND ${set.known(a.p.t)}"
            return a.s.db.rawQuery(sql, set.args).use { it.moveToFirst() && !it.isNull(0) && it.getDouble(0) <= set.ceiling }
        }
        return a.s.db.rawQuery(set.rank(WEEKLY, 0, 1), set.args).use { it.moveToFirst() && !it.isNull(24) }
    }

    private fun weeklyPeriod(p: Pace, set: SetOfRows): Boolean {
        if (p.t == 0L) return false
        val first = p.used.ceilingKey(set.from) ?: return false
        val last = p.used.floorKey(set.to - 1) ?: return false
        if (first > last || p.used.size < 2) return false
        if (set.segmented) return true
        // The ledger stores independently attributed percentage points.
        // A reset splits meter deltas, not the calendar day's ranked rows.
        // Never derive a delta by subtracting readings across the boundary.
        if (first < Screen.cycle(p) && p.breaks.subSet(first, false, last, true).any {
            // Calendar-only coverage (e.g. frequent readings at the cap)
            // must not suppress a verified historical ledger share. Keep
            // the same-deadline guard for a true interruption or correction.
            p.deadline(it - 1) == p.deadline(it) && p.interruption(it - 1, it, p.t) != null
        }) return false
        return true
    }

    @JvmStatic fun weekly(a: Main, pp: Double) =
        if (pp > 0 && pp < .05 || pp > 99.95 && pp < 100) a.percent(pp) else a.number(pp) + "%"
    @JvmStatic fun delta(a: Main): Double {
        val p = a.p
        val start = Screen.cycle(p)
        return if (p.t > start) p.span(start, p.t) else Double.NaN
    }
    @JvmStatic fun deltaLabel(a: Main): String {
        val n = delta(a)
        return when {
            n.isFinite() -> "${weekly(a, n)} desde a primeira leitura"
            a.p.t == Screen.cycle(a.p) -> "Saldo · ${a.number(a.p.left)}%"
            else -> "Leituras parciais"
        }
    }

    private fun unitName(metric: Int): String = when (metric) {
        -1 -> "Métrica automática"
        WEEKLY -> "Uso semanal estimado"
        API_COST -> ApiCost.LABEL
        else -> METRICS[metric]
    }

    // Resolve once for the period; choosing an hour must not rerun the automatic choice.
    class Selection private constructor(a: Main, from: Long, until: Long, preview: Boolean, shortWindow: Boolean, group: Int) {
        constructor(a: Main, from: Long, until: Long, preview: Boolean) : this(a, from, until, preview, false, if (preview) 0 else a.group)

        companion object {
            internal fun forGroup(a: Main, from: Long, until: Long, group: Int) = Selection(a, from, until, false, false, group)
            @JvmStatic fun shortWindow(a: Main, from: Long, until: Long) = Selection(a, from, until, true, true, 0)
        }

        @JvmField val period: SetOfRows
        @JvmField val total: Row?
        @JvmField val shares: Boolean
        @JvmField val hasArchive: Boolean
        @JvmField val metric: Int
        @JvmField val unit: String
        @JvmField val hours: Array<Row?>
        @JvmField var untimed = false
        @JvmField var partial = false
        @JvmField var plottable = false

        init {
            val db = a.s.db
            val source = accounting(db)
            if (shortWindow) {
                val hasShortShare = source == "ledger" && db.rawQuery("PRAGMA table_info(ledger)", null).use { c ->
                    val name = c.getColumnIndexOrThrow("name")
                    while (c.moveToNext()) if (c.getString(name) == "short_pp") return@use true
                    false
                }
                period = SetOfRows.shortWindow(source, from, until, hasShortShare)
                total = totals(a, period)
                shares = available(a, period)
                hasArchive = false
                // A measured zero is still a reading. Never mix units between conversations.
                val chosen = a.s.pref.getInt(SHORT_METRIC, -1)
                metric = when {
                    chosen in 0..API_COST && chosen != EVENTS -> chosen
                    shares && total?.pp?.isFinite() == true -> WEEKLY
                    total?.usd?.isFinite() == true -> API_COST
                    total != null && total.known[OUTPUT] == 0L && total.known[CALLS] > 0 -> CALLS
                    else -> OUTPUT
                }
            } else {
                val archive = if (from == 0L) "" else assistant(db)
                hasArchive = archive.isNotEmpty()
                val data = SetOfRows(source, from, until, group, preview).checkedDay(a)
                val counters = totals(a, data)
                shares = if (data.confidence) counters?.displayShare?.isFinite() == true else available(a, data)
                val manual = a.metric in 0..API_COST
                val events = a.metric == EVENTS || (!manual && hasArchive && counters == null)
                period = if (events) SetOfRows(archive, from, until, group, preview) else data
                total = if (events) totals(a, period) else counters
                metric = when {
                    manual -> a.metric
                    total == null -> -1
                    events -> EVENTS
                    // An explicitly provisional number is useful immediately. This
                    // choice never feeds a prediction into the hourly meter bars.
                    shares && (total.provisional || data.metered && total.pp.isFinite()) -> WEEKLY
                    total.usd.isFinite() -> API_COST
                    else -> total.metric(-1)
                }
            }
            unit = if (shortWindow && metric == WEEKLY) "Uso de 5 h estimado" else unitName(metric)
            hours = arrayOfNulls(if (!preview && a.scope == Screen.DAY) ((until - from + 3599) / 3600).toInt() else 0)
            if (hours.isNotEmpty() && total != null) {
                a.s.db.rawQuery(period.hoursSql(a.p.t), period.args).use { c ->
                    while (c.moveToNext()) {
                        val slot = c.getInt(c.getColumnIndexOrThrow("slot"))
                        if (slot !in hours.indices) {
                            untimed = true
                            continue
                        }
                        val row = Row(c)
                        hours[slot] = row
                        if (amount(row).isFinite()) plottable = true
                        if (partial(row)) partial = true
                    }
                }
            }
        }

        fun column() = if (metric == EVENTS) CALLS else metric
        fun partial(r: Row?) = r != null && metric in 0..EVENTS && r.known[column()] in 1L until r.n

        fun amount(r: Row?): Double = when {
            r == null || metric < 0 -> Double.NaN
            metric == WEEKLY -> if (shares && period.metered) r.pp else Double.NaN
            metric == API_COST -> r.usd
            r.known[column()] == 0L -> Double.NaN
            else -> r.values[column()].toDouble()
        }

        fun value(a: Main, r: Row?, shortForm: Boolean): String = when {
            metric == WEEKLY && r != null && r.confidence -> r.displayLabel(a)
            metric == WEEKLY && r?.waiting == true -> "Aguarda leitura"
            metric == WEEKLY && shares && r?.partialShare == true -> r.subtotalLabel(a)
            r == null || !amount(r).isFinite() -> "—"
            metric == WEEKLY -> weekly(a, r.pp)
            metric == API_COST -> ApiCost.usd(r.usd)
            else -> r.value(column(), shortForm)
        }

        fun description(a: Main, r: Row?): String {
            if (metric == WEEKLY && r != null && (r.confidence || r.waiting || shares && r.partialShare)) {
                val amount = value(a, r, false)
                return if (amount == "—") "Sem dados · $unit" else "$amount · $unit"
            }
            if (!amount(r).isFinite()) return "Sem dados · $unit"
            return value(a, r, false).removeSuffix(" parcial") + " $unit" + if (partial(r)) ", soma parcial" else ""
        }
    }

    @JvmStatic fun show(a: Main, from: Long, until: Long, preview: Boolean) = show(a, Selection(a, from, until, preview))

    @JvmStatic fun show(a: Main, s: Selection): Boolean {
        if (s.period.shortWindow) return showShort(a, s)
        val list = a.body
        val selected = a.hour in s.hours.indices
        val set = if (selected) s.period.hour(a.hour) else s.period
        val all = if (selected) s.hours[a.hour] else s.total
        val percent = s.metric == WEEKLY
        if (set.preview) {
            val heading = a.box(true)
            heading.tag = "cycle-card"
            val title = a.label("Conversas", if (a.large()) 18 else 21, a.fg)
            title.isAccessibilityHeading = true
            a.flex(heading, title)
            val more = link(a, "Ver tudo", R.drawable.ic_chevron_end) {
                a.scope = Screen.CYCLE
                a.group = 0
                a.hour = -1
                a.reading.fromTop(1)
                a.pos[1] = 0
                a.go(1)
            }
            more.contentDescription = "Ver toda a atividade do ciclo"
            heading.addView(more)
            list.addView(heading, -1, -2)
            if (all != null) {
                val caption = if (percent) "Uso estimado do limite semanal" else s.unit
                list.addView(a.label(caption, 14, a.muted), -1, -2)
            }
        } else filters(a, list, set, all, s)

        // Unpriced and unattributed rows are still inspectable in manual mode.
        val available = percent || s.metric == API_COST || s.amount(all).isFinite()
        if (all == null || !available) {
            val reason = when {
                all != null -> "Métrica não informada"
                set.preview -> "Sem registros no ciclo"
                else -> "Sem registros"
            }
            list.addView(a.label(reason, 15, a.muted), -1, -2)
        } else {
            if (percent && !all.waiting && (!s.shares || !all.displayShare.isFinite())) {
                val note = if (!s.shares) "Ainda sem estimativas para este período." else "Estimativas parciais"
                list.addView(a.label(note, 14, a.muted), -1, -2)
            }
            if (s.metric == API_COST && !all.usd.isFinite()) list.addView(a.label("— Sem preço ou dados suficientes", 14, a.muted), -1, -2)
            render(a, list, set, s, 0, list.childCount)
            if (!set.preview) {
                list.addView(link(a, "Totais do período", R.drawable.ic_chevron_end) {
                    TotalsSheet(a, set, all, s.metric, s.shares).show()
                }.apply { contentDescription = "Totais do período" }, -1, -2)
            }
        }
        return all != null && available
    }

    private fun filters(a: Main, list: LinearLayout, set: SetOfRows, all: Row?, s: Selection) {
        val metric = link(a, s.unit, R.drawable.ic_expand_more) { options(a, set, all, s.hasArchive, s.shares) }
        metric.tag = "usage-metric"
        metric.contentDescription = "Ordenar por: ${s.unit}"
        val value = s.value(a, all, true)
        val total = PaceUI.weight(a.label(value, 16, a.fg), 600)
        total.tag = "usage-total"
        total.contentDescription = s.description(a, all)
        total.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        total.setPadding(a.dp(12), 0, 0, 0)
        fun width(v: TextView): Int {
            v.measure(0, 0)
            return v.measuredWidth
        }
        val room = a.dp(a.width() - 56)
        val stack = width(metric) + width(total) > room
        val controls = a.box(!stack)
        if (stack) controls.addView(metric, -1, -2) else a.flex(controls, metric)
        controls.addView(total, if (stack) -1 else -2, -2)
        list.addView(controls, -1, -2)
        if (s.metric == WEEKLY && s.shares && all?.partialShare == true && all.weeklyGaps > 0) {
            list.addView(a.label(all.weeklyCoverage(), 14, a.muted), -1, -2)
        }
    }

    /** [from, until), in Unix seconds. Neither reads nor writes the activity filters. */
    @JvmStatic fun shortRanking(a: Main, from: Long, until: Long) {
        if (from <= 0 || until <= from) return
        showShort(a, Selection.shortWindow(a, from, until))
    }

    private fun showShort(a: Main, s: Selection): Boolean {
        val list = a.body
        val from = s.period.from
        val end = s.period.to - 1
        val firstDay = Screen.day(from)
        val lastDay = Screen.day(end)
        val title = a.label("Conversas", 20, a.fg)
        title.isAccessibilityHeading = true
        val units = link(a, s.unit, R.drawable.ic_expand_more) { options(a, s.period, s.total, false, s.shares) }.apply {
            tag = "short-unit"
            contentDescription = "Ordenar por: ${s.unit}"
        }
        title.measure(0, 0)
        units.measure(0, 0)
        val stack = title.measuredWidth + units.measuredWidth > a.dp(a.width() - 56)
        val heading = a.box(!stack)
        heading.tag = "short-ranking"
        if (stack) heading.addView(title, -1, -2) else a.flex(heading, title)
        val total = s.total
        if (total != null) heading.addView(units, if (stack) -1 else -2, -2)
        list.addView(heading, -1, -2)
        val period = "${a.date(from, "HH:mm")}–${a.date(end, "HH:mm")}"
        list.addView(a.label(period, 14, a.muted), -1, -2)
        if (total == null) {
            list.addView(a.label("Sem conversas no período", 15, a.muted), -1, -2)
        } else {
            val note = when {
                s.metric == WEEKLY && !s.shares -> "Estimativa de 5 h indisponível"
                s.metric == WEEKLY && !total.pp.isFinite() -> "Estimativas parciais"
                s.metric == API_COST && !total.usd.isFinite() -> "— Sem preço ou dados suficientes"
                !s.amount(total).isFinite() -> "Métrica não informada"
                else -> null
            }
            if (note != null) list.addView(a.label(note, 14, a.muted), -1, -2)
            render(a, list, s.period, s, 0, list.childCount)
        }
        val dates = a.box(!a.large())
        for (day in listOf(firstDay, lastDay).distinct()) {
            if (day !in Screen.earliest(a)..Screen.day(a.now())) continue
            val date = a.date(Screen.start(day), "dd/MM")
            val action = link(a, "Ver dia $date", R.drawable.ic_chevron_end) { Screen.choose(a, day) }
            action.contentDescription = "Ver conversas de $date em Atividade"
            action.tag = "short-day"
            if (a.large()) dates.addView(action, -1, -2) else a.flex(dates, action)
        }
        if (dates.childCount > 0) list.addView(dates, -1, -2)
        return total != null
    }

    private fun rowKey(set: SetOfRows, row: Row) = when (set.filter) {
        1 -> listOf(row.agent)
        3 -> listOf(row.model)
        else -> listOf(row.agent, row.id, row.kind)
    }

    @JvmStatic fun render(a: Main, list: LinearLayout, set: SetOfRows, s: Selection, offset: Int, insert: Int) {
        // The end of a live cycle advances on every sync. Its start identifies the
        // slice; manual and automatic rankings have independent pagination.
        val cut = if (set.preview) ReadingState.Cut(0, if (set.shortWindow) 1 else 0, set.from)
            else ReadingState.Cut(1, a.scope, set.from, a.hour, set.filter, a.metric)
        val place = a.reading.place(cut)
        val anchor = place.anchor?.mark?.key.takeIf { !set.preview && offset == 0 }
        val limit = when {
            set.preview -> PREVIEW
            offset == 0 -> place.depth
            else -> maxOf(PER_PAGE, place.depth - offset)
        }
        val sql = set.rank(s.column(), offset, if (set.preview) limit else limit + 1, a.p.t)
        a.s.db.rawQuery(sql, set.args).use { c ->
            var slot = insert
            var found = false
            while (c.moveToNext() && c.position < limit) {
                val row = Row(c)
                val key = rowKey(set, row)
                if (key == anchor) found = true
                val item = item(a, set, s, row)
                item.setTag(R.id.reading_position, ReadingState.Mark(cut, key, offset + c.position))
                list.addView(item, slot++, LinearLayout.LayoutParams(-1, -2))
            }
            if (!set.preview) place.depth = maxOf(place.depth, offset + limit)
            if (!set.preview && c.count > limit) {
                if (anchor != null && !found) {
                    // An insertion may push the anchor across the batch boundary.
                    // Look up its new rank before inflating more Views. If removed,
                    // keep the loaded depth and restore the old ordinal instead.
                    val rest = set.rank(s.column(), limit, -1, a.p.t)
                    val extra = a.s.db.rawQuery(rest, set.args).use tailQuery@ { tail ->
                        while (tail.moveToNext()) {
                            if (rowKey(set, Row(tail)) == anchor) return@tailQuery (tail.position / PER_PAGE + 1) * PER_PAGE
                        }
                        0
                    }
                    if (extra > 0) {
                        place.depth = limit + extra
                        render(a, list, set, s, limit, slot)
                        return
                    }
                }
                val more = link(a, "Mostrar mais") {
                    if (slot < list.childCount && list.getChildAt(slot).tag == "usage-more") {
                        list.removeViewAt(slot)
                        render(a, list, set, s, offset + limit, slot)
                    }
                }
                more.tag = "usage-more"
                list.addView(more, slot, LinearLayout.LayoutParams(-1, -2))
            }
        }
    }

    private fun item(a: Main, set: SetOfRows, s: Selection, row: Row): LinearLayout {
        val item = a.box(false)
        item.tag = if (set.shortWindow) "short-row" else "usage-row"
        item.isScreenReaderFocusable = true
        SessionViews.action(item)
        val main = row.title(a, set)
        val amount = s.value(a, row, true)
        val title = PaceUI.weight(a.label(main, 16, a.fg), 450)
        val number = PaceUI.weight(a.label(amount, 16, a.accent), 620)
        title.tag = "usage-title"
        title.breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
        number.tag = "usage-value"
        number.contentDescription = s.description(a, row)
        item.addView(SessionViews.rankLine(a, title, number), -1, -2)
        if (set.filter == 0 || set.filter == 2) {
            val index = (set.fallbackCounts[main] ?: 0) + 1
            set.fallbackCounts[main] = index
            if (index > 1) {
                val note = "${name(row.agent)} · ${range(a, set, row.first, row.last)} · nº $index"
                item.addView(a.label(note, 13, a.muted), -1, -2)
            }
        }
        a.touch(item, Color.TRANSPARENT, 12) { SessionSheet.show(a, set, row, s.metric) }
        item.setPadding(0, a.dp(6), 0, a.dp(6))
        return item
    }

    @JvmStatic fun range(a: Main, source: SetOfRows, start: Long, last: Long): String {
        if (start <= 0 || last < start) return "Sem horário confirmado"
        val pattern = if (source.events) "dd/MM HH'h'" else "dd/MM HH:mm"
        val first = a.date(start, pattern)
        val end = a.date(last, pattern)
        if (first == end) return first
        return first + " – " + if (Screen.day(start) == Screen.day(last)) a.date(last, "HH:mm") else end
    }

    @JvmStatic fun detail(a: Main, set: SetOfRows, row: Row) {
        SessionSheet.show(a, set, row)
    }

    @JvmStatic fun intervals(a: Main, body: LinearLayout, set: SetOfRows, row: Row, offset: Int) {
        val fields = if (set.events) "n" else "origin,task,calls,inp,outp,rd,wr,reason"
        val sql = "SELECT a,id,k,${set.model},${set.first},${set.last},$fields${set.where}${set.rowMatch()}" +
            " ORDER BY 5 DESC,6 DESC,1,2,4 LIMIT $PER_PAGE OFFSET $offset"
        a.s.db.rawQuery(sql, set.rowArgs(row)).use { c ->
            while (c.moveToNext()) {
                val agent = c.getString(0)
                val alias = label(a, agent, c.getString(1))
                val who = alias.ifEmpty { name(agent) }
                val model = c.getString(3)
                val title = range(a, set, c.getLong(4), c.getLong(5))
                var context = when {
                    set.filter == 3 -> who
                    set.filter == 1 && alias.isNotEmpty() -> "$alias · $model"
                    else -> model
                }
                if (row.n == 1L) {
                    if (!set.events) context += " · ${c.getString(7)}"
                    body.addView(a.label(context, 15, a.muted), -1, -2)
                    continue
                }
                val detail = buildString {
                    append("$who · $model")
                    if (set.events) append("\nRegistros: ${count(c.getLong(6))}") else {
                        append("\n${c.getString(6)} · ${c.getString(7)}")
                        for (i in FIELDS.indices) if (!c.isNull(i + 8)) append("\n${LABELS[i]}: ${count(c.getLong(i + 8))}")
                    }
                }
                if (!set.events && c.getString(7) == "auxiliar") context += " · auxiliar"
                val metric = if (set.events) EVENTS else row.metric(a.metric)
                val col = if (set.events) 6 else 8 + metric
                val amount = if (c.isNull(col)) "—" else compact(c.getLong(col))
                val caption = "$title\n$context · $amount ${METRICS[metric].lowercase(Main.PT)}"
                val item = a.box(false)
                val header = a.box(true)
                val fold = SessionViews.Fold(a)
                a.flex(header, a.label(caption, 14, a.fg))
                header.addView(fold, a.dp(20), a.dp(20))
                item.addView(header, -1, -2)
                val breakdown = a.label(detail, 14, a.muted)
                breakdown.visibility = View.GONE
                item.addView(breakdown, -1, -2)
                fold.expanded(item, false)
                a.touch(item, Color.TRANSPARENT, 12) {
                    val open = breakdown.visibility != View.VISIBLE
                    breakdown.visibility = if (open) View.VISIBLE else View.GONE
                    fold.expanded(item, open)
                }
                body.addView(item, -1, -2)
            }
        }
        if (row.n > offset + PER_PAGE) {
            val more = link(a, "Mais intervalos") {}
            more.setOnClickListener {
                body.removeView(it)
                intervals(a, body, set, row, offset + PER_PAGE)
            }
            body.addView(more, -1, -2)
        }
    }

    @JvmStatic fun dates(a: Main) {
        val db = a.s.db
        val dates = TreeSet<Long>(reverseOrder())
        for (source in listOf(accounting(db), assistant(db))) if (source.isNotEmpty()) {
            db.rawQuery("SELECT DISTINCT t FROM $source WHERE t>0", null).use { c ->
                while (c.moveToNext()) dates.add(Screen.day(c.getLong(0)))
            }
        }
        if (dates.isEmpty()) {
            a.explain("Dias com atividade", "Ainda não há atividade com data confirmada.")
            return
        }
        val ids = dates.toList()
        val labels = Array(ids.size) { a.date(Screen.start(ids[it]), "EEE, d MMM yyyy") }
        a.showDialog(a.alert().setTitle("Dias com atividade").setItems(labels) { _, i -> Screen.choose(a, ids[i]) }
            .setNegativeButton("Fechar", null).create())
    }
}
