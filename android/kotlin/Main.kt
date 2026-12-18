

package br.com.tchello.pace

import android.app.AlertDialog
import android.app.Dialog
import android.content.DialogInterface
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsetsController
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch
import org.json.JSONObject

open class Main : ComponentActivity() {
    companion object {
        @JvmField val PT: Locale = Locale.forLanguageTag("pt-BR")
        @JvmField val SP: ZoneId = Pace.REPORT_OFFSET
        @JvmField val NAMES = arrayOf("Plano semanal", "Atividade", "Gateway", "Ajustes")
        const val PERSONAL = "personal-v2"
        const val MINI = "chronos-3-mini@452ad96b913e2b78"
        const val PROJECTED = "projection-v2"

        // Keep each route's three quantiles together. Mini cannot remove a personal anchor.
        @JvmStatic fun combine(hours: Int, personal: DoubleArray?, mini: FloatArray?, pred: Array<DoubleArray?>, j: Int): String {
            if (hours == 24 || mini == null || hours == 48 && personal != null) {
                pred[j] = personal
                return PERSONAL
            }
            pred[j] = DoubleArray(3) { i ->
                if (personal == null) mini[i].toDouble() else (personal[i] + mini[i]) / 2
            }
            return if (personal == null) MINI else "$PERSONAL+$MINI"
        }

        @JvmStatic fun issuedSource(source: String, raw: DoubleArray?, shown: DoubleArray?): String = when {
            raw == null -> "$PROJECTED:dias-semelhantes"
            raw.contentEquals(shown) -> source
            else -> "$source+$PROJECTED:monotone"
        }

        @JvmStatic fun terminalJob(result: String?) = result == "replaced" || result == "rejected"
    }

    private lateinit var model: ManagerViewModel
    private var rendered: ManagerViewModel.UiState? = null
    // Public mirrors for synchronous Views and the synthetic fixture. Only Main mutates Views.
    lateinit var worker: ExecutorService
    lateinit var s: Store
    lateinit var body: LinearLayout
    lateinit var scroll: ScrollView
    lateinit var dock: Dock
    @JvmField var dialog: Dialog? = null
    @JvmField var p = Pace()
    @JvmField var forecast: Projection? = null
    @JvmField var q: Array<DoubleArray?> = arrayOfNulls(3)
    @JvmField var five: FiveHour.Result? = null
    @JvmField var shortSelected: Boolean = true
    @JvmField var horizons = intArrayOf(6, 24, 48)
    @JvmField var pos = IntArray(4)
    @JvmField var open = false
    @JvmField var prompt = false
    @JvmField var busy = false
    @JvmField var online = false
    @JvmField var enabled = false
    @JvmField var waiting = false
    @JvmField var active = false
    @JvmField var testing = false
    @Volatile @JvmField var epoch = 0
    @JvmField var page = 0
    @JvmField var group = 0
    @JvmField var scope = 0
    @JvmField var hour = -1
    @JvmField var day = -1L
    @JvmField var checked = 0L
    @JvmField var uptime = -1L
    @JvmField var workCount = -1
    @JvmField var message = ""
    @JvmField var state = "Sem leitura"
    @JvmField var engine = "Histórico pessoal"
    @JvmField var progress = ""
    @JvmField var miniResult = ""
    @JvmField var pending: Uri? = null
    @JvmField var fg = 0
    @JvmField var bg = 0
    @JvmField var accent = 0
    @JvmField var panel = 0
    @JvmField var tint = 0
    @JvmField var muted = 0
    @JvmField var soft = 0
    @JvmField var disk = 0
    @JvmField var error = 0
    @JvmField var track = 0
    @JvmField var dark = false
    @JvmField var subscription = false
    @JvmField var metric = -1
    @JvmField val mainThread = Handler(Looper.getMainLooper())
    @JvmField val poll = Runnable {
        if (open && page == 2 && !busy && !testing && waiting && job().isNotEmpty()) request("status")
    }
    private var dispatchPermit: String? = null
    private var challenge: CancellationSignal? = null
    private var lastCheck = 0L
    private var stoppedAt = 0L
    private var analysisConfirmed = false
    private var expiry: PlanExpiry? = null

