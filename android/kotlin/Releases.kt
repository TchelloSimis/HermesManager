package br.com.tchello.pace

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.JsonReader
import android.util.JsonToken
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.materialswitch.MaterialSwitch
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.lang.ref.WeakReference
import java.net.CookieHandler
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** Only public metadata. Drawing a neighboring Dock pane must never start I/O. */
object Releases {
    const val DAY = 86400L
    const val LIMIT = 512 * 1024
    const val PANEL = "release-panel"
    const val AUTO = "release-auto"
    private const val NUM = "(0|[1-9][0-9]*)"
    private const val CORE = """v?$NUM\.$NUM\.$NUM"""
    private val stablePattern = Regex(CORE)
    private val localPattern = Regex(CORE + """(?:-([a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*))?(?:\+[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)*)?""")
    private val slugPattern = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?/[A-Za-z0-9._-]{1,100}")
    private val leadingZero = Regex("0[0-9]+")
    private val digits = Regex("[0-9]{1,12}")

    @JvmStatic fun repo(s: String?) = s != null && slugPattern.matches(s) && !s.endsWith("/.") && !s.endsWith("/..")
    @JvmStatic fun stable(s: String?) = s != null && s.length <= 64 && stablePattern.matches(s)

    @JvmStatic fun local(s: String?): Boolean {
        if (s == null || s.length > 128) return false
        val match = localPattern.matchEntire(s) ?: return false
        return match.groupValues[4].split('.').none { leadingZero.matches(it) }
    }

    @JvmStatic fun newer(tag: String?, installed: String?): Boolean {
        if (!stable(tag) || !local(installed)) return false
        val t = stablePattern.matchEntire(tag.orEmpty()) ?: return false
        val v = localPattern.matchEntire(installed.orEmpty()) ?: return false
        for (i in 1..3) {
            val x = t.groupValues[i]
            val y = v.groupValues[i]
            if (x.length != y.length) return x.length > y.length
            if (x != y) return x > y
        }
        return v.groups[4] != null
    }

    @JvmStatic fun link(slug: String?, tag: String?): String? =
        if (repo(slug) && stable(tag)) "https://github.com/$slug/releases/tag/$tag" else null
    @JvmStatic fun fresh(at: Long, now: Long) = at > 0 && now >= at && now - at < DAY

    enum class Error(@JvmField val text: String) {
        NONE(""), MISSING("Versão pública indisponível no GitHub."),
        RATE("Consulta limitada pelo GitHub."), INVALID("Não foi possível confirmar uma versão estável."),
        NETWORK("Não foi possível acessar o GitHub. Confira a conexão."),
        TIMEOUT("O GitHub demorou para responder."), HTTP("GitHub indisponível para consulta.")
    }

    // Kept independent: an Android-only release must not trigger a bridge update.
    const val BUNDLED_BRIDGE = "1.2.0"
    private val bridgeLine = Regex("""Bridge: ($NUM\.$NUM\.$NUM)""")
    private fun announced(body: String?): String? {
        val line = body?.lineSequence()?.filter { it.startsWith("Bridge:") }?.singleOrNull() ?: return null
        return bridgeLine.matchEntire(line)?.groupValues?.get(1)?.takeIf(::stable)
    }

    @JvmStatic fun bridgeNotice(a: Main): String? {
        val installed = a.bridgeVersion?.removePrefix("v") ?: return null
        if (!a.online || !a.linked()) return null
        val p = prefs(a)
        val remote = p.getString("bridge", null)
        val latest = if (remote != null && newer(remote, BUNDLED_BRIDGE) &&
            p.getString("source", null) == slug(a) && repo(slug(a)) &&
            fresh(p.getLong("at", 0), a.now()) && p.getString("error", "").isNullOrEmpty()
        ) remote.removePrefix("v") else BUNDLED_BRIDGE
        val versions = when {
            installed == "legacy" -> "Sua ponte não informa a versão. A mais atual é $latest."
            newer(latest, installed) -> "Sua versão da ponte é $installed e a mais atual é $latest."
            else -> return null
        }
        return "$versions Peça ao Hermes para atualizá-la."
    }

