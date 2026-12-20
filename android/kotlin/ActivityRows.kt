package br.com.tchello.pace

import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.TreeSet
import java.util.regex.Pattern

/** Each ranking uses a single accounting source. Assistant events are not calls. */
object ActivityRows {
    @JvmField val FIELDS = arrayOf("calls", "inp", "outp", "rd", "wr", "reason")
    @JvmField val LABELS = arrayOf("Chamadas", "Entrada", "Saída", "Cache lido", "Cache gravado", "Raciocínio")
    @JvmField val METRICS = arrayOf(
        "Chamadas", "Tokens de entrada", "Tokens de saída", "Cache lido", "Cache gravado",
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

    @JvmStatic fun alias(a: Main, agent: String, id: String) = safe(a.s.pref.getString(key(agent, id), ""))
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
    @JvmStatic fun agentMode(db: SQLiteDatabase, table: String, from: Long, to: Long, subscription: Boolean): Int {
        if (table.isEmpty()) return -1
        val rows = SetOfRows(table, from, to, 1, false, subscription)
        return db.rawQuery("SELECT DISTINCT a${rows.where} LIMIT 2", rows.args).use { c ->
            when {
                !c.moveToFirst() -> -1
                c.moveToNext() -> 1
                else -> 0
            }
        }
    }

    // Resolve the source before narrowing to an hour. A saved choice may be
    // useful on another day, but must not hide everything on this one.
    private fun originChoice(a: Main, set: SetOfRows): Boolean {
        if (a.metric == EVENTS || set.source.isEmpty() || set.events) return false
        val sql = "SELECT DISTINCT CASE WHEN origin='assinatura' THEN 1 ELSE 0 END${set.where} LIMIT 2"
        return a.s.db.rawQuery(sql, set.args).use { it.moveToFirst() && it.moveToNext() }
    }

    @JvmStatic fun multipleAgents(a: Main, from: Long, to: Long): Boolean {
        val db = a.s.db
        if (a.metric != EVENTS) {
            val source = accounting(db)
            // Match the prospective Agentes page, not the outgoing day or hour.
            val sub = a.subscription && originChoice(a, SetOfRows(source, from, to, 1, false, false))
            val mode = agentMode(db, source, from, to, sub)
            if (mode >= 0 || a.metric in 0..API_COST) return mode == 1
        }
        return from != 0L && agentMode(db, assistant(db), from, to, false) == 1
    }

    class SetOfRows private constructor(
        @JvmField val source: String, @JvmField val from: Long, @JvmField val to: Long,
        @JvmField val filter: Int, @JvmField val preview: Boolean, @JvmField val subscription: Boolean,
        hourly: Boolean, @JvmField val shortWindow: Boolean, hasShortShare: Boolean
    ) {
        constructor(name: String, from: Long, to: Long, type: Int, home: Boolean, subscription: Boolean) :
            this(name, from, to, type, home, subscription, false, false, false)

        companion object {
            // Without a schema check the only safe fallback is counters.
            @JvmStatic @JvmOverloads fun shortWindow(source: String, from: Long, until: Long, hasShortShare: Boolean = false) =
                SetOfRows(source, from, until, 0, true, false, false, true, hasShortShare)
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
            val origin = if (!subscription) "" else if (events) " AND 0" else " AND origin='assinatura'"
            where = " FROM $source WHERE $match$kind$origin"
        }

        fun hour(index: Int): SetOfRows {
            val at = from + index * 3600L
            return SetOfRows(source, at, minOf(at + 3600, to), filter, false, subscription, true, shortWindow, shareColumn != null)
        }

        fun hoursSql(): String {
            // Unplaceable intervals count towards the day, never an individual bar.
            val slot = "($first-$from)/3600"
            val bucket = if (ledger) "CASE WHEN span='hour' AND t>0 AND $slot=(last_at-$from)/3600 THEN $slot ELSE -1 END" else slot
            return "${select()},$bucket AS slot$where GROUP BY slot"
        }

        fun select() = buildString {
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
                append(",CASE WHEN min(CASE WHEN origin='assinatura' AND typeof($x) IN ('integer','real')")
                append(" AND $x BETWEEN 0 AND 100 THEN 1 ELSE 0 END)=1 AND sum($x)<=100 THEN sum($x) END")
            } else append(",NULL")
            append(if (events) ",NULL AS api_usd" else ",${ApiCost.aggregate} AS api_usd")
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

        fun rank(metric: Int, offset: Int, limit: Int): String {
            val order = when {
                events -> 8
                metric == WEEKLY -> 25
                metric == API_COST -> 26
                else -> 8 + metric * 2
            }
            return "${select()}$where GROUP BY $group ORDER BY $order DESC,8 DESC,6 DESC,1,2,3,4 LIMIT $limit OFFSET $offset"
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

        fun metric(chosen: Int): Int {
            if (chosen in 0 until EVENTS) return chosen
            return priority.firstOrNull { values[it] > 0 } ?: priority.firstOrNull { known[it] > 0 } ?: CALLS
        }

        fun value(metric: Int, shortForm: Boolean): String {
            if (known[metric] == 0L) return "—"
            val str = if (shortForm) compact(values[metric]) else count(values[metric])
            return if (known[metric] < n) "$str*" else str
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

        fun counters(set: SetOfRows): String {
            if (set.events) return "Registros do assistente: ${count(values[0])}"
            return buildString {
                var partial = false
                for (i in known.indices) if (known[i] > 0) {
                    if (isNotEmpty()) append('\n')
                    append("${LABELS[i]}: ${value(i, false)}")
                    if (known[i] < n) partial = true
                }
                if (partial) append("\n* Soma parcial")
            }
        }
    }

    @JvmStatic fun totals(a: Main, set: SetOfRows): Row? {
        if (set.source.isEmpty()) return null
        return a.s.db.rawQuery(set.select() + set.where, set.args).use { c ->
            if (c.moveToFirst() && c.getLong(6) > 0) Row(c) else null
        }
    }

    @JvmStatic fun apply(a: Main, metric: Int, sub: Boolean) {
        a.metric = metric
        a.subscription = sub
        a.s.pref.edit().putBoolean("subscription_only", sub).putInt("usage_metric", metric).apply()
        a.show()
    }

    @JvmStatic fun link(a: Main, label: String, tap: Runnable): TextView =
        PaceUI.weight(a.label(label, 14, a.accent), 550).also {
            it.minimumWidth = a.dp(48)
            a.touch(it, Color.TRANSPARENT, 12, tap)
        }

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
            val line = a.box(true)
            a.flex(line, PaceUI.weight(a.label(if (selected) "✓  $title" else title, 16, if (selected) a.accent else a.fg), if (selected) 620 else 400))
            if (!a.large() && i in 0 until EVENTS && total != null && !source.events) {
                line.addView(a.label(total.value(i, true), 14, a.muted))
            }
            line.tag = "usage-option-$i"
            line.isSelected = selected
            line.setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(4))
            a.touch(line, if (selected) a.soft else Color.TRANSPARENT, 16) {
                a.dialog?.dismiss()
                if (source.shortWindow) {
                    a.s.pref.edit().putInt(SHORT_METRIC, i).apply()
                    a.show()
                } else apply(a, i, source.subscription && i != EVENTS)
            }
            body.addView(line, -1, -2)
        }
        body.addView(a.label(ApiCost.NOTE, 13, a.muted), -1, -2)
        PaceUI.sheet(a, "Ordenar por", body)
    }

