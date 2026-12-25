package br.com.tchello.pace

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.view.View

/** Palette numbers are persisted: keep the original automatic, Iris and Eucalyptus slots. */
internal object Palettes {
    private class Theme(val name: String, day: String, night: String) {
        private fun parse(row: String) = row.split(' ').map { Color.parseColor("#$it") }
        val light = parse(day)
        val dark = parse(night)
    }
    // Surface, text, accent, container, list, dock, indicator.
    private val fixed = listOf(
        Theme("Íris", "faf9ff 191b25 404f94 dce2ff eeedf6 e6e6f1 ffffff", "14151d efeff9 b5c4ff 29365e 21232e 282b37 414559"),
        Theme("Eucalipto", "f5fbf7 14201d 136651 b9eed9 e6f0ea deeae4 ffffff", "101b18 e5f1ea 95debf 154c40 1d2b26 253732 40564c"),
        Theme("Oceano", "f5fbff 14232e 006588 bde9ff e4f0f7 d7e8f2 ffffff", "101a21 e5f3fc 86d2fb 124961 1d2a34 273844 3e5667"),
        Theme("Âmbar", "fffbf3 2b2114 775100 ffdea0 f6eddb f1e5cf ffffff", "201b13 f8efde f2c26b 60440f 302921 3b3327 594c37"),
        Theme("Coral", "fff8f6 301914 993d2a ffdbd1 fae9e4 f4ddd6 ffffff", "231917 fcedea ffad99 703527 342522 402f2a 62483f"),
        Theme("Amora", "fff7fc 2c1928 873461 ffd7ef f6e8f2 f1ddeb ffffff", "201820 f9eaf5 f4afda 633056 32242e 402d3a 5d4254"),
        Theme("Grafite", "fafafa 191b1f 47515d e1e5eb eeeff1 e5e7eb ffffff", "18191b f1f2f4 c8cdd3 43474f 26282c 33363c 4f545c")
    )
    fun index(a: Main) = a.s.pref.getInt("pace_palette", 0).takeIf { it in 0..fixed.size } ?: 0
    fun name(i: Int) = if (i > 0) fixed[i - 1].name else if (Build.VERSION.SDK_INT >= 31) "Cores do Android" else "Padrão"
    private fun tokens(a: Main, i: Int): List<Int> {
        if (i != 0 || Build.VERSION.SDK_INT < 31) {
            val theme = fixed[maxOf(0, i - 1)]
            return if (a.dark) theme.dark else theme.light
        }
        val dark = a.dark
        val accent = a.getColor(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_700)
        val fg = a.getColor(if (dark) android.R.color.system_neutral1_50 else android.R.color.system_neutral1_900)
        val bg = a.getColor(if (dark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_10)
        val soft = a.getColor(if (dark) android.R.color.system_accent1_800 else android.R.color.system_accent1_100)
        val panel = Screen.blend(bg, accent, if (dark) .095f else .055f)
        val tint = Screen.blend(bg, accent, if (dark) .16f else .10f)
        return listOf(bg, fg, accent, soft, panel, tint, if (dark) Screen.blend(tint, fg, .18f) else Color.WHITE)
    }

    fun apply(a: Main) {
        val p = tokens(a, index(a))
        a.bg = p[0]; a.fg = p[1]; a.accent = p[2]; a.soft = p[3]
        a.panel = p[4]; a.tint = p[5]; a.disk = p[6]
        a.track = Screen.blend(a.panel, a.fg, .17f)
        a.muted = Screen.blend(a.fg, a.bg, .24f)
    }

    fun sample(a: Main, index: Int, compact: Boolean) = object : View(a) {
        private val p = tokens(a, index)
        private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onDraw(c: Canvas) {
            val r = height * .5f
            brush.color = p[2]
            c.drawCircle(r, r, r, brush)
            brush.color = p[3]
            if (compact) c.drawArc(0f, 0f, r * 2, r * 2, -90f, 180f, true, brush) else {
                c.drawCircle(width * .5f, r, r, brush)
                brush.color = Screen.blend(p[2], p[3], .5f)
                c.drawCircle(width - r, r, r, brush)
            }
        }
    }

    fun choose(a: Main) {
        val list = a.box(false)
        PaceUI.gap(a, list, 9)
        for (i in 0..fixed.size) {
            val selected = index(a) == i
            val row = a.box(true)
            row.tag = "color-$i"
            row.isSelected = selected
            row.contentDescription = name(i)
            row.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4))
            row.addView(sample(a, i, false), a.dp(if (a.large()) 42 else 52), a.dp(if (a.large()) 20 else 24))
            PaceUI.gap(a, row, if (a.large()) 9 else 12)
            a.flex(row, PaceUI.weight(a.label(name(i), 16, a.fg), if (selected) 620 else 480))
            if (selected) {
                PaceUI.gap(a, row, 8)
                row.addView(a.label("✓", 18, a.accent))
            }
            for (j in 0 until row.childCount) row.getChildAt(j).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            SessionViews.action(row)
            a.touch(row, if (selected) a.tint else Color.TRANSPARENT, 17) {
                a.dialog?.dismiss()
                a.s.pref.edit().putInt("pace_palette", i).apply()
                a.palette()
                a.show()
            }
            row.minimumHeight = a.dp(53)
            list.addView(row, -1, -2)
        }
        PaceUI.sheet(a, "Paleta", list)
    }
}