    @JvmStatic fun bridgeOutdated(a: Main) = bridgeNotice(a) != null

    class Result @JvmOverloads constructor(@JvmField val tag: String, @JvmField val error: Error,
        @JvmField val waitSeconds: Long, @JvmField val bridge: String? = null) {
        constructor(error: Error) : this("", error, 0)
    }

    @JvmStatic fun seconds(s: String?) = if (s != null && digits.matches(s)) s.toLong() else 0L

    @JvmStatic @Throws(IOException::class)
    fun response(code: Int, input: InputStream?, retry: String?, reset: String?, now: Long): Result {
        if (code == 404) return Result(Error.MISSING)
        if (code == 403 || code == 429) {
            val delay = maxOf(seconds(retry), seconds(reset) - now).coerceIn(60L, DAY)
            return Result("", Error.RATE, delay)
        }
        if (code != 200) return Result(Error.HTTP)
        if (input == null) return Result(Error.INVALID)
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        val deadline = System.nanoTime() + 12_000_000_000L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (System.nanoTime() - deadline >= 0) throw SocketTimeoutException()
            if (bytes.size() + n > LIMIT) return Result(Error.INVALID)
            bytes.write(buffer, 0, n)
        }
        // Only a plain version line is recognized in release notes. Never follow an asset or URL.
        try {
            val reader = InputStreamReader(bytes.toByteArray().inputStream(), Charsets.UTF_8.newDecoder())
            JsonReader(reader).use { r ->
                var tag: String? = null
                var bodySeen = false
                var bridge: String? = null
                var draftSeen = false
                var preSeen = false
                r.beginObject()
                while (r.hasNext()) {
                    when (r.nextName()) {
                        "tag_name" -> {
                            if (tag != null || r.peek() != JsonToken.STRING) return Result(Error.INVALID)
                            tag = r.nextString()
                        }
                        "body" -> {
                            if (bodySeen) return Result(Error.INVALID)
                            bodySeen = true
                            if (r.peek() == JsonToken.STRING) bridge = announced(r.nextString()) else r.skipValue()
                        }
                        "draft" -> {
                            if (draftSeen || r.peek() != JsonToken.BOOLEAN || r.nextBoolean()) return Result(Error.INVALID)
                            draftSeen = true
                        }
                        "prerelease" -> {
                            if (preSeen || r.peek() != JsonToken.BOOLEAN || r.nextBoolean()) return Result(Error.INVALID)
                            preSeen = true
                        }
                        else -> r.skipValue()
                    }
                }
                r.endObject()
                if (draftSeen && preSeen && tag != null && stable(tag) && r.peek() == JsonToken.END_DOCUMENT) {
                    return Result(tag, Error.NONE, 0, bridge?.takeUnless { newer(it, tag) })
                }
            }
        } catch (_: IOException) {
            return Result(Error.INVALID)
        } catch (_: RuntimeException) {
            return Result(Error.INVALID)
        }
        return Result(Error.INVALID)
    }

    fun interface Transport {
        @Throws(IOException::class) fun fetch(slug: String): Result
    }

    @Throws(IOException::class)
    private fun fetch(slug: String): Result {
        if (!repo(slug) || CookieHandler.getDefault() != null) return Result(Error.HTTP)
        val url = URL("https://api.github.com/repos/$slug/releases/latest")
        val c = url.openConnection() as HttpsURLConnection
        try {
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = 5000
            c.readTimeout = 6000
            c.requestMethod = "GET"
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "Hermes-Manager")
            c.setRequestProperty("X-GitHub-Api-Version", "2026-03-10")
            val code = c.responseCode
            if (code != 200) {
                val reset = if (c.getHeaderField("X-RateLimit-Remaining") == "0") c.getHeaderField("X-RateLimit-Reset") else null
                return response(code, null, c.getHeaderField("Retry-After"), reset, System.currentTimeMillis() / 1000)
            }
            if (c.contentLengthLong > LIMIT) return Result(Error.INVALID)
            return c.inputStream.use { response(code, it, null, null, 0) }
        } finally {
            c.disconnect()
        }
    }

    // Admission, preference writes and UI updates are serialized on the main thread.
    @JvmField var fixture: Transport? = null
    @JvmField var fixtureVersion: String? = null
    @JvmField var fixtureRepo: String? = null
    private var flight: Any? = null
    private var current = WeakReference<Main>(null)

    @JvmStatic fun bench(a: Main) = a.packageName.endsWith(".bench")
    @JvmStatic fun prefs(a: Main): SharedPreferences = a.getSharedPreferences("release-checks", 0)
    @JvmStatic fun slug(a: Main): String? = if (bench(a) && fixture != null) fixtureRepo else a.getString(R.string.release_repo)
    @JvmStatic fun version(a: Main): String? {
        if (bench(a) && fixture != null) return fixtureVersion
        return try {
            a.packageManager.getPackageInfo(a.packageName, 0).versionName
        } catch (_: Exception) {
            null
        }
    }

    private fun settings(a: Main) = a.open && !a.isDestroyed && !a.isFinishing && a.page == 3

    @JvmStatic fun section(a: Main) {
        if (!repo(slug(a))) return
        Controls.section(a, "Atualizações")
        val panel = Panel(a)
        a.body.addView(panel, -1, -2)
        panel.paint()
    }

    @JvmStatic fun visible(a: Main) {
        if (!settings(a) || !repo(slug(a))) return
        current = WeakReference(a)
        refresh(a)
        if (prefs(a).getBoolean(AUTO, true)) start(a, false)
    }

    private fun refresh(a: Main?) {
        if (a == null || !settings(a)) return
        a.body.findViewWithTag<Panel>(PANEL)?.paint()
    }

    @JvmStatic fun start(a: Main, manual: Boolean) {
        if (!settings(a) || flight != null) return
        val slug = slug(a) ?: return
        if (!repo(slug) || !local(version(a))) return
        val transport = if (bench(a)) fixture ?: return else Transport(::fetch)
        val p = prefs(a)
        val now = a.now()
        if (slug == p.getString("source", "")) {
            val attempt = p.getLong("attempt", 0)
            if (!manual && (fresh(attempt, now) || fresh(p.getLong("at", 0), now))) return
            if (p.getLong("until", 0) > now && now >= attempt) return
        }
        current = WeakReference(a)
        val id = Any()
        flight = id
        p.edit().putString("source", slug).putLong("attempt", now)
            .remove("at").remove("until").remove("tag").remove("bridge").remove("error").apply()
        refresh(a)
        val ui = Handler(Looper.getMainLooper())
        val timeout = Runnable { finish(id, p, Result(Error.TIMEOUT)) }
        ui.postDelayed(timeout, 15000)
        Thread({
            val result = try {
                transport.fetch(slug)
            } catch (_: SocketTimeoutException) {
                Result(Error.TIMEOUT)
            } catch (_: IOException) {
                Result(Error.NETWORK)
            } catch (_: RuntimeException) {
                Result(Error.NETWORK)
            }
            ui.post {
                ui.removeCallbacks(timeout)
                finish(id, p, result)
            }
        }, "ReleaseCheck").start()
    }

    private fun finish(id: Any, p: SharedPreferences, result: Result) {
        if (flight !== id) return
        flight = null
        val a = current.get()
        val now = a?.now() ?: (System.currentTimeMillis() / 1000)
        p.edit().putLong("at", now).putString("tag", result.tag).putString("error", result.error.text)
            .putString("bridge", result.bridge).putLong("until", now + result.waitSeconds).apply()
        refresh(a)
    }

    class Panel(@JvmField val a: Main) : LinearLayout(a) {
        @JvmField val status = a.label("", 16, a.fg)
        @JvmField val check: TextView
        @JvmField val open: TextView
        @JvmField val automatic = MaterialSwitch(a)
        @JvmField val expire = Runnable { paint() }
        @JvmField var target: String? = null

        init {
            tag = PANEL
            orientation = VERTICAL
            status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            status.setPadding(0, a.dp(3), 0, a.dp(9))
            addView(status, -1, -2)
            open = Controls.action(a, "Ver versão no GitHub", true) {
                val url = target
                paint()
                if (settings(a) && url != null && url == target && !bench(a)) {
                    try {
                        a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
                    } catch (_: RuntimeException) {
                        status.text = "Não foi possível abrir o GitHub neste aparelho."
                    }
                }
            }
            addView(open, -1, -2)
            automatic.text = "Verificar ao abrir Ajustes"
            automatic.setTextColor(a.fg)
            automatic.textSize = 16f
            automatic.minHeight = a.dp(52)
            automatic.switchPadding = a.dp(10)
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            automatic.thumbTintList = ColorStateList(states, intArrayOf(a.accent, a.muted))
            automatic.trackTintList = ColorStateList(states, intArrayOf(a.soft, a.panel))
            automatic.isChecked = prefs(a).getBoolean(AUTO, true)
            automatic.setOnCheckedChangeListener { _, on ->
                prefs(a).edit().putBoolean(AUTO, on).apply()
                if (on) visible(a)
            }
            addView(automatic, -1, -2)
            addView(a.label("O GitHub vê seu IP na consulta diária.", 14, a.muted), -1, -2)
            addView(View(a), 1, a.dp(10))
            check = Controls.action(a, "Verificar agora", false) { start(a, true) }
            addView(check, -1, -2)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(expire)
            super.onDetachedFromWindow()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            paint()
        }

        fun paint() {
            removeCallbacks(expire)
            target = null
            val p = prefs(a)
            val now = a.now()
            val installed = version(a)
            val repo = slug(a)
            val at = if (repo == p.getString("source", "")) p.getLong("at", 0) else 0L
            val tag = p.getString("tag", "").orEmpty()
            val error = p.getString("error", "").orEmpty()
            val valid = local(installed)
            val fresh = fresh(at, now)
            val until = p.getLong("until", 0)
            val limited = fresh && until > now
            var text = if (valid) "Instalada: $installed" else "Versão instalada não reconhecida."
            if (flight != null) text += "\nConsultando o GitHub…" else if (valid && fresh) {
                when {
                    error.isNotEmpty() -> text += "\n$error"
                    newer(tag, installed) -> {
                        target = link(repo, tag)
                        text = "Versão ${tag.removePrefix("v")} disponível\n$text"
                    }
                    stable(tag) -> text += "\nNenhuma versão mais nova."
                    else -> text += "\n${Error.INVALID.text}"
                }
                val label = if (error.isEmpty()) "Verificação" else "Tentativa"
                text += "\n$label · ${a.date(at, "dd/MM HH:mm")}"
                if (limited) text += "\nTente após ${a.date(until, "dd/MM HH:mm:ss")}."
                val next = if (limited) until else at + DAY
                if (isAttachedToWindow) postDelayed(expire, 1000 * (next - now))
            }
            status.text = text
            status.setTextColor(if (target != null) a.accent else a.fg)
            val notice = a.body.findViewWithTag<TextView>("release-notice")
            if (notice != null) {
                notice.text = if (target == null) "" else "Atualização disponível · ${tag.removePrefix("v")}   ›"
                notice.visibility = if (target == null) GONE else VISIBLE
                notice.setOnClickListener { open.performClick() }
            }
            open.visibility = if (target == null) GONE else VISIBLE
            check.isEnabled = valid && flight == null && !limited
            check.alpha = if (check.isEnabled) 1f else .55f
            automatic.isEnabled = valid
        }
    }
}
