package br.com.tchello.pace

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.drawable.RippleDrawable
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
    const val ROW = "release-row"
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
    const val BUNDLED_BRIDGE = "1.4.1"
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
                    val wait = (seconds(reset) - now).coerceIn(0L, DAY)
                    return Result(tag, Error.NONE, wait, bridge?.takeUnless { newer(it, tag) })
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
            val reset = if (c.getHeaderField("X-RateLimit-Remaining") == "0") c.getHeaderField("X-RateLimit-Reset") else null
            val now = System.currentTimeMillis() / 1000
            if (code != 200) return response(code, null, c.getHeaderField("Retry-After"), reset, now)
            if (c.contentLengthLong > LIMIT) return Result(Error.INVALID)
            return c.inputStream.use { response(code, it, null, reset, now) }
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

    fun available(a: Main): String? {
        val source = slug(a)
        val p = prefs(a)
        if (!repo(source) || source != p.getString("source", null)) return null
        return p.getString("tag", null)?.takeIf { newer(it, version(a)) }
    }

    @JvmStatic fun section(a: Main) {
        if (!repo(slug(a))) return
        a.body.addView(Row(a), -1, -2)
    }

    @JvmStatic fun startup(a: Main) {
        current = WeakReference(a)
        start(a, false)
    }

    fun entered(a: Main) {
        visible(a)
        start(a, false)
    }

    @JvmStatic fun visible(a: Main) {
        if (!settings(a)) return
        current = WeakReference(a)
        refresh(a)
    }

    private fun refresh(a: Main?) {
        if (a == null || !a.open || a.isDestroyed || a.isFinishing) return
        val dock = a.dockOrNull() ?: return
        val latest = available(a)
        dock.tab(3).updateBadge(latest != null)
        dock.pages[3]?.findViewWithTag<Row>(ROW)?.paint(latest)
        a.dialog?.window?.decorView?.findViewWithTag<Panel>(PANEL)?.paint()
    }

    @JvmStatic fun start(a: Main, manual: Boolean) {
        if (a.isDestroyed || a.isFinishing || flight != null || (manual && !settings(a))) return
        val slug = slug(a) ?: return
        if (!repo(slug) || !local(version(a))) return
        val transport = if (bench(a)) fixture ?: return else Transport(::fetch)
        val p = prefs(a)
        val now = a.now()
        if (!manual && !p.getBoolean(AUTO, true)) return
        val same = slug == p.getString("source", "")
        if (same && p.getLong("until", 0) > now) return
        current = WeakReference(a)
        val id = Any()
        flight = id
        val edit = p.edit().putString("source", slug).putLong("attempt", now).remove("until").remove("error")
        if (!same) edit.remove("at").remove("tag").remove("bridge")
        edit.apply()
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
        val edit = p.edit().putString("error", result.error.text).putLong("until", now + result.waitSeconds)
        if (result.error == Error.NONE) {
            edit.putLong("at", now).putString("tag", result.tag).putString("bridge", result.bridge)
        }
        edit.apply()
        refresh(a)
    }

    private class Row(val a: Main) : LinearLayout(a) {
        private val value = a.label("", 14, a.muted)

        init {
            tag = ROW
            orientation = HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10))
            contentDescription = "Atualizações"
            ReadingState.setting(this, "Atualizações")
            SessionViews.action(this)
            a.touch(this, a.panel, 20) {
                if (settings(a)) PaceUI.sheet(a, "Atualizações", Panel(a))
            }
            val top = a.dp(4).toFloat()
            val bottom = a.dp(20).toFloat()
            val shape = a.shape(a.panel, 20).apply {
                cornerRadii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)
            }
            background = RippleDrawable(ColorStateList.valueOf((a.fg and 0xffffff) or 0x20000000), shape, null)
            val title = PaceUI.weight(a.label("Atualizações", 16, a.fg), 550)
            if (a.large() || a.narrow()) {
                val labels = a.box(false)
                labels.addView(title, -1, -2)
                labels.addView(value, -1, -2)
                a.flex(this, labels)
            } else {
                a.flex(this, title)
                value.maxWidth = a.dp(150)
                addView(value)
            }
            addView(a.label("  ›", 22, a.accent).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO })
            paint(available(a))
        }

        fun paint(latest: String?) {
            val installed = version(a)?.takeIf(::local)
            value.text = if (latest == null) installed.orEmpty() else "${latest.removePrefix("v")} disponível"
            value.visibility = if (value.text.isEmpty()) GONE else VISIBLE
            value.setTextColor(if (latest == null) a.muted else a.accent)
            stateDescription = value.text
        }
    }

    class Panel(@JvmField val a: Main) : LinearLayout(a) {
        @JvmField val status = a.label("", 14, a.muted)
        private val callout = a.box(true)
        private val latest = a.label("", 22, a.accent)
        private val installed = a.label("", 16, a.fg)
        @JvmField val check: TextView
        @JvmField val open: TextView
        @JvmField val automatic = MaterialSwitch(a)
        @JvmField val expire = Runnable { paint() }
        @JvmField var target: String? = null

        init {
            tag = PANEL
            orientation = VERTICAL
            status.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            val labels = a.box(false)
            labels.addView(a.label("Nova versão", 14, a.accent), -1, -2)
            labels.addView(latest, -1, -2)
            callout.background = a.shape(a.tint, 20)
            callout.setPadding(a.dp(14), a.dp(10), a.dp(8), a.dp(10))
            val stack = a.narrow() || a.large()
            if (stack) {
                callout.orientation = VERTICAL
                callout.addView(labels, -1, -2)
            } else a.flex(callout, labels)
            open = Controls.action(a, "GitHub ↗", false) {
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
            open.contentDescription = "Ver versão no GitHub"
            callout.addView(open, if (stack) -1 else -2, -2)
            addView(callout, -1, -2)
            val versions = SessionViews.pair(a, a.label("Versão instalada", 16, a.fg), installed)
            versions.minimumHeight = a.dp(56)
            addView(versions, -1, -2)
            automatic.text = "Busca automática"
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
                if (on) start(a, false)
            }
            addView(automatic, -1, -2)
            check = Controls.action(a, "Buscar agora", false) { start(a, true) }
            if (a.large() || a.narrow()) {
                addView(status, -1, -2)
                addView(check, -1, -2)
            } else {
                val footer = a.box(true)
                a.flex(footer, status)
                footer.addView(check)
                addView(footer, -1, -2)
            }
            paint()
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
            val p = prefs(a)
            val now = a.now()
            val version = version(a)
            val valid = local(version)
            installed.text = if (valid) version else "—"
            val source = slug(a)
            val same = source == p.getString("source", "")
            val tagName = available(a)
            target = link(source, tagName)
            latest.text = tagName?.removePrefix("v")
            callout.visibility = if (target == null) GONE else VISIBLE
            open.visibility = callout.visibility
            val until = if (same) p.getLong("until", 0) else 0L
            val limited = until > now
            val at = if (same) p.getLong("at", 0) else 0L
            val error = if (same) p.getString("error", "").orEmpty() else ""
            val stamp = a.date(at, "dd/MM HH:mm")
            var text = when {
                !valid -> "Versão instalada não reconhecida."
                flight != null -> "Verificando…"
                error.isNotEmpty() && target != null && at > 0 -> "$error\nVersão confirmada em $stamp."
                error.isNotEmpty() -> error
                at <= 0 || !stable(p.getString("tag", null)) -> "Ainda não consultado"
                target != null -> "Última busca · $stamp"
                else -> "Em dia · $stamp"
            }
            if (limited) {
                text += "\nTente após ${a.date(until, "dd/MM HH:mm:ss")}."
                if (isAttachedToWindow) postDelayed(expire, 1000 * (until - now))
            }
            status.text = text
            check.isEnabled = valid && flight == null && !limited
            check.alpha = if (check.isEnabled) 1f else .55f
            automatic.isEnabled = valid
        }
    }
}
