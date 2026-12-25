package io.github.hansffu.goblins

import android.text.Selection
import android.view.View
import android.view.inputmethod.BaseInputConnection

/**
 * Mirrors the keyboard's text to the terminal as it is typed. The editable holds what was typed
 * since the last [clear], with the cursor always at its end. An autocorrection or suggestion that
 * rewrites it is sent as Backspaces followed by the new ending.
 */
internal class TerminalInput(
    view: View,
    private val backspace: () -> Unit,
    private val type: (String) -> Unit,
    private val selection: (cursor: Int, composingStart: Int, composingEnd: Int) -> Unit,
) : BaseInputConnection(view, true) {
    private val text = editable!!
    private var sent = ""
    private var batch = 0

    /** Forget the typed text when the terminal's cursor or line changes some other way. */
    fun clear(): Boolean {
        val had = text.isNotEmpty() || sent.isNotEmpty()
        text.clear()
        sent = ""
        return had
    }

    // BaseInputConnection also wraps each of its own edits in a batch.
    override fun beginBatchEdit(): Boolean {
        batch++
        return true
    }

    override fun endBatchEdit(): Boolean {
        if (batch > 0) batch--
        if (batch == 0) sync()
        return batch > 0
    }

    // The terminal's cursor stays at the end. Arrow keys move it.
    override fun setSelection(start: Int, end: Int): Boolean {
        if (batch == 0) sync()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (text.isNotEmpty()) return super.deleteSurroundingText(beforeLength, afterLength)
        // Text from before the last clear can still be on the terminal's line.
        repeat(beforeLength) { backspace() }
        return true
    }

    override fun performEditorAction(actionCode: Int): Boolean {
        type("\n")
        return true
    }

    /** A Backspace key event. */
    fun delete() {
        if (text.isEmpty()) return backspace()
        beginBatchEdit()
        text.delete(Character.offsetByCodePoints(text, text.length, -1), text.length)
        endBatchEdit()
    }

    /** Text from key events goes after any composing word. */
    fun append(value: String) {
        beginBatchEdit()
        finishComposingText()
        commitText(value, 1)
        endBatchEdit()
    }

    private fun sync() {
        val now = text.toString()
        val old = sent
        sent = now
        Selection.setSelection(text, text.length)
        if (now != old) {
            var same = now.commonPrefixWith(old).length
            if (same > 0 && now[same - 1].isHighSurrogate()) same--
            repeat(old.codePointCount(same, old.length)) { backspace() }
            // Typing Enter, Tab or a Ctrl combination clears this input.
            if (same < now.length) type(now.substring(same))
        }
        selection(text.length, getComposingSpanStart(text), getComposingSpanEnd(text))
    }
}
