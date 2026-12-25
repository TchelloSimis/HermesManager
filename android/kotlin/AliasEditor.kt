package br.com.tchello.pace

import android.content.DialogInterface
import android.text.InputFilter
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch

/** Local draft only. No names, session keys or form contents in saved state. */
internal object AliasEditor {
    private const val INPUT = "alias-input"
    private const val REJECTED = "Escolha um apelido sem dados privados."

    private const val FAILED = "Não foi possível salvar. Tente novamente."
    enum class Result { SAVED, FAILED, GONE }

    class Draft(val set: ActivityRows.SetOfRows, row: ActivityRows.Row, val metric: Int,
                val epoch: Long, val provider: String, val original: String) {
        val key = ActivityRows.key(row.agent, row.id)
        private val args = set.rowArgs(row)
        var text = original
        var start = text.length
        var end = start
        var error: String? = null
        // A retained receipt, never a command to replay or a reference to the old window.
        var receipt: CompletableDeferred<Result>? = null

        fun resolve(a: Main) = resolve(a.s, a.p.t)
        private fun resolve(store: Store, cutoff: Long): ActivityRows.Row? {
            if (!store.pref.contains("url") || epoch != store.epoch || provider != store.planProvider) return null
            val sql = set.select(cutoff) + set.where + set.rowMatch() + " GROUP BY " + set.group
            return store.db.rawQuery(sql, args).use { c ->
                if (!c.moveToFirst()) null else ActivityRows.Row(c).takeIf { ActivityRows.key(it.agent, it.id) == key }
            }
        }

        fun persist(store: Store, cutoff: Long, value: String?): Result = synchronized(store) {
            // A sync may have been ahead of us in the queue. Recheck the exact row
            // under the same lock used by Store.merge and pruning before writing.
            if (resolve(store, cutoff) == null) return Result.GONE
            val pref = store.pref
            val previous = pref.getString(key, null)
            if (ActivityRows.safe(previous) != original) return Result.FAILED
            val saved = try {
                store.commitAlias(pref.edit().putString(key, value))
            } catch (_: RuntimeException) { false }
            if (saved) return Result.SAVED
            // commit() can publish the new value in memory even on disk failure.
            // Restore just this key; never clear unrelated preferences or retry the edit.
            if (pref.getString(key, null) == value) pref.edit().putString(key, previous).commit()
            Result.FAILED
        }
    }

    fun open(a: Main, set: ActivityRows.SetOfRows, row: ActivityRows.Row, metric: Int) {
        if (!a.open) return
        // On recreation the list may be usable before Main can resume the editor.
        // Reattach to its original row and receipt; never replace an unfinished edit.
        val pending = a.reading.editor
        if (pending != null) {
            if (a.dialog?.window?.decorView?.findViewWithTag<View>(INPUT) != null) return
            if (pending.key == ActivityRows.key(row.agent, row.id)) resume(a)
            else Toast.makeText(a, "Conclua a edição do outro apelido primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        val draft = Draft(set.predicate(), row, metric, a.s.epoch, a.s.planProvider,
            ActivityRows.alias(a, row.agent, row.id))
        a.reading.editor = draft
        show(a, draft)
    }

    fun capture(a: Main) {
        val draft = a.reading.editor ?: return
        val input = a.dialog?.window?.decorView?.findViewWithTag<EditText>(INPUT) ?: return
        draft.text = input.text.toString()
        draft.start = input.selectionStart
        draft.end = input.selectionEnd
        draft.error = input.error?.toString()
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
            if (!active() || draft.receipt != null) return
            val row = draft.resolve(a)
            a.reading.editor = null
            if (row == null) {
                dialog.dismiss()
                unavailable(a)
            } else SessionSheet.returnToAlias(a, draft.set, row, draft.metric)
        }
        fun saving(busy: Boolean) {
            dialog.setCancelable(!busy)
            input.isEnabled = !busy
            dialog.getButton(DialogInterface.BUTTON_NEGATIVE).isEnabled = !busy
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).apply {
                isEnabled = !busy
                text = if (busy) "Salvando…" else "Salvar"
            }
        }
        fun observe(receipt: CompletableDeferred<Result>) {
            saving(true)
            a.lifecycleScope.launch {
                val result = receipt.await()
                if (!active() || !dialog.isShowing || draft.receipt !== receipt) return@launch
                draft.receipt = null
                when {
                    result == Result.GONE || draft.resolve(a) == null -> {
                        dialog.dismiss()
                        unavailable(a)
                    }
                    result == Result.SAVED -> {
                        a.reading.editor = null
                        dialog.dismiss()
                        a.show()
                    }
                    else -> {
                        saving(false)
                        input.requestFocus()
                        input.setSelection(draft.start.coerceIn(0, input.length()), draft.end.coerceIn(0, input.length()))
                        input.error = FAILED
                    }
                }
            }
        }
        fun save() {
            if (!active() || !dialog.isShowing || draft.receipt != null) return
            val raw = input.text.toString()
            val value = ActivityRows.safe(raw)
            if (value.isEmpty() && raw.isNotBlank()) {
                input.requestFocus()
                input.error = REJECTED
                return
            }
            capture(a)
            val store = a.s
            val cutoff = a.p.t
            val receipt = CompletableDeferred<Result>()
            draft.receipt = receipt
            // The worker reads only the draft's immutable identity; no Activity callback.
            a.worker.execute {
                val result = try {
                    draft.persist(store, cutoff, value.ifEmpty { null })
                } catch (_: RuntimeException) { Result.FAILED }
                receipt.complete(result)
            }
            observe(receipt)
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
        draft.error?.let { input.error = it }
        draft.receipt?.let { observe(it) }
    }
}
