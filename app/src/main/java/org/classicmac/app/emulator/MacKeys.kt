package org.classicmac.app.emulator

import android.view.KeyEvent as AndroidKey

internal const val MAC_CMD = 0x37
internal const val MAC_OPTION = 0x3A
internal const val MAC_CONTROL = 0x3B
internal const val MAC_ESCAPE = 0x35
internal const val MAC_LEFT = 0x7B
internal const val MAC_RIGHT = 0x7C
internal const val MAC_DOWN = 0x7D
internal const val MAC_UP = 0x7E
internal const val MAC_BACKSPACE = 0x33
internal const val MAC_FORWARD_DELETE = 0x75
internal const val MAC_RETURN = 0x24

// Android's A–Z and 0–9 key codes are contiguous. The Mac matrix is physical.
private val letters = intArrayOf(
    0x00, 0x0B, 0x08, 0x02, 0x0E, 0x03, 0x05, 0x04, 0x22, 0x26, 0x28, 0x25, 0x2E,
    0x2D, 0x1F, 0x23, 0x0C, 0x0F, 0x01, 0x11, 0x20, 0x09, 0x0D, 0x07, 0x10, 0x06,
)
private val numbers = intArrayOf(0x1D, 0x12, 0x13, 0x14, 0x15, 0x17, 0x16, 0x1A, 0x1C, 0x19)
private val numpad = intArrayOf(0x52, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5B, 0x5C)
private val function = intArrayOf(0x7A, 0x78, 0x63, 0x76, 0x60, 0x61, 0x62, 0x64, 0x65, 0x6D, 0x67, 0x6F)

internal fun macKey(keyCode: Int): Int? = when (keyCode) {
    in AndroidKey.KEYCODE_A..AndroidKey.KEYCODE_Z -> letters[keyCode - AndroidKey.KEYCODE_A]
    in AndroidKey.KEYCODE_0..AndroidKey.KEYCODE_9 -> numbers[keyCode - AndroidKey.KEYCODE_0]
    in AndroidKey.KEYCODE_NUMPAD_0..AndroidKey.KEYCODE_NUMPAD_9 -> numpad[keyCode - AndroidKey.KEYCODE_NUMPAD_0]
    in AndroidKey.KEYCODE_F1..AndroidKey.KEYCODE_F12 -> function[keyCode - AndroidKey.KEYCODE_F1]
    AndroidKey.KEYCODE_DPAD_LEFT -> MAC_LEFT
    AndroidKey.KEYCODE_DPAD_UP -> MAC_UP
    AndroidKey.KEYCODE_DPAD_RIGHT -> MAC_RIGHT
    AndroidKey.KEYCODE_DPAD_DOWN -> MAC_DOWN
    AndroidKey.KEYCODE_META_LEFT, AndroidKey.KEYCODE_META_RIGHT -> MAC_CMD
    AndroidKey.KEYCODE_ALT_LEFT, AndroidKey.KEYCODE_ALT_RIGHT -> MAC_OPTION
    AndroidKey.KEYCODE_CTRL_LEFT, AndroidKey.KEYCODE_CTRL_RIGHT -> MAC_CONTROL
    AndroidKey.KEYCODE_SHIFT_LEFT, AndroidKey.KEYCODE_SHIFT_RIGHT -> 0x38
    AndroidKey.KEYCODE_CAPS_LOCK -> 0x39
    AndroidKey.KEYCODE_ESCAPE -> MAC_ESCAPE
    AndroidKey.KEYCODE_SPACE -> 0x31
    AndroidKey.KEYCODE_ENTER, AndroidKey.KEYCODE_DPAD_CENTER -> MAC_RETURN
    AndroidKey.KEYCODE_NUMPAD_ENTER -> 0x4C
    AndroidKey.KEYCODE_DEL -> MAC_BACKSPACE
    AndroidKey.KEYCODE_FORWARD_DEL -> MAC_FORWARD_DELETE
    AndroidKey.KEYCODE_TAB -> 0x30
    AndroidKey.KEYCODE_MOVE_HOME -> 0x73
    AndroidKey.KEYCODE_MOVE_END -> 0x77
    AndroidKey.KEYCODE_PAGE_UP -> 0x74
    AndroidKey.KEYCODE_PAGE_DOWN -> 0x79
    AndroidKey.KEYCODE_INSERT -> 0x72
    AndroidKey.KEYCODE_MINUS -> 0x1B
    AndroidKey.KEYCODE_EQUALS -> 0x18
    AndroidKey.KEYCODE_BACKSLASH -> 0x2A
    AndroidKey.KEYCODE_COMMA -> 0x2B
    AndroidKey.KEYCODE_PERIOD -> 0x2F
    AndroidKey.KEYCODE_SLASH -> 0x2C
    AndroidKey.KEYCODE_SEMICOLON -> 0x29
    AndroidKey.KEYCODE_APOSTROPHE -> 0x27
    AndroidKey.KEYCODE_LEFT_BRACKET -> 0x21
    AndroidKey.KEYCODE_RIGHT_BRACKET -> 0x1E
    AndroidKey.KEYCODE_GRAVE -> 0x32
    AndroidKey.KEYCODE_NUMPAD_DOT -> 0x41
    AndroidKey.KEYCODE_NUMPAD_ADD -> 0x45
    AndroidKey.KEYCODE_NUMPAD_SUBTRACT -> 0x4E
    AndroidKey.KEYCODE_NUMPAD_MULTIPLY -> 0x43
    AndroidKey.KEYCODE_NUMPAD_DIVIDE -> 0x4B
    AndroidKey.KEYCODE_NUMPAD_EQUALS -> 0x51
    else -> null
}

internal data class MacKeyStroke(val key: Int, val shifted: Boolean = false)

private const val plainPunctuation = "`-=[]\\;',./"
private const val shiftedPunctuation = "~_+{}|:\"<>?"
private const val shiftedNumbers = ")!@#$%^&*("
private val punctuationKeys = intArrayOf(0x32, 0x1B, 0x18, 0x21, 0x1E, 0x2A, 0x29, 0x27, 0x2B, 0x2F, 0x2C)

internal fun macTextStroke(character: Char): MacKeyStroke? {
    return when (character) {
        in 'a'..'z' -> MacKeyStroke(letters[character - 'a'])
        in 'A'..'Z' -> MacKeyStroke(letters[character - 'A'], shifted = true)
        in '0'..'9' -> MacKeyStroke(numbers[character - '0'])
        ' ', '\u00a0' -> MacKeyStroke(0x31)
        '\t' -> MacKeyStroke(0x30)
        '\n', '\r' -> MacKeyStroke(MAC_RETURN)
        '\b' -> MacKeyStroke(MAC_BACKSPACE)
        in plainPunctuation -> MacKeyStroke(punctuationKeys[plainPunctuation.indexOf(character)])
        in shiftedPunctuation -> MacKeyStroke(punctuationKeys[shiftedPunctuation.indexOf(character)], shifted = true)
        in shiftedNumbers -> MacKeyStroke(numbers[shiftedNumbers.indexOf(character)], shifted = true)
        else -> null
    }
}