    @JvmStatic fun available(a: Main, set: SetOfRows): Boolean {
        if (set.shareColumn == null || set.from <= 0 || set.to == Long.MAX_VALUE || set.to <= set.from) return false
        if (!set.shortWindow && !weeklyPeriod(a.p, set)) return false
        return a.s.db.rawQuery(set.rank(WEEKLY, 0, 1), set.args).use { it.moveToFirst() && !it.isNull(24) }
    }

    private fun weeklyPeriod(p: Pace, set: SetOfRows): Boolean {
        if (p.t == 0L) return false
        val first = p.used.ceilingKey(set.from) ?: return false
        val last = p.used.floorKey(set.to - 1) ?: return false
        if (first > last || p.used.size < 2) return false
        if (first < Screen.cycle(p)) {
            if (last >= Screen.cycle(p) || p.breaks.higher(first)?.let { it <= last } == true) return false
        }
        return true
    }

    @JvmStatic fun weekly(a: Main, pp: Double) = a.number(pp) + "%"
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

    @JvmStatic fun reconcile(a: Main, list: LinearLayout) {
        val n = delta(a)
        var text = deltaLabel(a)
        var detail = "O saldo inclui o uso anterior à primeira leitura."
        if (n.isFinite()) {
            val start = Screen.cycle(a.p)
            detail += "\n\n$text · ${Screen.instant(a, start)}"
            val sql = "SELECT sum(pp),min(pp) FROM ledger WHERE first_at>? AND last_at<=? AND last_at>=first_at AND origin='assinatura'"
            a.s.db.rawQuery(sql, arrayOf(start.toString(), a.p.t.toString())).use { c ->
                if (c.moveToFirst() && !c.isNull(0) && c.getDouble(1) >= 0 && c.getDouble(0) <= n) {
                    val assigned = c.getDouble(0)
                    val rest = weekly(a, n - assigned)
                    text = "${weekly(a, n)} observados · $rest sem atribuição"
                    detail += "\n\nUso atribuído estimado: ${weekly(a, assigned)}\nSem atribuição: $rest"
                }
            }
        } else detail += "\n\nSem leituras contínuas para calcular o consumo total."
        val item = link(a, "$text   ›") { a.explain("Uso no ciclo", detail) }
        item.setTextColor(a.muted)
        list.addView(item, -1, -2)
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
        @JvmField val canFilterOrigin: Boolean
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
                canFilterOrigin = false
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
                val full = SetOfRows(source, from, until, group, preview, false)
                canFilterOrigin = originChoice(a, full)
                val data = if (canFilterOrigin && a.subscription) SetOfRows(source, from, until, group, preview, true) else full
                val counters = totals(a, data)
                shares = available(a, data)
                val manual = a.metric in 0..API_COST
                val events = a.metric == EVENTS || (!manual && hasArchive && counters == null)
                period = if (events) SetOfRows(archive, from, until, group, preview, false) else data
                total = if (events) totals(a, period) else counters
                metric = when {
                    manual -> a.metric
                    total == null -> -1
                    events -> EVENTS
                    shares && total.pp.isFinite() -> WEEKLY
                    total.usd.isFinite() -> API_COST
                    else -> total.metric(-1)
                }
            }
            unit = if (shortWindow && metric == WEEKLY) "Uso de 5 h estimado" else unitName(metric)
            hours = arrayOfNulls(if (!preview && a.scope == Screen.DAY) ((until - from + 3599) / 3600).toInt() else 0)
            if (hours.isNotEmpty() && total != null) {
                a.s.db.rawQuery(period.hoursSql(), period.args).use { c ->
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
            metric == WEEKLY -> if (shares) r.pp else Double.NaN
            metric == API_COST -> r.usd
            r.known[column()] == 0L -> Double.NaN
            else -> r.values[column()].toDouble()
        }

        fun value(a: Main, r: Row?, shortForm: Boolean): String = when {
            r == null || !amount(r).isFinite() -> "—"
            metric == WEEKLY -> weekly(a, r.pp)
            metric == API_COST -> ApiCost.usd(r.usd)
            else -> r.value(column(), shortForm)
        }

        fun description(a: Main, r: Row?): String {
            if (!amount(r).isFinite()) return "Sem dados · $unit"
            return value(a, r, false).removeSuffix("*") + " $unit" + if (partial(r)) ", soma parcial" else ""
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
            val more = link(a, "Ver tudo  →") {
                a.scope = Screen.CYCLE
                a.group = 0
                a.hour = -1
                a.pos[1] = 0
                a.go(1)
            }
            more.contentDescription = "Ver toda a atividade do ciclo"
            heading.addView(more)
            list.addView(heading, -1, -2)
            if (all != null) {
                val caption = (if (percent) "Uso estimado do limite semanal" else s.unit) +
                    if (set.subscription) " · assinatura" else ""
                list.addView(a.label(caption, 14, a.muted), -1, -2)
            }
        } else filters(a, list, set, all, s)

        val available = when {
            percent -> s.shares
            s.metric == API_COST -> all != null // Manual mode: unpriced roots stay visible, last.
            else -> s.amount(all).isFinite()
        }
        if (all == null || !available) {
            val reason = when {
                percent -> "Estimativa semanal indisponível"
                all != null -> "Métrica não informada"
                set.subscription -> "Sem uso confirmado da assinatura"
                set.preview -> "Sem registros no ciclo"
                else -> "Sem registros"
            }
            list.addView(a.label(reason, 15, a.muted), -1, -2)
        } else {
            if (percent && !all.pp.isFinite()) list.addView(a.label("Estimativas parciais", 14, a.muted), -1, -2)
            if (s.metric == API_COST && !all.usd.isFinite()) list.addView(a.label("— Sem preço ou dados suficientes", 14, a.muted), -1, -2)
            if (s.partial(all)) list.addView(a.label("* Soma parcial", 14, a.muted), -1, -2)
            render(a, list, set, s, 0, list.childCount)
            if (!set.preview) {
                list.addView(link(a, "Totais do período   ›") {
                    val share = when {
                        percent -> s.description(a, all) + "\n"
                        s.metric == API_COST -> s.description(a, all) + "\n" + ApiCost.NOTE + "\n\n"
                        else -> ""
                    }
                    a.explain("Totais do filtro", share + all.counters(set) + attribution(a, set))
                }, -1, -2)
            }
        }
        if (set.preview && a.p.t > Screen.cycle(a.p)) reconcile(a, list)
        return all != null && available
    }

