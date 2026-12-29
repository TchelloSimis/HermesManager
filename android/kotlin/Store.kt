package br.com.tchello.pace

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.net.URL
import java.nio.channels.FileChannel
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory

open class Store(ctx: Context) {
    @JvmField val app: Context = ctx.applicationContext
    @JvmField val pref: SharedPreferences = app.getSharedPreferences("link", Context.MODE_PRIVATE)
    @JvmField val db: SQLiteDatabase = app.openOrCreateDatabase("pace", Context.MODE_PRIVATE, null)
    @Volatile private var validThrough = 0L
    @Volatile private var names: Map<String, Array<String>> = emptyMap()
    private var published = SyncImage.START
    private var sockets: SSLSocketFactory? = null
    private var pinned: String? = null
    @JvmField @Volatile var epoch = 0L
    @JvmField @Volatile var attempts = 0L
    @JvmField @Volatile var observed = 0L
    @JvmField @Volatile var estimatedAt = 0L
    @JvmField @Volatile var estimatedLeft = Double.NaN
    @JvmField @Volatile var estimateStatus = ""
    @JvmField @Volatile var planProvider = "codex"
    @JvmField @Volatile var costModel = ""

    init {
        Journal.setup(db, pref)
        pruneV2()
    }

    // Called only by the serial alias writer, never by the UI thread.
    open fun commitAlias(edit: SharedPreferences.Editor): Boolean = edit.commit()

    fun claudeCosts() = planProvider == "anthropic" && costModel == "claude-v1"
    fun planName() = when (planProvider) {
        "anthropic" -> "Claude · Anthropic"
        "none" -> "Só atividade"
        else -> "ChatGPT · Codex"
    }