    fun hasDock() = ::dock.isInitialized
    fun hasBody() = ::body.isInitialized
    fun hasScroll() = ::scroll.isInitialized
    fun dockOrNull(): Dock? = if (hasDock()) dock else null
    fun bodyOrNull(): LinearLayout? = if (hasBody()) body else null
    fun scrollOrNull(): ScrollView? = if (hasScroll()) scroll else null
    fun dp(n: Float) = Math.round(n * resources.displayMetrics.density)
    fun dp(n: Int) = dp(n.toFloat())
    fun font() = resources.configuration.fontScale
    fun width() = resources.configuration.screenWidthDp
    fun narrow() = width() < 356
    fun large() = font() > 1.2f || width() < 305
    fun c(x: String) = Color.parseColor(x)
    fun fmt(n: Double) = String.format(PT, "%.1f", n)
    fun number(n: Double): String = when {
        Math.abs(n - Math.rint(n)) < .000001 -> Math.round(n).toString()
        n > 0 && n < .05 -> "<0,1"
        n > 99.95 && n < 100 -> ">99,9"
        else -> fmt(n)
    }
    fun percent(n: Double) = when {
        n > 0 && n < .05 -> "<0,1"
        n > 99.95 && n < 100 -> ">99,9"
        else -> fmt(n)
    } + "%"
    fun date(t: Long, pattern: String): String = Instant.ofEpochSecond(t).atZone(SP).format(DateTimeFormatter.ofPattern(pattern, PT))
    open fun now() = System.currentTimeMillis() / 1000
    // Fresh through age 900 inclusive, never through renewal.
    fun planDeadline() = minOf(p.t + 901, if (p.reset > 0) p.reset else Long.MAX_VALUE)
    fun stale(): Boolean {
        val at = now()
        return p.t <= 0 || at < p.t || at >= planDeadline()
    }
    fun linked() = s.pref.contains("url")
    fun heading(tab: Int): String {
        if (tab != 0) return NAMES[tab]
        if (!linked()) return "Hermes Manager"
        if (s.planProvider == "none") return "Visão geral"
        val short = FivePanel.present(this)
        if (s.planProvider == "anthropic") return if (short) "Claude · Plano" else "Claude · Semana"
        return if (short) "Plano" else NAMES[tab]
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(true)
        window.setDecorFitsSystemWindows(false)
        window.isNavigationBarContrastEnforced = false
        // Scope the factory to this Application too; a process-wide default factory
        // can retain another Application when the host creates a new sandbox.
        model = ViewModelProvider(this, ViewModelProvider.AndroidViewModelFactory(application))[ManagerViewModel::class.java]
        worker = model.worker
        s = model.store
        epoch = model.state.value.session
        applyAnalysis(model.state.value.analysis)
        subscription = s.pref.getBoolean("subscription_only", false)
        metric = s.pref.getInt("usage_metric", -1)
        palette()
        savedInstanceState?.let { b ->
            page = b.getInt("page")
            group = b.getInt("group")
            day = b.getLong("day", -1)
            scope = b.getInt("scope")
            hour = b.getInt("hour", -1)
            subscription = b.getBoolean("subscription")
            metric = b.getInt("metric", -1)
            shortSelected = b.getBoolean("shortSelected", true)
            b.getIntArray("scroll")?.let { pos = it }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.state.collect(::render) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        remember()
        outState.putInt("page", page)
        outState.putInt("group", group)
        outState.putLong("day", day)
        outState.putBoolean("subscription", subscription)
        outState.putInt("metric", metric)
        outState.putInt("scope", scope)
        outState.putInt("hour", hour)
        outState.putBoolean("shortSelected", shortSelected)
        outState.putIntArray("scroll", pos.clone())
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    fun palette() {
        val theme = s.pref.getInt("appearance", 0)
        dark = theme == 2 || (theme == 0 && resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
        fg = c(if (dark) "#efeff9" else "#191b25")
        bg = c(if (dark) "#14151d" else "#faf9ff")
        accent = c(if (dark) "#b5c4ff" else "#404f94")
        panel = c(if (dark) "#21232e" else "#eeedf6")
        tint = c(if (dark) "#282b37" else "#e6e6f1")
        soft = c(if (dark) "#29365e" else "#dce2ff")
        error = c(if (dark) "#ffb4ab" else "#a73327")
        if (Build.VERSION.SDK_INT >= 31) {
            accent = getColor(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_700)
            fg = getColor(if (dark) android.R.color.system_neutral1_50 else android.R.color.system_neutral1_900)
            bg = getColor(if (dark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_10)
            soft = getColor(if (dark) android.R.color.system_accent1_800 else android.R.color.system_accent1_100)
            panel = Screen.blend(bg, accent, if (dark) .095f else .055f)
            tint = Screen.blend(bg, accent, if (dark) .16f else .10f)
        }
        disk = if (dark) Screen.blend(tint, fg, .18f) else Color.WHITE
        muted = Screen.blend(fg, bg, .24f)
        track = Screen.blend(panel, fg, .17f)
        PaceUI.colors(this)
        window.setBackgroundDrawable(ColorDrawable(bg))
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.decorView.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
    }

    // Only while looking at the short plan. One sync after the current UTC bucket
    // closes; no service, retrospective issuance or polling on the other tabs.
    private fun viewingShort(): Boolean {
        val f = five ?: return false
        val at = now()
        return open && page == 0 && (shortSelected || !Screen.hasWeek(p)) && linked() &&
            !isDestroyed && !isFinishing && pending == null && at in f.at until f.reset && at - f.at <= 900
    }

    private val shortTick = object : Runnable {
        override fun run() {
            if (!viewingShort()) return
            if (!hasWindowFocus() || busy || testing || prompt || dialog != null || !hasDock() ||
                dock.dead || dock.touching || dock.drag || dock.settle != null) {
                mainThread.postDelayed(this, 30_000)
                return
            }
            request("sync")
        }
    }

    fun scheduleShortTick() {
        mainThread.removeCallbacks(shortTick)
        if (viewingShort()) mainThread.postDelayed(shortTick, (303L - now() % 300L) * 1000L)
    }

    private val firstReading = object : Runnable {
        override fun run() {
            if (!open || p.t > 0 || five != null || !linked() || isDestroyed || s.planProvider == "none") return
            if (page == 0 && !busy && !testing && !prompt && dialog == null && hasDock() && !dock.touching && dock.settle == null) {
                request("sync")
            } else mainThread.postDelayed(this, 30_000)
        }
    }

    override fun onResume() {
        super.onResume()
        if (open) return
        open = true
        if (pending != null) return request("pair")
        if (!linked()) return show()
        val elapsed = SystemClock.elapsedRealtime()
        if (s.pruneDue() || p.t > 0 && p.used.isNotEmpty() && p.used.firstKey() < now() - 90 * Pace.DAY) {
            s.pruneV2()
            lastCheck = 0
            model.clearAnalysis()
            applyAnalysis(model.state.value.analysis)
        }
        val recent = lastCheck > 0 && elapsed - lastCheck < 30_000
        when {
            page == 2 && recent -> request("status")
            stoppedAt > 0 && recent && !stale() && forecast != null -> show()
            else -> request("sync")
        }
    }

    override fun onStop() {
        // A system credential window may temporarily hide us. It cannot grant a send by itself.
        if (!prompt && open) suspendView()
        super.onStop()
    }

    override fun onDestroy() {
        val attempt = challenge
        challenge = null
        attempt?.cancel()
        if (open) suspendView()
        mainThread.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    fun remember() {
        val pane = scrollOrNull() ?: return
        if (pane.height > 0 && pane.tag == page && dockOrNull()?.dead != true) pos[page] = pane.scrollY
    }

    private fun suspendView() {
        cancelExpiry()
        mainThread.removeCallbacksAndMessages(null)
        stoppedAt = SystemClock.elapsedRealtime()
        if (busy) {
            lastCheck = 0
            analysisConfirmed = false
            forecast = null
        }
        remember()
        open = false
        epoch = model.suspendSession(epoch, busy)
        rendered = null
        online = false
        active = false
        enabled = false
        busy = false
        testing = false
        progress = ""
        dispatchPermit = null
        dialog?.dismiss()
        dialog = null
        dockOrNull()?.stop()
    }

    open fun auth(admin: Boolean) {
        if (!admin || prompt || !canRestart() || isFinishing || isDestroyed) return
        prompt = true
        val id = epoch
        val attempt = CancellationSignal()
        challenge = attempt
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        BiometricPrompt.Builder(this).setTitle("Autorizar reinício").setAllowedAuthenticators(authenticators)
            .build().authenticate(attempt, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (challenge !== attempt) return
                    prompt = false
                    challenge = null
                    if (id == epoch && !isDestroyed && errorCode != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                        Toast.makeText(this@Main, errString, Toast.LENGTH_LONG).show()
                    }
                }

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    lifecycleScope.launch {
                        lifecycle.withResumed { authorized(attempt, id) }
                    }
                }
            })
    }

    private fun authorized(attempt: CancellationSignal, id: Int) {
        if (challenge !== attempt || attempt.isCanceled) return
        challenge = null
        prompt = false
        if (id != epoch || isDestroyed || isFinishing || !canRestart()) return
        val key = UUID.randomUUID().toString()
        if (s.pref.edit().putString("job", key).commit()) {
            dispatchPermit = key
            try { request("restart") } finally { dispatchPermit = null }
        } else {
            state = "Não foi possível salvar o pedido"
            online = false
            show()
            Toast.makeText(this, "Pedido não enviado", Toast.LENGTH_LONG).show()
        }
    }

    fun job() = s.pref.getString("job", "").orEmpty()
    fun canRestart() = open && pending == null && page == 2 && active && online && enabled && !waiting && !busy && !testing && job().isEmpty()

    fun progress(e: Int, text: String) {
        runOnUiThread {
            if (e == epoch && open && busy) {
                progress = text
                dockOrNull()?.updateProgress()
            }
        }
    }

    private fun snapshot() = ManagerViewModel.Analysis(p, q, forecast, engine, analysisConfirmed, five)

    private fun applyAnalysis(data: ManagerViewModel.Analysis) {
        p = data.pace
        q = data.quantiles
        forecast = data.forecast
        engine = data.engine
        analysisConfirmed = data.confirmed
        five = data.five?.takeIf { now() in it.at until it.reset }
    }

    // The VM cannot dispatch from a raw operation string or a restored job ID. This
    // command has no Activity reference and cannot be consumed twice, even after rotation.
    class Dispatch private constructor(val op: String, val key: String, val file: Uri?) {
        private val used = AtomicBoolean()
        fun claim() = used.compareAndSet(false, true)

        companion object {
            fun take(owner: Main, op: String): Dispatch? {
                if (!owner.open || owner.busy || owner.testing || owner.prompt) return null
                val key = owner.job()
                if (op == "restart") {
                    if (owner.dispatchPermit != key || key.isEmpty() || owner.pending != null) return null
                    owner.dispatchPermit = null
                }
                return Dispatch(op, key, owner.pending).also { owner.pending = null }
            }
        }
    }

    open fun request(op: String) {
        val dispatch = Dispatch.take(this, op) ?: return
        mainThread.removeCallbacks(poll)
        if (op != "status" && op != "restart") mainThread.removeCallbacks(firstReading)
        // Keep the production clock live during I/O and snapshot a synthetic clock override.
        // Never give a retained worker a bound Activity method.
        val wall = Clock.systemUTC()
        val before = wall.instant().epochSecond
        val at = now()
        val clock = if (at in before..wall.instant().epochSecond) wall else Clock.fixed(Instant.ofEpochSecond(at), wall.zone)
        model.start(epoch, s, dispatch, snapshot(), horizons.clone(), clock)
        render(model.state.value)
    }

    fun testMini() {
        if (busy || testing || !open || prompt) return
        model.testMini(epoch, s, snapshot())
        render(model.state.value)
    }

    // Admission updates are applied synchronously for taps. The lifecycle collector delivers
    // subsequent snapshots, conflating progress but never losing the final committed image.
    private fun render(ui: ManagerViewModel.UiState) {
        if (!open || ui.session != epoch || ui === rendered || isDestroyed) return
        rendered = ui
        when (val task = ui.task) {
            ManagerViewModel.Idle -> Unit
            is ManagerViewModel.Loading -> {
                val starting = !busy
                busy = true
                progress = task.progress
                if (task.gateway) online = false else message = ""
                if (ui.analysis.pace !== p || ui.analysis.five !== five) {
                    val cold = p.t == 0L
                    applyAnalysis(ui.analysis)
                    if (day < 0 && p.t > 0) day = Screen.day(p.t)
                    if (starting || (cold || page == 0) && dialog == null && (!hasDock() || !dock.touching && dock.settle == null)) show()
                } else if (starting) show() else dockOrNull()?.updateProgress()
            }
            is ManagerViewModel.Synced -> {
                busy = false
                progress = ""
                message = task.message
                applyAnalysis(ui.analysis)
                if (task.success) lastCheck = SystemClock.elapsedRealtime()
                if (day < 0) day = Screen.day(if (p.t > 0) p.t else now())
                if (p.t == 0L && five == null && linked() && (task.success || task.incomplete) && s.planProvider != "none") {
                    mainThread.postDelayed(firstReading, 60_000)
                }
                redrawAfterSync()
            }
            is ManagerViewModel.Gateway -> {
                gatewayResult(task.response != null, task.response, task.key, ui.session)
                if (task.reconcile) reconcileOnce(task.key, ui.session)
                if (task.message.startsWith("Desbloqueie")) Toast.makeText(this, task.message, Toast.LENGTH_LONG).show()
            }
            ManagerViewModel.Testing -> {
                testing = true
                miniResult = "Testando neste aparelho…"
                show()
            }
            is ManagerViewModel.Tested -> {
                testing = false
                miniResult = task.text
                if (page == 2) request("status") else show()
            }
        }
    }

    private fun redrawAfterSync() {
        val session = epoch
        object : Runnable {
            override fun run() {
                if (!open || epoch != session || busy || testing || prompt) return
                if (dialog != null || hasDock() && (dock.touching || dock.drag || dock.settle != null)) {
                    mainThread.postDelayed(this, 120)
                    return
                }
                if (page == 2) request("status") else show()
            }
        }.run()
    }

    fun reconcileOnce(key: String, session: Int) {
        mainThread.postDelayed({
            if (session == epoch && open && page == 2 && !busy && !testing && !prompt && key.isNotEmpty() && key == job()) request("status")
        }, 5_000)
    }

    @JvmField var bridgeVersion: String? = null

    fun gatewayResult(success: Boolean, value: JSONObject?, key: String, e: Int) {
        if (!open || e != epoch) return
        val response = value?.takeIf { success }
        mainThread.removeCallbacks(poll)
        busy = false
        progress = ""
        online = response != null
        // Only pinned, authenticated status results identify the running bridge.
        bridgeVersion = when {
            response == null || response.opt("service") !is String || response.opt("enabled") !is Boolean -> null
            !response.has("bridge_version") -> "legacy" // released builds before 1.2
            else -> (response.opt("bridge_version") as? String)?.takeIf(Releases::stable)
        }
        enabled = response?.optBoolean("enabled") == true
        waiting = response?.optBoolean("busy") == true
        active = response?.optString("service") == "active"
        val count = response?.opt("work_count")
        val agents = if (count is Int || count is Long) (count as Number).toLong() else -1L
        workCount = if (agents in 0L..Int.MAX_VALUE.toLong()) agents.toInt() else -1
        if (response != null) {
            checked = response.optLong("checked", 0)
            uptime = response.optLong("uptime", -1)
        }
        state = when {
            !online -> "Sem confirmação"
            active -> "Em funcionamento"
            else -> "Serviço indisponível"
        }
        var receiptPending = false
        if (key.isNotEmpty() && key == job()) {
            val result = response?.optString("job").orEmpty()
            if (terminalJob(result)) {
                state = if (result == "replaced") "O Gateway mudou de instância" else "Pedido recusado · não executado"
                s.pref.edit().remove("job").commit()
            } else {
                receiptPending = result == "waiting"
                waiting = waiting || receiptPending
                state = if (receiptPending) "Reinício em andamento" else "Reinício não confirmado"
            }
        }
        show()
        // A verified waiting receipt, not cooldown alone, starts a status-query chain.
        if (page == 2 && receiptPending) mainThread.postDelayed(poll, 5_000)
    }

    @Deprecated("Mantém o código de resultado do seletor de vínculo")
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7 && resultCode == RESULT_OK && data != null) {
            pending = data.data
            if (open) request("pair")
        }
    }

