package br.com.tchello.pace

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TabWidget
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.annotation.RequiresApi
import kotlin.math.abs
import kotlin.math.ceil

/** TchelloUI Dock B: páginas, disco, tamanho e tinta leem a mesma posição. */
class Dock(@JvmField val a: Main) : FrameLayout(a) {
    @JvmField val pages = arrayOfNulls<ScrollView>(4)
    @JvmField val notices = arrayOfNulls<TextView>(4)
    @JvmField val deck = FrameLayout(a)
    @JvmField val bar: Capsule
    @JvmField var groups: ActivityPager? = null
    @JvmField var groupTouch = false
    @JvmField var groupSettling = false
    @JvmField val slop = ViewConfiguration.get(a).scaledTouchSlop
    @JvmField var active = a.page.toFloat()
    @JvmField var downX = 0f
    @JvmField var downY = 0f
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var offsetX = 0f
    private var offsetY = 0f
    private var lastX = 0f
    private var lastY = 0f
    @JvmField var origin = 0f
    @JvmField var eligible = false
    @JvmField var drag = false
    @JvmField var onBar = false
    @JvmField var dead = false
    @JvmField var edgeLeft = a.dp(24)
    @JvmField var edgeRight = a.dp(24)
    @JvmField var settle: ValueAnimator? = null
    @JvmField var tracker: VelocityTracker? = null
    @JvmField var swallowed = false
    @JvmField var touching = false
    @JvmField var pendingStatus = false
    // A zoomed chart owns its first tap until the double-tap deadline. It may
    // inspect only while its page is current and navigation has come to rest.
    internal var pendingTap: ChartGesture? = null
    internal fun navigating() = touching || drag || settle != null || tab(a.page).playing()
    @JvmField var target = -1
    @JvmField var restoreTab = -1
    @JvmField var pageFocus: View? = null
    @JvmField val status = Runnable { requestStatus() }
    @JvmField val trail = a.reading.trail
    private var unregister: Runnable? = null

