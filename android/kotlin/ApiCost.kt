package br.com.tchello.pace

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols

/** Standard text tokens. Rates are nano-USD/token, i.e. 1000 × USD/million.
 * Keep the schedule local: historical comparisons use the same reference date.
 * Sources, cache retention and aggregation assumptions: docs/API_COST.md. */
internal object ApiCost {
    const val VERSION = "2026-12-20"
    const val LABEL = "Custo equivalente de API"

    private data class Rate(val input: Int, val output: Int, val read: Int, val write: Int) {
        fun expression() = "(inp*$input + outp*$output + rd*$read + wr*$write)"
    }

    // Generate only from this fixed list. Never interpolate a model supplied by the bridge.
    private val prices = buildString {
        fun tier(names: String, base: Rate, threshold: Int? = null, long: Rate? = null) {
            val ids = names.split(' ').flatMap { name ->
                // Exact Hermes Codex picker aliases; the suffix alone does not imply a long request.
                if (name.startsWith("gpt-")) listOf(name, "openai/$name", "$name-900k", "openai/$name-900k")
                else listOf(name, "anthropic/$name")
            }
            append(" WHEN model IN (").append(ids.joinToString(",") { "'$it'" }).append(") THEN ")
            if (threshold == null) append(base.expression()) else {
                append("CASE WHEN calls=1 AND inp+rd+wr>$threshold THEN ${requireNotNull(long).expression()}")
                append(" ELSE ${base.expression()} END")
            }
        }
        append("CASE")
        tier("gpt-6.3-astra gpt-6.2-astra", Rate(8000,40000,400,10000), 272000, Rate(16000,60000,800,20000))
        tier("gpt-6.2-sol gpt-6.1-sol", Rate(2000,10000,100,2500), 272000, Rate(4000,15000,200,5000))
        tier("gpt-6.1-terra", Rate(1000,5000,50,1250), 272000, Rate(2000,7500,100,2500))
        tier("gpt-6-luna", Rate(100,500,10,125), 272000, Rate(200,750,20,250))
        tier("gpt-5.6-luna", Rate(200,1200,20,250), 272000, Rate(400,1800,40,500))
        tier("gpt-5.6-terra", Rate(2000,12000,200,2500), 272000, Rate(4000,18000,400,5000))
        tier("gpt-5.6-sol", Rate(5000,30000,500,6250), 272000, Rate(10000,45000,1000,12500))
        tier("claude-opus-5-5 claude-opus-5.5", Rate(4000,20000,200,5000))
        tier("claude-sonnet-5-5 claude-sonnet-5.5", Rate(2000,10000,100,2500))
        tier("claude-haiku-5-5 claude-haiku-5.5", Rate(100,500,10,125), 100000, Rate(500,2500,50,625))
        tier("claude-opus-5 claude-opus-4-8 claude-opus-4.8 claude-opus-4-7 claude-opus-4.7 " +
            "claude-opus-4-6 claude-opus-4.6 claude-opus-4-5 claude-opus-4.5", Rate(5000,25000,500,6250))
        tier("claude-opus-4-1 claude-opus-4.1 claude-opus-4", Rate(15000,75000,1500,18750))
        tier("claude-sonnet-5", Rate(2000,10000,200,2500))
        tier("claude-sonnet-4-6 claude-sonnet-4.6 claude-sonnet-4-5 claude-sonnet-4.5 claude-sonnet-4", Rate(3000,15000,300,3750))
        tier("claude-haiku-4-5 claude-haiku-4.5", Rate(1000,5000,100,1250))
        append(" END")
    }
    // reason is already included in outp. NULL is not a measured zero.
    private val valid = listOf("calls", "inp", "outp", "rd", "wr").joinToString(" AND ") {
        "typeof($it)='integer' AND $it>=0"
    } + " AND calls>0 AND (reason IS NULL OR (typeof(reason)='integer' AND reason BETWEEN 0 AND outp))"
    private val nanos = "CASE WHEN $valid THEN $prices END"
    val interval = "($nanos)/1000000000.0"
    // SQLite ignores NULLs in total(): guard the *entire* group before returning a price.
    val aggregate = "CASE WHEN count(*)>0 AND count($nanos)=count(*) THEN total($nanos)/1000000000.0 END"

    private val format = ThreadLocal.withInitial { DecimalFormat("#,##0.00", DecimalFormatSymbols(Main.PT)) }
    fun usd(value: Double): String = when {
        !value.isFinite() -> "—"
        else -> "US$ " + format.get()!!.format(BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP))
    }
}