    private inline fun transaction(block: () -> Unit) {
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun pruneV2() {
        transaction { SyncImage.prune(db, System.currentTimeMillis() / 1000) }
        publishSummary()
    }

    fun pruneDue() = System.currentTimeMillis() / 1000 > validThrough

    @Synchronized
    private fun expireIfDue() {
        if (pruneDue()) pruneV2()
    }

    private fun label(agent: String, id: String, index: Int) = names["$agent:$id"]?.get(index).orEmpty()
    fun title(agent: String, id: String) = label(agent, id, 0)
    fun channel(agent: String, id: String) = label(agent, id, 1)
    fun routine(agent: String, id: String) = label(agent, id, 2)
    fun delegates(agent: String, id: String) = label(agent, id, 3).ifEmpty { "0" }.toInt()

    // Another Activity may own a second connection to the same database.
    private fun publishSummary() = transaction {
        readSummary()
        validThrough = SyncImage.nextPrune(db)
        published = SyncImage.request(db)
    }

    private fun readSummary() {
        val fresh = HashMap<String, Array<String>>()
        db.rawQuery("SELECT a,id,title,channel,routine,delegates FROM labels", null).use { c ->
            while (c.moveToNext()) {
                val routine = c.getString(4).orEmpty()
                val title = c.getString(2).orEmpty().ifEmpty { routine }
                fresh["${c.getString(0)}:${c.getString(1)}"] =
                    arrayOf(title, c.getString(3).orEmpty(), routine, c.getString(5).orEmpty())
            }
        }
        names = fresh
        planProvider = db.rawQuery("SELECT provider FROM subscription_plan WHERE single=1", null).use { c ->
            if (c.moveToFirst()) c.getString(0) else "codex"
        }
        costModel = db.rawQuery("SELECT model FROM cost_source WHERE single=1", null).use { c ->
            if (c.moveToFirst()) c.getString(0) else ""
        }
        // Nicknames follow the same retention window, including offline upgrades.
        val aliases = pref.all.keys.filterTo(HashSet()) { it.startsWith("local_name:") }
        if (aliases.isNotEmpty()) {
            db.rawQuery("SELECT a,id FROM ledger UNION SELECT a,id FROM archive", null).use { c ->
                while (c.moveToNext()) aliases.remove("local_name:${c.getString(0)}:${c.getString(1)}")
            }
            for (k in aliases) check(pref.edit().remove(k).commit()) { "Apelido indisponível" }
        }
        db.rawQuery("SELECT epoch,attempts,observed,estimate,estimated_at,status FROM pace2 WHERE single=1", null).use { c ->
            if (c.moveToFirst()) {
                epoch = c.getLong(0)
                attempts = c.getLong(1)
                observed = c.getLong(2)
                estimatedLeft = if (c.isNull(3) || c.getDouble(3) < 0) Double.NaN else c.getDouble(3)
                estimatedAt = c.getLong(4)
                estimateStatus = c.getString(5).orEmpty()
            }
        }
        db.rawQuery("SELECT summary,at FROM receipt JOIN last_good USING(single) WHERE single=1", null).use { c ->
            if (c.moveToFirst()) {
                pref.edit().putString("coverage_summary", c.getString(0)).putLong("last_good", c.getLong(1)).apply()
            } else {
                pref.edit().remove("coverage_summary").remove("last_good").remove("last_sync").remove("partial").apply()
            }
        }
    }

    class Incomplete(@JvmField val pending: Boolean) : IOException("Coleta incompleta")
    class NeedsUnlock : IOException("Desbloqueie o celular")
    private class Denied : SecurityException()
    class UnconfirmedReader : SecurityException()

    private fun page(cursor: String): JSONObject = post("sync", cursor, null).also { checkCollection(it) }

    // Serial across Activities: no duplicate aliases, concurrent cursor writes or
    // reverse-order commits of images collected in the same second.
    @Throws(Exception::class)
    open fun call(op: String, job: String, pair: JSONObject?): JSONObject = synchronized(channelLock) {
        if ((pair != null) != (op == "pair")) throw SecurityException()
        if (op != "restart") expireIfDue()
        if (op == "sync") sync() else post(op, job, pair)
    }

    @Synchronized
    private fun request(): String {
        val cursor = SyncImage.request(db)
        // Never use a conditional request against a different Activity's summary.
        return if (cursor.startsWith(SyncImage.START) && published != cursor) SyncImage.START else cursor
    }

    private fun sync(): JSONObject {
        var cursor = request()
        var data = page(cursor)
        if (data.has("expired")) {
            if (data.has("actors") || data.has("short_pp") || data.has("weekly_hint") || data.has("five_hour") || !cursor.startsWith("ledger-") ||
                data.has("calibration") || data.has("attribution_v2") || data.opt("expired") != true) throw IOException()
            SyncImage.expired(db, cursor)
            cursor = request()
            data = page(cursor)
        }
        if (data.has("unchanged")) {
            expireIfDue()
            transaction { SyncImage.confirm(db, cursor, data) }
            return data
        }
        try {
            merge(data)
        } catch (invalid: Exception) {
            // Retire only this cursor. Transport interruption keeps the checkpoint.
            SyncImage.expired(db, cursor)
            throw invalid
        }
        return data
    }

    private fun provision(keys: KeyStore, pub: String) {
        val nonce = UUID.randomUUID().toString().replace("-", "")
        val ack = try {
            send(keys, alias, "authorize-read", "$nonce:$pub", null)
        } catch (_: Denied) {
            throw UnconfirmedReader()
        }
        if (ack.opt("authorized") != true || ack.opt("nonce") != nonce) throw SecurityException()
        if (!pref.edit().putString("reader", pub).commit()) throw IOException()
    }

    private fun post(op: String, job: String, pair: JSONObject?): JSONObject {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (pair != null) {
            if (epoch != 0L || listOf("url", "cert", "reader", "job").any { !pref.getString(it, "").isNullOrEmpty() } ||
                keys.containsAlias(reader)) throw SecurityException()
            if (!keys.containsAlias(alias)) generate(alias)
            return send(keys, alias, op, job, pair)
        }
        if (op == "restart") return send(keys, alias, op, job, null)
        if (op != "sync" && op != "status") throw SecurityException()
        val bound = pref.getString("reader", "").orEmpty()
        val fresh = !keys.containsAlias(reader)
        if (fresh) {
            if (bound.isNotEmpty() || !keys.containsAlias(alias)) throw SecurityException("Chave ausente")
            generate(reader)
        }
        val pub = publicKey(keys, reader)
        if (bound.isNotEmpty() && bound != pub) throw SecurityException()
        val result = if (fresh) {
            provision(keys, pub)
            send(keys, reader, op, job, null)
        } else {
            // Lost ACK: prove possession before asking for a new owner signature,
            // even after the owner's 300-second authentication window has closed.
            val response = try {
                send(keys, reader, op, job, null)
            } catch (denied: Denied) {
                if (bound.isNotEmpty()) throw denied
                provision(keys, pub)
                send(keys, reader, op, job, null)
            }
            if (bound.isEmpty()) pref.edit().putString("reader", pub).apply()
            response
        }
        if (op == "sync" && job == SyncImage.START && result.opt("start_required") == true) {
            return send(keys, alias, op, job, null)
        }
        // Reconcile only the persisted UUID. Never repeat a restart dispatch.
        if (op == "status" && job.isNotEmpty() && job == pref.getString("job", "") && result.get("job") == "unknown") {
            return send(keys, alias, "status", job, null)
        }
        return result
    }

    private fun pinnedFactory(pem: String): SSLSocketFactory {
        if (pem == pinned) return checkNotNull(sockets)
        val trust = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream())
        trust.setCertificateEntry("pace", cert)
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trust) }
        val tls = SSLContext.getInstance("TLSv1.3").apply { init(null, tm.trustManagers, null) }
        return tls.socketFactory.also { sockets = it; pinned = pem }
    }

    private fun send(keys: KeyStore, name: String, op: String, job: String, pair: JSONObject?): JSONObject {
        val url = pair?.getString("url") ?: pref.getString("url", "").orEmpty()
        val pem = pair?.getString("cert") ?: pref.getString("cert", "").orEmpty()
        if (url != "https://127.0.0.1:38443/pace" && !tailnet.matches(url)) throw IOException()
        if (name == reader && op != "sync" && op != "status") throw SecurityException()
        val stamp = System.currentTimeMillis() / 1000
        val body = JSONObject().put("op", op).put("job", job).put("stamp", stamp).put("cursor", 0L)
            .put("key", publicKey(keys, name))
        if (pair != null) body.put("token", pair.getString("token"))
        else body.put("sig", sign(keys, name, "$op:$stamp:$job:0"))
        val bytes = body.toString().toByteArray()
        val factory = pinnedFactory(pem)
        val c = URL(url).openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        var reuse = false
        try {
            c.sslSocketFactory = factory
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = 8000
            c.readTimeout = 15000
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Accept-Encoding", "gzip")
            c.setRequestProperty("Content-Type", "application/json")
            c.setFixedLengthStreamingMode(bytes.size)
            c.outputStream.use { it.write(bytes) }
            when (c.responseCode) {
                403 -> throw Denied()
                200 -> Unit
                else -> throw IOException()
            }
            val encoding = c.contentEncoding
            if (encoding != null && !encoding.equals("gzip", ignoreCase = true)) throw IOException()
            val result = c.inputStream.use { input ->
                JSONObject(read(if (encoding == null) input else GZIPInputStream(input), 12_000_000))
            }
            if (pair != null && (result.opt("paired") != true ||
                    !pref.edit().putString("url", url).putString("cert", pem).commit())) throw IOException()
            reuse = op == "sync" && result.opt("more") == true
            return result
        } finally {
            if (!reuse) c.disconnect()
        }
    }

    @Synchronized
    @Throws(Exception::class)
    fun merge(data: JSONObject) {
        checkCollection(data)
        transaction { Journal.merge(db, data) }
        if (!data.optBoolean("more")) publishSummary()
        else validThrough = minOf(validThrough, data.getLong("collected") + 900)
    }


    open fun load(): Pace {
        expireIfDue()
        val p = Pace()
        db.rawQuery("SELECT t,u,r FROM usage ORDER BY t", null).use { c ->
            while (c.moveToNext()) p.add(c.getLong(0), c.getDouble(1), c.getLong(2))
        }
        return p
    }

    /** Used percentage bits, not points from the weekly allowance. */
    open fun loadFive(): List<LongArray> {
        expireIfDue()
        val rows = ArrayList<LongArray>()
        db.rawQuery("SELECT t,bits,r FROM five_hour ORDER BY t", null).use { c ->
            while (c.moveToNext()) rows.add(longArrayOf(c.getLong(0), c.getLong(1), c.getLong(2)))
        }
        return rows
    }

    open fun hasMini(): Boolean = try {
        app.assets.openFd("mini.onnx").use { it.length > 0 }
    } catch (_: IOException) {
        false
    }

    @Throws(Exception::class)
    open fun mini(x: FloatArray): Array<FloatArray> = runMini(x, null)

    /** Seven compatibility rows followed by cumulative hourly totals, 1 through 168. */
    @Throws(Exception::class)
    open fun weeklyMini(x: FloatArray, remainingHours: Int): Array<FloatArray> {
        require(remainingHours in 1..168)
        return runMini(x, remainingHours)
    }

    private fun runMini(x: FloatArray, hours: Int?): Array<FloatArray> {
        require(x.size == 336)
        val weights = app.assets.openFd("mini.onnx").use { asset ->
            asset.createInputStream().use { input ->
                input.channel.map(FileChannel.MapMode.READ_ONLY, asset.startOffset, asset.length)
            }
        }
        // Only the signed, uncompressed asset is used. Retire the legacy copy.
        File(app.filesDir, "mini1.onnx").delete()
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { opts ->
            opts.setIntraOpNumThreads(2)
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            env.createSession(weights, opts).use { session ->
                OnnxTensor.createTensor(env, arrayOf(x)).use { input ->
                    OnnxTensor.createTensor(env, longArrayOf((hours ?: 48).toLong())).use { remaining ->
                        val feeds = mapOf("history" to input, "remaining" to remaining)
                        val outputs = if (hours == null) setOf("q") else linkedSetOf("q", "extended")
                        session.run(feeds, outputs).use { result ->
                            fun rows(name: String, expected: Int): Array<FloatArray> {
                                @Suppress("UNCHECKED_CAST")
                                val values = result.get(name).orElseThrow { IOException() }.value as Array<FloatArray>
                                if (values.size != expected || values.any { row ->
                                    row.size != 3 || !(row[0] >= 0 && row[1] >= row[0] &&
                                        row[2] >= row[1] && row[2].isFinite())
                                }) throw IOException()
                                return values
                            }
                            val q = rows("q", 3)
                            return if (hours == null) q else q + rows("extended", 172)
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val alias = "pace1"
        private const val reader = "pace-read-v2"
        private val channelLock = Any()
        private const val octet = "(?:25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])"
        private val tailnet = Regex("""https://100\.(?:6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.$octet\.$octet:38443/pace""")

        @JvmStatic
        fun enc(b: ByteArray): String = Base64.getEncoder().encodeToString(b)

        @JvmStatic
        @Throws(IOException::class)
        fun read(input: InputStream?, limit: Int): String {
            if (input == null) throw IOException()
            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16384)
                while (true) {
                    val n = stream.read(buf)
                    if (n == -1) break
                    if (n > limit - out.size()) throw IOException()
                    out.write(buf, 0, n)
                }
                return out.toString("UTF-8")
            }
        }

        private fun checkCollection(data: JSONObject) {
            if (data.optBoolean("pending") || data.optBoolean("loading")) throw Incomplete(true)
            if (data.has("failed")) {
                val failed = data.opt("failed")
                if (failed != 0 && failed != 0L) throw Incomplete(false)
            }
        }

        private fun generate(name: String) {
            val gen = KeyPairGenerator.getInstance("EC", "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
            if (name == alias) {
                spec.setUserAuthenticationRequired(true).setUserAuthenticationParameters(300,
                    KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
            } else spec.setUnlockedDeviceRequired(true)
            gen.initialize(spec.build())
            gen.generateKeyPair()
        }

        private fun publicKey(keys: KeyStore, name: String): String {
            val cert = keys.getCertificate(name) ?: throw SecurityException("Chave indisponível")
            return enc(cert.publicKey.encoded)
        }

        private fun sign(keys: KeyStore, name: String, text: String): String {
            try {
                val sig = Signature.getInstance("SHA256withECDSA")
                val key = keys.getKey(name, null) as? PrivateKey ?: throw SecurityException("Chave ausente")
                sig.initSign(key)
                sig.update(text.toByteArray())
                return enc(sig.sign())
            } catch (e: Exception) {
                if (e !is GeneralSecurityException && e !is ProviderException) throw e
                var t: Throwable? = e
                while (t != null) {
                    if (t is KeyPermanentlyInvalidatedException) throw SecurityException("Chave invalidada", e)
                    if (t is UserNotAuthenticatedException) throw NeedsUnlock()
                    t = t.cause
                }
                throw SecurityException("Chave indisponível", e)
            }
        }
    }
}
