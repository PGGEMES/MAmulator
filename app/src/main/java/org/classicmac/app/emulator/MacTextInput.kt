package org.classicmac.app.emulator

import android.os.LocaleList
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import org.classicmac.core.MachineCore
import java.util.Locale

internal class MacTextInput(private val view: View, private val active: () -> Boolean) {
    private val pending = ArrayDeque<MacKeyStroke>()
    private val drain = object : Runnable {
        override fun run() {
            if (!active()) {
                pending.clear()
                return
            }
            while (pending.isNotEmpty()) {
                val stroke = pending.first()
                if (!MachineCore.typeKey(stroke.key, stroke.shifted)) {
                    view.postOnAnimation(this)
                    return
                }
                pending.removeFirst()
            }
        }
    }

    fun clear() {
        view.removeCallbacks(drain)
        pending.clear()
    }

    fun connection(info: EditorInfo): InputConnection {
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_ENTER_ACTION or
            EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        info.initialSelStart = 0
        info.initialSelEnd = 0
        info.hintLocales = LocaleList(Locale.US)
        return object : BaseInputConnection(view, true) {
            private var composing = ""

            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
                if (!active()) return false
                composing = text.take(MAX_STROKES).toString()
                return true
            }

            override fun finishComposingText(): Boolean {
                val text = composing
                composing = ""
                return commit(text)
            }

            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                composing = ""
                return commit(text)
            }

            override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence =
                composing.takeLast(length.coerceAtLeast(0))

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
                delete(beforeLength, afterLength, codePoints = false)

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
                delete(beforeLength, afterLength, codePoints = true)

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (!active()) return false
                val text = event.characters
                if (event.action == KeyEvent.ACTION_MULTIPLE && text != null) return commitText(text, 1)
                return view.dispatchKeyEvent(event)
            }

            override fun performEditorAction(editorAction: Int): Boolean = commit("\n")

            override fun closeConnection() {
                composing = ""
                super.closeConnection()
            }

            private fun delete(before: Int, after: Int, codePoints: Boolean): Boolean {
                if (!active() || before < 0 || after < 0) return false
                val size = if (codePoints) composing.codePointCount(0, composing.length) else composing.length
                val removed = minOf(before, size)
                composing = if (codePoints) {
                    composing.substring(0, composing.offsetByCodePoints(0, size - removed))
                } else {
                    composing.dropLast(removed)
                }
                repeat((before - removed).coerceAtMost(MAX_STROKES - pending.size)) {
                    pending.addLast(MacKeyStroke(MAC_BACKSPACE))
                }
                repeat(after.coerceAtMost(MAX_STROKES - pending.size)) {
                    pending.addLast(MacKeyStroke(MAC_FORWARD_DELETE))
                }
                scheduleDrain()
                return true
            }
        }
    }

    private fun commit(text: CharSequence): Boolean {
        if (!active()) return false
        val strokes = text.toString().replace("\r\n", "\n").asSequence().mapNotNull(::macTextStroke)
        pending.addAll(strokes.take(MAX_STROKES - pending.size).toList())
        scheduleDrain()
        return true
    }

    private fun scheduleDrain() {
        view.removeCallbacks(drain)
        if (pending.isNotEmpty()) view.postOnAnimation(drain)
    }

    private companion object {
        const val MAX_STROKES = 4096
    }
}