    init {
        // History is independent of authorization. Never retain the old View tree.
        val previous = a.dockOrNull()
        if (previous != null && previous.bar.hasFocus() && !previous.isInTouchMode) {
            restoreTab = previous.bar.indexOfChild(previous.bar.focusedChild)
        }
        if (trail.isEmpty()) trail.add(0)
        visit(a.page)
        isMotionEventSplittingEnabled = false
        setBackgroundColor(a.bg)
        addView(deck, -1, -1)
        bar = Capsule()
        val lp = LayoutParams(a.dp(286), a.dp(67), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        lp.bottomMargin = a.dp(17)
        addView(bar, lp)
        setOnApplyWindowInsetsListener { _, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val g = insets.getInsets(WindowInsets.Type.systemGestures())
            edgeLeft = maxOf(g.left, a.dp(24))
            edgeRight = maxOf(g.right, a.dp(24))
            setPadding(b.left, b.top, b.right, b.bottom)
            insets
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Em janela estreita, ceder a margem externa antes de encolher os alvos.
        val safe = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
        val targets = pages.size * a.dp(48) + bar.paddingLeft + bar.paddingRight
        bar.layoutParams.width = minOf(safe, a.dp(286), maxOf(targets, safe - a.dp(30)))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun requestStatus() {
        if (pendingStatus && !dead && a.dock === this && a.open && a.page == 2 &&
            !a.busy && !a.testing && !a.prompt && !touching && settle == null && !tab(2).playing()) {
            pendingStatus = false
            // Main.show substitui a raiz inteira: aguardar a chegada do Gateway.
            if (a.linked()) a.request("status")
        }
    }

    private fun visit(n: Int) {
        val i = trail.indexOf(n)
        if (i < 0) trail.add(n) else trail.subList(i + 1, trail.size).clear()
    }

    fun back(): Boolean {
        if (dead || !a.open || a.dialog != null) return false
        if (groupSettling || drag && groupTouch && (groups?.other ?: -1) >= 0) {
            cancelSettle()
            drag = false
            eligible = false
            settleGroup(false)
            return true
        }
        if (settle != null || drag) {
            drag = false
            eligible = false
            choose(a.page, false)
            return true
        }
        if (a.page == 1 && a.hour >= 0) {
            a.hour = -1
            a.show()
            return true
        }
        if (a.page == 0) {
            val graph = pages[0]?.findViewWithTag<Explore>("plan-graph")
            if (graph != null && graph.cursor >= 0) {
                graph.read(-1L)
                return true
            }
        }
        if (trail.size < 2) return false
        choose(trail[trail.size - 2], false)
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (Build.VERSION.SDK_INT < 33 && event.keyCode == KeyEvent.KEYCODE_BACK &&
            event.action == KeyEvent.ACTION_UP && !event.isCanceled && back()) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateBack()
    }

    override fun onDetachedFromWindow() {
        clearBack()
        super.onDetachedFromWindow()
    }

    private fun clearBack() {
        unregister?.run()
        unregister = null
    }

    fun updateBack() {
        if (Build.VERSION.SDK_INT < 33 || !isAttachedToWindow || dead) return
        val graph = pages[0]?.findViewWithTag<Explore>("plan-graph")
        if (trail.size < 2 && (graph == null || graph.cursor < 0)) {
            clearBack()
            return
        }
        if (unregister == null) unregister = Back33.listen(this)
    }

    @RequiresApi(33)
    private object Back33 {
        @JvmStatic fun listen(dock: Dock): Runnable {
            val dispatcher = dock.a.onBackInvokedDispatcher
            val callback = OnBackInvokedCallback { dock.back() }
            dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            return Runnable { dispatcher.unregisterOnBackInvokedCallback(callback) }
        }
    }

    fun display(n: Int) {
        ensure(n)
        move(n.toFloat())
        a.scroll = checkNotNull(pages[n])
        a.body = a.scroll.getChildAt(0) as LinearLayout
        a.scheduleShortTick()
        for (i in pages.indices) tab(i).isSelected = i == n
        if (restoreTab >= 0) {
            tab(restoreTab).requestFocus()
            restoreTab = -1
        }
    }

    fun ensure(n: Int) {
        if (pages[n] != null) return
        // Não ler Main.body antes de montar a primeira página. Ao preparar uma
        // vizinha, devolver o destino de desenho à página que já está ativa.
        val old = if (pages[a.page] != null) a.body else null
        val pane = ScrollView(a)
        pages[n] = pane
        pane.tag = n
        pane.isVerticalScrollBarEnabled = false
        pane.overScrollMode = OVER_SCROLL_NEVER
        pane.setBackgroundColor(a.bg)
        pane.isSaveFromParentEnabled = false
        val box = a.box(false)
        box.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        val x = a.dp(maxOf(if (a.narrow()) 16 else 20, (a.width() - 506) / 2))
        box.setPadding(x, a.dp(6), x, a.dp(112))
        pane.addView(box, -1, -2)
        a.body = box
        try {
            notices[n] = Screen.build(a, n)
        } finally {
            if (old != null) a.body = old
        }
        if (n == 1) groups = pane.findViewWithTag<ActivityPager>("activity-pager")
        pane.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        pane.descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        pane.isFocusable = false
        deck.addView(pane, -1, -1)
        pane.addOnLayoutChangeListener(object : OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int,
                                        ol: Int, ot: Int, or: Int, ob: Int) {
                pane.removeOnLayoutChangeListener(this)
                if (!dead) a.reading.restore(a, pane, n)
            }
        })
    }

    fun updateProgress() {
        for (v in notices) {
            if (v == null) continue
            v.text = a.progress
            v.visibility = if (a.progress.isEmpty()) GONE else VISIBLE
        }
    }

    fun move(pos: Float) {
        active = DockMotion.clamp(pos)
        ensure(active.toInt())
        ensure(ceil(active).toInt())
        for (i in pages.indices) {
            val v = pages[i] ?: continue
            val current = i == a.page
            v.visibility = if (abs(i - active) < 1) VISIBLE else INVISIBLE
            v.translationX = (i - active) * deck.width
            v.importantForAccessibility = if (current) IMPORTANT_FOR_ACCESSIBILITY_AUTO
                else IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            v.descendantFocusability = if (current) FOCUS_AFTER_DESCENDANTS else FOCUS_BLOCK_DESCENDANTS
            v.isFocusable = current
        }
        bar.invalidate()
        for (i in pages.indices) tab(i).invalidate()
    }

    fun tab(i: Int): Tab = bar.getChildAt(i) as Tab

    fun stop() {
        dead = true
        pendingTap?.discardTap()
        clearBack()
        removeCallbacks(status)
        cancelSettle()
        releaseTracker()
        for (i in pages.indices) tab(i).end()
    }

    fun cancelSettle() {
        if (target >= 0) tab(target).cancelArrival()
        target = -1
        groupSettling = false
        val old = settle
        settle = null
        old?.cancel()
    }

    companion object {
        @JvmStatic fun emphasis(i: Int, v: Float): Float = maxOf(0f, 1 - abs(i - v))

        private fun spring(from: Float, to: Float): ValueAnimator {
            val animator = ValueAnimator.ofFloat(from, to)
            animator.duration = 316L
            animator.setInterpolator { t -> DockMotion.spring(t * .316f, 455, .88f) }
            return animator
        }
    }

    fun selectGroup(source: ActivityPager, index: Int) {
        if (dead || drag || a.page != 1 || groups !== source) return
        if (groupSettling) settle?.end()
        if (settle != null || index == source.index) return
        source.slide(index, 0f, deck.width)
        settleGroup(true)
    }

    // Mesma trava de animação para a sincronização não substituir uma lista em
    // movimento. Mudar o agrupamento não visita destinos nem anima o glifo.
    private fun settleGroup(commit: Boolean) {
        pageFocus = null
        val pager = checkNotNull(groups)
        val next = pager.other
        val to = if (commit) 1f else 0f
        if (!ValueAnimator.areAnimatorsEnabled() || abs(pager.fraction - to) < .001f) {
            pager.finish(commit)
            return
        }
        groupSettling = true
        val animator = spring(pager.fraction, to)
        settle = animator
        animator.addUpdateListener { pager.slide(next, it.animatedValue as Float, deck.width) }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animation !== settle) return
                settle = null
                groupSettling = false
                pager.finish(commit)
            }
        })
        animator.start()
    }

    fun choose(n: Int, explicit: Boolean) = navigate(n, explicit, swipe = false)

    private fun navigate(n: Int, explicit: Boolean, swipe: Boolean) {
        if (dead) return
        if (explicit && n == target) {
            // Um clique pode antecipar a chegada de um swipe ainda assentando.
            tab(n).arrive()
            return
        }
        if (groupSettling) settle?.end()
        cancelSettle()
        if (n != a.page) tab(a.page).cancelArrival()
        if (explicit) tab(n).arrive()
        if (!ValueAnimator.areAnimatorsEnabled() || abs(n - active) < .001f) {
            finish(n, swipe)
            return
        }
        target = n
        val animator = spring(active, n.toFloat())
        settle = animator
        animator.addUpdateListener { move(it.animatedValue as Float) }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animation !== settle) return
                settle = null
                target = -1
                finish(n, swipe)
            }
        })
        animator.start()
    }

    fun finish(n: Int) = finish(n, swipe = false)

    private fun finish(n: Int, swipe: Boolean) {
        if (dead) return
        val old = a.page
        if (old != n) pendingTap?.discardTap()
        a.remember()
        a.page = n
        visit(n)
        display(n)
        // Dispare na confirmação, antes de notificações e consultas. Voltar e CANCEL são silenciosos.
        if (swipe && old != n) tab(n).arrive()
        updateBack()
        if (old == n && !isInTouchMode) pageFocus?.requestFocus()
        pageFocus = null
        if (old != n) {
            // The target may have been laid out as an inaccessible swipe neighbour.
            if (a.scroll.isLaidOut && !a.scroll.isLayoutRequested && !bar.hasFocus()) {
                a.reading.restore(a, a.scroll, n)
            }
            tab(n).sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
            pendingStatus = n == 2 && a.linked()
        }
        if (pendingStatus) postOnAnimation(status)
        if (n == 3 && old != n) Releases.entered(a)
    }

    // Coordenadas locais, descontando a translação e incluindo a rolagem de
    // cada ancestral. Linhas clicáveis comuns cedem apenas ao gesto horizontal.
    fun control(v: View, x: Int, y: Int): Boolean {
        if (v.visibility != VISIBLE || x < 0 || y < 0 || x >= v.width || y >= v.height) return false
        if (v is ChartGesture || v is SeekBar || v is HorizontalScrollView || v is EditText) return true
        if (v.canScrollHorizontally(-1) || v.canScrollHorizontally(1)) return true
        if (v is TextView && (v.hasSelection() || v.isTextSelectable)) return true
        if (v is ViewGroup) {
            for (i in v.childCount - 1 downTo 0) {
                val child = v.getChildAt(i)
                if (control(child, Math.round(x + v.scrollX - child.x), Math.round(y + v.scrollY - child.y))) return true
            }
        }
        return false
    }

    private fun cancelChild(e: MotionEvent) {
        if (swallowed) return
        val cancel = MotionEvent.obtain(e)
        try {
            cancel.action = MotionEvent.ACTION_CANCEL
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
        swallowed = true
    }

    private fun releaseTracker() {
        tracker?.recycle()
        tracker = null
    }

    private fun abandon(e: MotionEvent) {
        cancelChild(e)
        eligible = false
        releaseTracker()
        if (!drag) return
        drag = false
        val pager = if (groupTouch) groups else null
        if (pager != null && pager.other >= 0) {
            settleGroup(false)
        } else {
            pager?.finish(false)
            choose(a.page, false)
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus && touching && !dead) {
            val now = SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
            try {
                dispatchTouchEvent(cancel)
            } finally {
                cancel.recycle()
            }
        }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (dead) return false
        val what = e.actionMasked
        if (what == MotionEvent.ACTION_DOWN) {
            val x = e.x
            val y = e.y
            pointer = e.getPointerId(0)
            offsetX = 0f
            offsetY = 0f
            lastX = x
            lastY = y
            // Não abrir a linha que acaba de aterrissar sob um segundo toque.
            val landing = groupSettling && groups?.inList(this, x, y) == true
            if (groupSettling) settle?.end()
            releaseTracker()
            touching = true
            downX = x
            downY = y
            drag = false
            origin = active
            onBar = bar.inside(x - bar.left, y - bar.top)
            swallowed = !onBar && (landing || settle != null)
            eligible = x > edgeLeft && x < width - edgeRight &&
                (onBar || !control(deck, Math.round(x - deck.x), Math.round(y - deck.y)))
            groupTouch = eligible && !onBar && settle == null && a.page == 1 && groups?.hit(this, x, y) == true
            if (eligible && !onBar) tracker = VelocityTracker.obtain()
        }
        tracker?.addMovement(e)
        when {
            what == MotionEvent.ACTION_CANCEL -> abandon(e)
            what == MotionEvent.ACTION_POINTER_DOWN && eligible -> cancelChild(e)
            what == MotionEvent.ACTION_POINTER_UP && eligible && e.getPointerId(e.actionIndex) == pointer -> {
                // Manter o ponto já desenhado, inclusive na cápsula, que usa X absoluto.
                val next = if (e.actionIndex == 0) 1 else 0
                pointer = e.getPointerId(next)
                offsetX = lastX - e.getX(next)
                offsetY = lastY - e.getY(next)
                tracker?.clear() // Não aproveitar a velocidade anterior à troca.
            }
        }
        if (eligible && (what == MotionEvent.ACTION_MOVE || what == MotionEvent.ACTION_UP)) {
            val index = e.findPointerIndex(pointer)
            if (index < 0) abandon(e) else {
                lastX = e.getX(index) + offsetX
                lastY = e.getY(index) + offsetY
                track(e, lastX, lastY)
            }
        }
        val handled = swallowed || super.dispatchTouchEvent(e)
        if (what == MotionEvent.ACTION_UP || what == MotionEvent.ACTION_CANCEL) {
            releaseTracker()
            pointer = MotionEvent.INVALID_POINTER_ID
            touching = false
            eligible = false
            if (pendingStatus) postOnAnimation(status)
        }
        return handled || eligible || onBar
    }

    private fun track(e: MotionEvent, x: Float, y: Float) {
        val dx = x - downX
        val dy = y - downY
        val axis = DockMotion.axis(dx, dy, slop)
        if (onBar && (x < bar.left - slop || x > bar.right + slop || y < bar.top - slop || y > bar.bottom + slop)) {
            abandon(e)
        } else if (!drag && axis < 0) {
            if (onBar) abandon(e) else {
                eligible = false
                releaseTracker()
            }
        } else if (!drag && axis > 0) {
            cancelChild(e)
            cancelSettle()
            origin = active
            drag = true
            pageFocus = a.scroll.findFocus()
        }
        if (drag) dragTo(x, dx, e.actionMasked == MotionEvent.ACTION_UP)
    }

    private fun dragTo(x: Float, dx: Float, released: Boolean) {
        val w = maxOf(1, deck.width)
        // Reavaliar a rota desde o DOWN original. Ao inverter na ponta, passar
        // da lista à raiz (ou vice-versa) sem um novo limiar de movimento.
        val pager = if (groupTouch) groups else null
        val next = if (pager == null) -1 else DockMotion.neighbour(pager.index, pager.ids.size, dx)
        val local = next >= 0
        pager?.slide(next, if (local) minOf(1f, abs(dx) / w) else 0f, w)
        when {
            onBar -> move(DockMotion.dock(x - bar.left - bar.paddingLeft, bar.step()))
            !local -> move(origin - dx / w)
            active != origin -> move(origin)
        }
        if (!released) return
        val n = if (onBar) Math.round(active) else {
            val velocity = checkNotNull(tracker)
            velocity.computeCurrentVelocity(1000)
            DockMotion.target(
                if (local) checkNotNull(pager).index.toFloat() else origin, dx, w,
                velocity.getXVelocity(pointer), a.dp(32), 4 * ViewConfiguration.get(a).scaledMinimumFlingVelocity
            )
        }
        drag = false
        eligible = false
        if (local) settleGroup(n == next) else {
            pager?.finish(false)
            navigate(n, explicit = false, swipe = true)
        }
    }

    override fun shouldDelayChildPressedState(): Boolean = false

    inner class Capsule : LinearLayout(a) {
        @JvmField val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(a.dp(7), 0, a.dp(7), 0)
            background = a.shape(a.tint, 36)
            isMotionEventSplittingEnabled = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            for (i in pages.indices) addView(Tab(i), LinearLayout.LayoutParams(0, a.dp(67), 1f))
        }

        override fun shouldDelayChildPressedState(): Boolean = false

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = TabWidget::class.java.name
            info.collectionInfo = AccessibilityNodeInfo.CollectionInfo.obtain(
                1, 4, false, AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE
            )
        }

        fun step(): Float = (width - paddingLeft - paddingRight) / 4f

        fun inside(x: Float, y: Float): Boolean {
            val r = height / 2f
            val dx = x - maxOf(r, minOf(width - r, x))
            return Math.hypot(dx.toDouble(), (y - r).toDouble()) <= r
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            // Só os cantos fora do contorno deixam passar o toque.
            if (e.actionMasked == MotionEvent.ACTION_DOWN && !inside(e.x, e.y)) return false
            super.dispatchTouchEvent(e)
            return true
        }

        override fun dispatchDraw(c: Canvas) {
            paint.color = a.disk
            c.drawCircle(paddingLeft + step() * (active + .5f), height / 2f, minOf(step(), a.dp(51).toFloat()) / 2, paint)
            super.dispatchDraw(c)
        }
    }

    inner class Tab(@JvmField val index: Int) : View(a) {
        private val glyph = FamilyGlyph(index)
        private var badge = false
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        @JvmField var phase = 0f
        @JvmField var pressure = 1f
        @JvmField var motion: ValueAnimator? = null
        @JvmField var press: ValueAnimator? = null

        init {
            if (index == 3) updateBadge(Releases.available(a) != null)
            else contentDescription = a.heading(index)
            isFocusable = true
            setDefaultFocusHighlightEnabled(false)
            setOnClickListener { choose(index, true) }
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.extras.putCharSequence("AccessibilityNodeInfo.roleDescription", "Aba")
            info.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(0, 1, index, 1, false, isSelected)
        }

        fun updateBadge(available: Boolean) {
            badge = available
            contentDescription = if (badge) "${a.heading(index)}, atualização disponível" else a.heading(index)
            invalidate()
        }

        fun playing(): Boolean = motion?.isStarted == true

        fun end() {
            press?.cancel()
            motion?.cancel()
            phase = 0f
            pressure = 1f
            isPressed = false
        }

        fun cancelArrival() {
            if (!playing()) return
            val previous = motion
            motion = null
            previous?.cancel()
            phase = 0f
            invalidate()
        }

        fun arrive() {
            if (dead || !ValueAnimator.areAnimatorsEnabled() || playing()) return
            phase = 0f
            val animator = ValueAnimator.ofFloat(0f, 1f)
            motion = animator
            animator.duration = glyph.durationMs.toLong()
            animator.interpolator = LinearInterpolator()
            animator.addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            animator.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animation === motion && index == 2 && pendingStatus && !dead) postOnAnimation(status)
                }
            })
            animator.start()
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val handled = super.onTouchEvent(e)
            // Não herdar o atraso visual de um contêiner externo. O clique continua nativo.
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (handled && isEnabled) isPressed = true
                MotionEvent.ACTION_MOVE -> if (e.x < 0 || e.x >= width || e.y < 0 || e.y >= height) isPressed = false
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> isPressed = false
            }
            return handled
        }

        override fun setPressed(pressed: Boolean) {
            if (pressed == isPressed) return
            super.setPressed(pressed)
            press?.cancel()
            if (dead || !ValueAnimator.areAnimatorsEnabled()) {
                pressure = 1f
                invalidate()
                return
            }
            val animator = ValueAnimator.ofFloat(pressure, if (pressed) .935f else 1f)
            press = animator
            animator.duration = 210L
            animator.setInterpolator { t -> DockMotion.spring(t * .210f, 1050, .86f) }
            animator.addUpdateListener {
                pressure = it.animatedValue as Float
                invalidate()
            }
            animator.start()
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        fun glyphScale(): Float = 1f + .04f * emphasis(index, active)

        override fun onDraw(c: Canvas) {
            val reduced = !ValueAnimator.areAnimatorsEnabled()
            val f = emphasis(index, active)
            val side = a.dp(25) * glyphScale() * (if (reduced) 1f else pressure)
            val ink = Screen.blend(a.accent, a.fg, f)
            c.save()
            c.translate(width / 2f, height / 2f)
            if (isFocused && !isInTouchMode) {
                paint.color = ink
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = a.dp(2).toFloat()
                c.drawCircle(0f, 0f, minOf(width / 2f - paint.strokeWidth, a.dp(22).toFloat()), paint)
            }
            c.translate(-side / 2f, -side / 2f)
            val color = if (reduced && isPressed) (ink and 0xffffff) or (204 shl 24) else ink
            glyph.draw(c, side, color, if (reduced) 0f else phase, layoutDirection == LAYOUT_DIRECTION_RTL)
            c.restore()
            if (badge) {
                val x = width / 2f + a.dp(12)
                val y = height / 2f - a.dp(12)
                dot.color = a.bg
                c.drawCircle(x, y, a.dp(5).toFloat(), dot)
                dot.color = a.accent
                c.drawCircle(x, y, a.dp(3.5f).toFloat(), dot)
            }
        }
    }
}