    @Suppress("DEPRECATION")
    fun pair() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 7)
    }

    fun showDialog(d: Dialog) {
        if (!open) return
        dialog?.dismiss()
        dialog = d
        d.window?.decorView?.importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        d.setOnDismissListener {
            if (dialog === it) {
                dialog = null
                wakeExpiry()
            }
        }
        d.show()
        if (d is AlertDialog) {
            for (button in intArrayOf(DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL)) {
                d.getButton(button)?.apply {
                    setTextColor(accent)
                    isAllCaps = false
                    minHeight = dp(48)
                }
            }
        }
    }

    fun alert() = AlertDialog.Builder(this, if (dark) android.R.style.Theme_Material_Dialog_Alert else android.R.style.Theme_Material_Light_Dialog_Alert)
    fun explain(title: String, content: String) {
        showDialog(alert().setTitle(title).setMessage(content).setPositiveButton("Fechar", null).create())
    }
    fun box(row: Boolean) = LinearLayout(this).apply {
        orientation = if (row) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }
    fun shape(color: Int, r: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
    }
    fun touch(v: View, fill: Int, radius: Int, action: Runnable) {
        val ripple = ColorStateList.valueOf((fg and 0xffffff) or 0x22000000)
        v.background = RippleDrawable(ripple, shape(fill, radius), shape(Color.WHITE, radius))
        v.setOnClickListener { action.run() }
        v.isFocusable = true
        v.minimumHeight = dp(48)
    }
    fun label(text: String, size: Int, color: Int) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
        includeFontPadding = false
        setPadding(0, dp(3), 0, dp(3))
        fontFeatureSettings = "tnum"
        if (size >= 18) {
            typeface = Typeface.create(Typeface.DEFAULT, if (size >= 22) 620 else 540, false)
            letterSpacing = -.018f
        }
    }
    fun line(text: String, size: Int) = label(text, size, fg).also { body.addView(it, -1, -2) }
    fun button(text: String, primary: Boolean, action: Runnable) = label(text, 16, if (primary) bg else accent).apply {
        typeface = Typeface.create(Typeface.DEFAULT, 540, false)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(6), dp(12), dp(6))
        touch(this, if (primary) accent else tint, 36, action)
        minimumHeight = dp(if (primary) 56 else 48)
    }
    fun action(text: String, fn: Runnable) {
        space(10)
        body.addView(button(text, true, fn), -1, -2)
    }
    fun space(n: Int) = body.addView(View(this), 1, dp(n))
    fun flex(l: LinearLayout, v: View) = l.addView(v, LinearLayout.LayoutParams(0, -2, 1f))

    fun go(n: Int) {
        if (!open) return
        remember()
        page = n
        if (n == 2 && linked() && !busy && !testing) request("status") else show()
    }

    fun show() {
        if (!open) return
        remember()
        cancelExpiry()
        dockOrNull()?.stop()
        if (!hasBody()) body = box(false)
        five = five?.takeIf { now() in it.at until it.reset }
        dock = Dock(this)
        setContentView(dock)
        dock.display(page)
        if (page == 3) Releases.visible(this)
    }

    fun selectShort(short: Boolean) {
        if (shortSelected == short) return
        shortSelected = short
        if (open && page == 0) {
            scrollOrNull()?.scrollTo(0, 0)
            pos[0] = 0
            show()
        }
    }

    private fun cancelExpiry() {
        val current = expiry ?: return
        mainThread.removeCallbacks(current)
        current.tree?.takeIf { it.isAlive }?.removeOnPreDrawListener(current)
        expiry = null
    }

    private fun wakeExpiry() {
        if (page == 0 && expiry?.tree != null) dock.invalidate()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) wakeExpiry()
        return handled
    }

    fun plan() {
        // A pane may be built off-screen. Retain its owner and recheck at the next idle frame.
        cancelExpiry()
        val at = now()
        var due = Long.MAX_VALUE
        if (p.t > 0 && at in p.t until planDeadline()) due = planDeadline()
        five?.let { short ->
            if (at in short.at until short.reset) {
                val staleAt = short.at + 901
                if (!short.stale && staleAt > at) due = minOf(due, staleAt)
                if (p.t > 0 && at < p.reset) due = minOf(due, p.reset)
                due = minOf(due, short.reset)
            }
        }
        if (open && hasDock() && due != Long.MAX_VALUE) {
            val timer = PlanExpiry(due)
            expiry = timer
            mainThread.postDelayed(timer, (due - at) * 1_000)
        }
        Screen.plan(this)
    }

    private inner class PlanExpiry(private val due: Long) : Runnable, ViewTreeObserver.OnPreDrawListener {
        val session = epoch
        val first = body.childCount
        val owner = dock
        val content = body
        var tree: ViewTreeObserver? = null

        private fun valid(): Boolean {
            if (expiry !== this) return false
            if (open && session == epoch && dock === owner && !owner.dead) return true
            cancelExpiry()
            return false
        }

        override fun run() {
            if (!valid()) return
            tree = owner.viewTreeObserver.also { it.addOnPreDrawListener(this) }
            owner.invalidate()
        }

        override fun onPreDraw(): Boolean {
            if (!valid()) return true
            if (page != 0 || dialog != null || owner.touching || owner.drag || owner.settle != null) return true
            cancelExpiry()
            val at = now()
            if (at < due) {
                // Wall time moved backwards; never poll a past deadline.
                expiry = this
                tree = null
                mainThread.postDelayed(this, (due - at) * 1_000)
                return true
            }
            if (five?.let { at >= it.reset } == true) {
                five = null
                show() // Rebuild the heading and, without a week, the empty state too.
                return false
            }
            // Retain the same ScrollView, header, progress and cached tabs at freshness changes.
            val previous = plot()
            val focused = previous?.hasFocus() == true
            val saved = body
            try {
                body = content
                content.removeViews(first, content.childCount - first)
                plan() // Schedule only the next strictly future deadline, if any.
                val current = plot()
                if (previous != null && current != null) {
                    if (previous.cursor >= 0 && (previous.cursor <= p.t || current.future.isNotEmpty())) current.read(previous.cursor)
                    if (focused) current.requestFocus()
                }
            } finally {
                body = saved
            }
            return false
        }

        private fun plot(): Explore? {
            for (i in first until content.childCount) {
                val child = content.getChildAt(i)
                if (child is Explore) return child
            }
            return null
        }
    }

    fun activity() = Screen.activity(this)
    fun gateway() = Controls.gateway(this)
}