    private fun filters(a: Main, list: LinearLayout, set: SetOfRows, all: Row?, s: Selection) {
        val metric = link(a, "${s.unit}  ▾") { options(a, set, all, s.hasArchive, s.shares) }
        metric.tag = "usage-metric"
        metric.contentDescription = "Ordenar por: ${s.unit}"
        val value = s.value(a, all, true)
        val total = PaceUI.weight(a.label(value, 16, a.fg), 600)
        total.tag = "usage-total"
        total.contentDescription = s.description(a, all)
        total.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        total.setPadding(a.dp(12), 0, 0, 0)
        val origin = if (s.canFilterOrigin) {
            val origins = arrayOf("Todas", "Assinatura")
            val index = if (set.subscription) 1 else 0
            link(a, (if (set.subscription) "Assinatura" else "Origem") + "  ▾") {
                PaceUI.choice(a, "Origem", origins, index) { apply(a, a.metric, it == 1) }
            }.apply {
                tag = "usage-origin"
                contentDescription = "Origem: ${origins[index]}"
            }
        } else null
        fun width(v: TextView): Int {
            v.measure(0, 0)
            return v.measuredWidth
        }
        val room = a.dp(a.width() - 56)
        val end = width(total) + (origin?.let { width(it) + a.dp(8) } ?: 0)
        val stack = width(metric) + end > room
        val controls = a.box(!stack)
        if (stack) controls.addView(metric, -1, -2) else a.flex(controls, metric)
        val line = if (!stack) controls else a.box(end <= room).also { controls.addView(it, -1, -2) }
        if (origin != null) {
            if (!stack) {
                origin.setPadding(a.dp(8), 0, 0, 0)
                line.addView(origin)
            } else if (end <= room) a.flex(line, origin)
            else line.addView(origin, -1, -2)
        }
        line.addView(total, if (stack && (origin == null || end > room)) -1 else -2, -2)
        list.addView(controls, -1, -2)
    }

