package br.com.tchello.pace

import android.content.DialogInterface
import android.text.InputFilter
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Toast

/** Local draft only. No names, session keys or form contents in saved state. */
internal object AliasEditor {
    private const val INPUT = "alias-input"
    private const val REJECTED = "Escolha um apelido sem dados privados."

    class Draft(val set: ActivityRows.SetOfRows, row: ActivityRows.Row, val metric: Int,
                val epoch: Long, var text: String) {
        val args = set.rowArgs(row)
        var start = text.length
        var end = start
        var rejected = false

        fun resolve(a: Main): ActivityRows.Row? {
            if (!a.linked() || epoch != a.s.epoch) return null
            val sql = set.select(a.p.t) + set.where + set.rowMatch() + " GROUP BY " + set.group
            return a.s.db.rawQuery(sql, args).use { if (it.moveToFirst()) ActivityRows.Row(it) else null }
        }
    }

    fun open(a: Main, set: ActivityRows.SetOfRows, row: ActivityRows.Row, metric: Int) {
        val draft = Draft(set.predicate(), row, metric, a.s.epoch, ActivityRows.alias(a, row.agent, row.id))
        a.reading.editor = draft
        show(a, draft)
    }

    fun capture(a: Main) {
        val draft = a.reading.editor ?: return
        val input = a.dialog?.window?.decorView?.findViewWithTag<EditText>(INPUT) ?: return
        draft.text = input.text.toString()
        draft.start = input.selectionStart
        draft.end = input.selectionEnd
        draft.rejected = input.error != null
    }

    fun resume(a: Main) {
        val draft = a.reading.editor ?: return
        if (draft.resolve(a) != null) show(a, draft) else unavailable(a)
    }

    private fun unavailable(a: Main) {
        a.reading.editor = null
        Toast.makeText(a, "A sessão não está mais neste período.", Toast.LENGTH_SHORT).show()
    }

    private fun show(a: Main, draft: Draft) {
        val input = EditText(a).apply {
            tag = INPUT
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(42))
            setText(draft.text)
            setSelection(draft.start.coerceIn(0, length()), draft.end.coerceIn(0, length()))
            hint = "Vazio restaura o nome original"
            setTextColor(a.fg)
            setHintTextColor(a.muted)
            setBackgroundColor(a.panel)
            isSaveEnabled = false
            isSaveFromParentEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_DONE
            setPadding(a.dp(20), a.dp(14), a.dp(20), a.dp(14))
        }
        val session = a.epoch
        val dialog = a.alert().setTitle("Apelido local").setView(ScrollView(a).apply { addView(input, -1, -2) })
            .setNegativeButton("Cancelar", null).setPositiveButton("Salvar", null).create()
        fun active() = a.open && a.epoch == session && a.dialog === dialog && a.reading.editor === draft
        fun cancel() {
            if (!active()) return
            val row = draft.resolve(a)
            a.reading.editor = null
            if (row == null) {
                dialog.dismiss()
                unavailable(a)
            } else SessionSheet.returnToAlias(a, draft.set, row, draft.metric)
        }
        fun save() {
            if (!active() || !dialog.isShowing) return
            val raw = input.text.toString()
            val value = ActivityRows.safe(raw)
            if (value.isEmpty() && raw.isNotBlank()) {
                input.requestFocus()
                input.error = REJECTED
                return
            }
            val row = draft.resolve(a)
            a.reading.editor = null
            dialog.dismiss()
            if (row == null) return unavailable(a)
            val key = ActivityRows.key(row.agent, row.id)
            val edit = a.s.pref.edit()
            if (value.isEmpty()) edit.remove(key) else edit.putString(key, value)
            edit.apply()
            a.show()
        }
        dialog.setOnCancelListener { cancel() }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        a.showDialog(dialog)
        // Platform positive callbacks dismiss unconditionally, even after validation fails.
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { save() }
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).setOnClickListener { cancel() }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { save(); true } else false
        }
        input.requestFocus()
        if (draft.rejected) input.error = REJECTED
    }
}
