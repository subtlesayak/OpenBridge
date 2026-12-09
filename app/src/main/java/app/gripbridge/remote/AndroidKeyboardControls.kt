package app.gripbridge.remote

import android.view.InputDevice
import android.view.KeyEvent
import app.gripbridge.interop.Control
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Gesture

internal val androidKeyGestures = Gesture.entries.toSet()

/** Assignable external keyboard keys, identified by Android key code. */
internal object AndroidKeyboardControls {
    private val definitions = buildMap<Int, Control> {
        fun add(code: Int, label: String, group: String) {
            put(code, Control(ControlId("key.$code"), label, androidKeyGestures, group))
        }

        val typing = "Typing keys"
        for (code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) add(code, ('A' + (code - KeyEvent.KEYCODE_A)).toString(), typing)
        for (code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) add(code, (code - KeyEvent.KEYCODE_0).toString(), typing)
        mapOf(
            KeyEvent.KEYCODE_SPACE to "Space",
            KeyEvent.KEYCODE_ENTER to "Enter",
            KeyEvent.KEYCODE_GRAVE to "Grave accent",
            KeyEvent.KEYCODE_MINUS to "Hyphen",
            KeyEvent.KEYCODE_EQUALS to "Equals",
            KeyEvent.KEYCODE_LEFT_BRACKET to "Left bracket",
            KeyEvent.KEYCODE_RIGHT_BRACKET to "Right bracket",
            KeyEvent.KEYCODE_BACKSLASH to "Backslash",
            KeyEvent.KEYCODE_SEMICOLON to "Semicolon",
            KeyEvent.KEYCODE_APOSTROPHE to "Apostrophe",
            KeyEvent.KEYCODE_COMMA to "Comma",
            KeyEvent.KEYCODE_PERIOD to "Period",
            KeyEvent.KEYCODE_SLASH to "Slash",
        ).forEach { (code, label) -> add(code, label, typing) }

        mapOf(
            KeyEvent.KEYCODE_DPAD_UP to "Up arrow",
            KeyEvent.KEYCODE_DPAD_DOWN to "Down arrow",
            KeyEvent.KEYCODE_DPAD_LEFT to "Left arrow",
            KeyEvent.KEYCODE_DPAD_RIGHT to "Right arrow",
            KeyEvent.KEYCODE_MOVE_HOME to "Home",
            KeyEvent.KEYCODE_MOVE_END to "End",
            KeyEvent.KEYCODE_DEL to "Backspace",
            KeyEvent.KEYCODE_FORWARD_DEL to "Delete",
            KeyEvent.KEYCODE_INSERT to "Insert",
        ).forEach { (code, label) -> add(code, label, "Navigation keys") }

        val numberPad = "Number pad"
        for (code in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9) {
            add(code, "Numpad ${code - KeyEvent.KEYCODE_NUMPAD_0}", numberPad)
        }
        mapOf(
            KeyEvent.KEYCODE_NUMPAD_ENTER to "Numpad Enter",
            KeyEvent.KEYCODE_NUMPAD_DOT to "Numpad decimal",
            KeyEvent.KEYCODE_NUMPAD_COMMA to "Numpad comma",
            KeyEvent.KEYCODE_NUMPAD_ADD to "Numpad plus",
            KeyEvent.KEYCODE_NUMPAD_SUBTRACT to "Numpad minus",
            KeyEvent.KEYCODE_NUMPAD_MULTIPLY to "Numpad multiply",
            KeyEvent.KEYCODE_NUMPAD_DIVIDE to "Numpad divide",
            KeyEvent.KEYCODE_NUMPAD_EQUALS to "Numpad equals",
            KeyEvent.KEYCODE_NUMPAD_LEFT_PAREN to "Numpad left parenthesis",
            KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN to "Numpad right parenthesis",
        ).forEach { (code, label) -> add(code, label, numberPad) }

        for (number in 13..24) {
            val code = KeyEvent.keyCodeFromString("KEYCODE_F$number")
            if (code != KeyEvent.KEYCODE_UNKNOWN) add(code, "F$number", "Function keys")
        }
    }

    operator fun get(code: Int): Control? = definitions[code]

    fun reportedKeys(device: InputDevice, reserved: Set<Int>): Set<Int> {
        val candidates = definitions.keys.filterNot(reserved::contains).toIntArray()
        val supported = device.hasKeys(*candidates)
        return candidates.filterIndexed { index, _ -> supported[index] }.toSet()
    }
}