    @JvmStatic fun attribution(a: Main, set: SetOfRows) = if (set.events)
        "\n\nRegistros do assistente não são chamadas ao modelo."
    else ""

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
        val units = link(a, "${s.unit}  ▾") { options(a, s.period, s.total, false, s.shares) }.apply {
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
                s.partial(total) -> "* Soma parcial"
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
            val action = link(a, "Ver dia $date  →") { Screen.choose(a, day) }
            action.contentDescription = "Ver o dia $date inteiro em Atividade, com os filtros atuais"
            action.tag = "short-day"
            if (a.large()) dates.addView(action, -1, -2) else a.flex(dates, action)
        }
        if (dates.childCount > 0) list.addView(dates, -1, -2)
        return total != null
    }

    @JvmStatic fun render(a: Main, list: LinearLayout, set: SetOfRows, s: Selection, offset: Int, insert: Int) {
        val limit = if (set.preview) PREVIEW else PER_PAGE
        val sql = set.rank(s.column(), offset, if (set.preview) limit else limit + 1)
        a.s.db.rawQuery(sql, set.args).use { c ->
            var slot = insert
            while (c.moveToNext() && c.position < limit) {
                val item = item(a, set, s, Row(c))
                list.addView(item, slot++, LinearLayout.LayoutParams(-1, -2))
            }
            if (!set.preview && c.count > limit) {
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
        val main = row.title(a, set)
        val amount = s.value(a, row, true)
        val title = PaceUI.weight(a.label(main, 16, a.fg), 500)
        val number = PaceUI.weight(a.label(amount, 16, a.accent), 620)
        title.tag = "usage-title"
        number.tag = "usage-value"
        number.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        number.contentDescription = s.description(a, row)
        val stacked = a.large() || number.paint.measureText(amount) > a.dp(a.width() * .35f)
        if (stacked) {
            item.addView(title, -1, -2)
            item.addView(number, -1, -2)
        } else {
            val line = a.box(true)
            a.flex(line, title)
            number.setPadding(a.dp(12), 0, 0, 0)
            line.addView(number)
            item.addView(line, -1, -2)
        }
        if (set.filter == 0 || set.filter == 2) {
            val index = (set.fallbackCounts[main] ?: 0) + 1
            set.fallbackCounts[main] = index
            if (index > 1) {
                val note = "${name(row.agent)} · ${range(a, set, row.first, row.last)} · nº $index"
                item.addView(a.label(note, 13, a.muted), -1, -2)
            }
        }
        a.touch(item, Color.TRANSPARENT, 12) { SessionSheet.show(a, set, row, s.metric) }
        item.setPadding(0, a.dp(8), 0, a.dp(8))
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
                val caption = "$title   ›\n$context · $amount ${METRICS[metric].lowercase(Main.PT)}"
                val item = a.box(false)
                item.addView(a.label(caption, 14, a.fg), -1, -2)
                val breakdown = a.label(detail, 14, a.muted)
                breakdown.visibility = View.GONE
                item.addView(breakdown, -1, -2)
                a.touch(item, Color.TRANSPARENT, 12) {
                    breakdown.visibility = if (breakdown.visibility == View.VISIBLE) View.GONE else View.VISIBLE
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

    @JvmStatic fun rename(a: Main, set: SetOfRows, row: Row) {
        val input = EditText(a)
        input.setSingleLine()
        input.filters = arrayOf(InputFilter.LengthFilter(42))
        input.setText(alias(a, row.agent, row.id))
        input.setSelection(input.length())
        input.hint = "Vazio restaura o nome original"
        input.setTextColor(a.fg)
        input.setHintTextColor(a.muted)
        input.setBackgroundColor(a.panel)
        input.isSaveEnabled = false
        input.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        input.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
        input.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_DONE
        input.setPadding(a.dp(20), a.dp(14), a.dp(20), a.dp(14))
        val dialog = a.alert().setTitle("Apelido local").setView(input)
            .setNegativeButton("Cancelar", null).setPositiveButton("Salvar") { _, _ ->
                if (!a.open) return@setPositiveButton
                val raw = input.text.toString()
                val value = safe(raw)
                if (value.isEmpty() && raw.isNotBlank()) {
                    Toast.makeText(a, "Escolha um apelido sem dados privados.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val k = key(row.agent, row.id)
                val edit = a.s.pref.edit()
                if (value.isEmpty()) edit.remove(k) else edit.putString(k, value)
                edit.apply()
                a.show()
            }.create()
        a.showDialog(dialog)
        input.requestFocus()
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
