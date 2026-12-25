package br.com.tchello.pace

import android.graphics.Rect
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ScrollView
import androidx.lifecycle.ViewModel

/** UI only. No window, worker, authorization, pending command or network session. */
internal class ReadingState : ViewModel() {
    val trail = ArrayList<Int>()
    val charts = mutableMapOf<String, ChartGesture.Range>()
    var editor: AliasEditor.Draft? = null
    private var epoch: Long? = null
    private var provider = ""

    // Keep private row identities only in the Activity's retained ViewModel. A title
    // (or even a local alias) isn't unique, and may change while a sheet is open.
    data class Cut(val page: Int, val scope: Int = 0, val from: Long = 0,
                   val hour: Int = -1, val group: Int = 0, val metric: Int = -1)
    class Mark(val cut: Cut, val key: List<String>, val index: Int)
    data class Anchor(val mark: Mark, val top: Int, val focus: Boolean, val spoken: Boolean,
                      val invoked: Boolean)
    class Place {
        var depth = ActivityRows.PER_PAGE
        var anchor: Anchor? = null
    }
    private val places = object : LinkedHashMap<Cut, Place>(24, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Cut, Place>?) = size > 24
    }
    fun place(cut: Cut) = places.getOrPut(cut) { Place() }

    fun bind(store: Store) {
        // Bind on the first actual page, after the store is ready. Saved coordinates
        // from a new process still have to match the chart domain in ChartGesture.
        if (epoch != null && (epoch != store.epoch || provider != store.planProvider)) {
            charts.clear()
            places.clear()
            editor = null
        }
        epoch = store.epoch
        provider = store.planProvider
    }

    fun save(out: Bundle) {
        out.putIntArray("trail", trail.toIntArray())
        // Only public navigation coordinates go into saved instance state. Recheck
        // the domain before consuming them, even in the same Activity.
        for ((key, chart) in charts) out.putDoubleArray("plot:$key", chart.coordinates())
    }

    fun restore(state: Bundle) {
        if (trail.isEmpty()) state.getIntArray("trail")?.filterTo(trail) { it in 0..3 && it !in trail }
        for (key in listOf("plan-graph", "five-chart", "activity-hours")) {
            if (key in charts) continue
            val coords = state.getDoubleArray("plot:$key") ?: continue
            if (coords.size !in 6..7 || !coords.all { it.isFinite() }) continue
            charts[key] = ChartGesture.Range(coords[0].toLong(), coords[1].toLong(), coords[2].toLong(),
                coords[3], coords[4], coords[5].toLong(), coords.getOrNull(6)?.toLong() ?: -1L)
        }
    }

    private fun positions(pane: ScrollView): List<Pair<View, Mark>> {
        val found = ArrayList<Pair<View, Mark>>()
        fun visit(v: View) {
            // At the end of a swipe the outgoing pane can already be INVISIBLE.
            if (v !== pane && v.visibility != View.VISIBLE) return
            val mark = v.getTag(R.id.reading_position) as? Mark
            if (mark != null) found.add(v to mark)
            else if (v is ViewGroup) for (i in 0 until v.childCount) visit(v.getChildAt(i))
        }
        visit(pane)
        return found
    }

    private fun top(pane: ScrollView, view: View): Int {
        val r = Rect()
        pane.offsetDescendantRectToMyCoords(view, r)
        return r.top
    }

    fun remember(a: Main, pane: ScrollView) {
        val marks = positions(pane)
        if (marks.isEmpty()) return
        val bottom = pane.height - a.dp(84)
        val visible = marks.filter { (v, _) ->
            val y = top(pane, v) - pane.scrollY
            y < bottom && y + v.height > 0
        }
        val spoken = a.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
        val picked = visible.firstOrNull { it.first === a.origin }
            ?: visible.firstOrNull { it.first.hasFocus() || spoken && it.first.createAccessibilityNodeInfo().isAccessibilityFocused }
            ?: visible.firstOrNull()?.takeIf { pane.scrollY > 0 && top(pane, it.first) <= pane.scrollY + a.dp(32) }
        val place = place(picked?.second?.cut ?: marks.first().second.cut)
        place.anchor = picked?.let { (v, mark) ->
            Anchor(mark, top(pane, v) - pane.scrollY, v === a.origin || v.hasFocus(), spoken, v === a.origin)
        }
    }

    fun fromTop(page: Int) {
        for ((cut, place) in places) if (cut.page == page) place.anchor = null
    }

    fun restore(a: Main, pane: ScrollView, page: Int) {
        val marks = positions(pane)
        val anchor = marks.firstOrNull()?.second?.let { places[it.cut]?.anchor }
        if (anchor == null) {
            pane.scrollTo(0, a.pos[page])
            return
        }
        val match = marks.firstOrNull { it.second.key == anchor.mark.key }
            ?: marks.minByOrNull { kotlin.math.abs(it.second.index - anchor.mark.index) } ?: return
        val target = match.first
        val dy = if (anchor.focus) anchor.top.coerceIn(0, maxOf(0, pane.height - a.dp(84) - target.height)) else anchor.top
        pane.scrollTo(0, top(pane, target) - dy)
        if (page != a.page) return
        val owner = a.dock
        if (anchor.invoked) {
            // setContentView can assign default focus to the bar before the pane is
            // populated. Dialog.dismiss also posts its listener. Return to the actual
            // invoker after layout, not the tab or a detached view from the old tree.
            pane.post {
                if (owner !== a.dock || owner.dead || owner.touching || a.page != page ||
                    a.dialog?.isShowing == true || !target.isShown || places[anchor.mark.cut]?.anchor !== anchor) return@post
                focus(target, anchor)
                pane.scrollTo(0, top(pane, target) - dy)
            }
        } else if (!owner.bar.hasFocus() && a.dialog == null) focus(target, anchor)
    }

    fun focus(view: View, anchor: Anchor? = null) {
        if (!view.isShown || !view.isEnabled) return
        if (anchor == null || anchor.focus) {
            view.isFocusableInTouchMode = true
            view.requestFocus()
        }
        if (anchor?.spoken == true) view.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    companion object {
        fun setting(view: View, key: String) {
            view.setTag(R.id.reading_position, Mark(Cut(3), listOf(key), 0))
        }
    }
}
