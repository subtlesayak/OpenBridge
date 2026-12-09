package app.gripbridge.remote

import android.hardware.input.InputManager
import android.os.Handler
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import app.gripbridge.core.GamepadPressGate
import app.gripbridge.core.GamepadStick
import app.gripbridge.core.GamepadPressGate.Channel
import app.gripbridge.core.PadButton
import app.gripbridge.interop.Control
import app.gripbridge.interop.ControlId
import app.gripbridge.interop.Gesture
import app.gripbridge.interop.PressGestures
import kotlin.math.abs
import kotlin.math.roundToInt

internal class AndroidGamepadInput(
    private val manager: InputManager,
    private val handler: Handler,
    private val button: (String, String, PadButton, Gesture, Long) -> Unit,
    private val intercept: (String, PadButton) -> Boolean,
    private val keyboardKey: (String, String, Control, Gesture, Long) -> Unit,
    private val interceptKeyboardKey: (String, ControlId) -> Boolean,
    private val keyGestures: (String, ControlId) -> Set<Gesture>,
    private val syncScope: () -> Unit,
    private val observe: (descriptor: String, detail: String) -> Unit,
    private val connectionChanged: (String) -> Unit,
    private val capabilitiesChanged: () -> Unit,
) : InputManager.InputDeviceListener {
    private data class PhysicalKey(
        val deviceId: Int,
        val descriptor: String,
        val name: String,
        val button: PadButton?,
        val keyboard: Control?,
    )

    private val gate = GamepadPressGate<ControlId>()
    private val presses = PressGestures<PhysicalKey>(ViewConfiguration.getDoubleTapTimeout().toLong(),
        ViewConfiguration.getLongPressTimeout().toLong())
    private val expirePresses = Runnable {
        syncScope()
        presses.expire(SystemClock.uptimeMillis()).forEach(::publishPress)
        scheduleExpiry()
    }
    private val devices = mutableMapOf<Int, String>()
    private val motion = mutableMapOf<Int, Set<PadButton>>()
    private val axes = mutableMapOf<Int, String>()
    private var focused = false
    private var cutoverAt = SystemClock.uptimeMillis()

    fun register() = manager.registerInputDeviceListener(this, handler)

    fun close() {
        clearPresses()
        manager.unregisterInputDeviceListener(this)
    }

    fun connected(descriptor: String): Boolean = connectedControls(manager).any { it.descriptor == descriptor }

    fun focus(value: Boolean) {
        if (focused == value) return
        focused = value
        if (!value) gate.loseWindowFocus()
        cutover()
    }

    fun cutover(at: Long = SystemClock.uptimeMillis()) {
        cutoverAt = maxOf(cutoverAt, at)
        gate.cutover()
        axes.clear()
        clearPresses()
    }

    private fun clearPresses() {
        presses.clear()
        handler.removeCallbacks(expirePresses)
    }

    private fun scheduleExpiry() {
        handler.removeCallbacks(expirePresses)
        presses.nextDeadline?.let { handler.postAtTime(expirePresses, it) }
    }

    private fun publishPress(activation: PressGestures.Activation<PhysicalKey>) {
        syncScope()
        val (key, gesture, atMs) = activation
        if (!focused || atMs < cutoverAt) return
        key.button?.let { button(key.name, key.descriptor, it, gesture, atMs) }
        key.keyboard?.let { keyboardKey(key.name, key.descriptor, it, gesture, atMs) }
    }

    override fun onInputDeviceAdded(deviceId: Int) = capabilitiesChanged()
    override fun onInputDeviceChanged(deviceId: Int) = onInputDeviceRemoved(deviceId)
    override fun onInputDeviceRemoved(deviceId: Int) {
        presses.clear { it.deviceId == deviceId }
        scheduleExpiry()
        val device = devices.remove(deviceId)
        if (device != null) {
            // Retain held keys under their descriptor across radio reconnects.
            for (direction in motion.remove(deviceId).orEmpty()) {
                gate.update(device, ControlId(direction.name), Channel.HAT, false, SystemClock.uptimeMillis(), false)
            }
            gate.cutover(device)
            axes.remove(deviceId)
            connectionChanged(device)
        }
        capabilitiesChanged()
    }

    fun key(event: KeyEvent, learning: Boolean, editingText: Boolean): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN && event.action != KeyEvent.ACTION_UP) return false
        val device = event.device?.takeUnless(InputDevice::isVirtual) ?: return false
        val gamepadEvent = device.gamepad() != null && (
            event.isFromSource(InputDevice.SOURCE_GAMEPAD) || event.isFromSource(InputDevice.SOURCE_DPAD) ||
                event.isFromSource(InputDevice.SOURCE_JOYSTICK))
        val fallback = event.flags and KeyEvent.FLAG_FALLBACK != 0
        val directionalRemoteEvent = device.directionalRemote() &&
            (event.isFromSource(InputDevice.SOURCE_DPAD) || event.isFromSource(InputDevice.SOURCE_KEYBOARD))
        val keyboardEvent = device.externalKeyboard() && event.isFromSource(InputDevice.SOURCE_KEYBOARD)
        if (fallback && (!(gamepadEvent || directionalRemoteEvent) || event.isFromSource(InputDevice.SOURCE_JOYSTICK))) return false
        val key = buttonKeys[event.keyCode]?.takeIf { gamepadEvent }
            ?: directionalKeys[event.keyCode]?.takeIf { directionalRemoteEvent }
            ?: keyboardKeys[event.keyCode]?.takeIf { keyboardEvent }
            ?: remoteKeyboardKeys[event.keyCode]?.takeIf {
                device.nonAlphabeticKeyboard() && event.isFromSource(InputDevice.SOURCE_KEYBOARD)
            }
        val externalKeyEvent = keyboardEvent ||
            (device.externalKeyboard() && event.isFromSource(InputDevice.SOURCE_DPAD))
        val keyboard = if (key == null && externalKeyEvent && !fallback) AndroidKeyboardControls[event.keyCode] else null
        val control = key?.let { ControlId(it.name) } ?: keyboard?.id
        if (control == null) {
            if (gamepadEvent && learning && focused && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                KeyEvent.isGamepadButton(event.keyCode))
                observe(device.descriptor, "${device.name} · ${KeyEvent.keyCodeToString(event.keyCode)} · Observed")
            return false
        }
        devices[event.deviceId] = device.descriptor
        val down = event.action == KeyEvent.ACTION_DOWN
        val fresh = focused && event.repeatCount == 0 && event.downTime >= cutoverAt &&
            (keyboard == null || (!editingText && event.hasNoModifiers()))
        var gestures = emptySet<Gesture>()
        val consumed = focused && gate.interceptKey(device.descriptor, control, down, fresh) {
            if (!fallback) gestures = keyGestures(device.descriptor, control)
            gestures.isNotEmpty() ||
                if (key != null) intercept(device.descriptor, key) else interceptKeyboardKey(device.descriptor, control)
        }
        val admitted = gate.update(device.descriptor, control, Channel.KEY, down, event.eventTime, fresh)
        val physical = PhysicalKey(device.id, device.descriptor, device.name, key, keyboard)
        if (admitted && (key != null || consumed)) {
            presses.down(physical, event.eventTime, gestures).forEach(::publishPress)
            scheduleExpiry()
        } else if (!down && consumed && !fallback) {
            val canceled = event.isCanceled || event.eventTime < cutoverAt ||
                (keyboard != null && (editingText || !event.hasNoModifiers()))
            presses.up(physical, event.eventTime, canceled)?.let(::publishPress)
            scheduleExpiry()
        }
        return consumed
    }

    fun motion(event: MotionEvent, learning: Boolean): Boolean {
        val device = event.device.gamepad() ?: return false
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.action != MotionEvent.ACTION_MOVE) return false
        devices[event.deviceId] = device.descriptor
        val x = event.getAxisValue(MotionEvent.AXIS_HAT_X)
        val y = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
        val previous = motion[event.deviceId].orEmpty()
        val current = buildSet {
            if (x <= -0.5f) add(PadButton.LEFT)
            if (x >= 0.5f) add(PadButton.RIGHT)
            if (y <= -0.5f) add(PadButton.UP)
            if (y >= 0.5f) add(PadButton.DOWN)
            GamepadStick.LEFT.direction(axis(event, MotionEvent.AXIS_X), axis(event, MotionEvent.AXIS_Y), previous)
                ?.let(::add)
            GamepadStick.RIGHT.direction(axis(event, MotionEvent.AXIS_Z), axis(event, MotionEvent.AXIS_RZ), previous)
                ?.let(::add)
            val leftTrigger = maxOf(axis(event, MotionEvent.AXIS_LTRIGGER), axis(event, MotionEvent.AXIS_BRAKE))
            val rightTrigger = maxOf(axis(event, MotionEvent.AXIS_RTRIGGER), axis(event, MotionEvent.AXIS_GAS))
            if (leftTrigger >= triggerThreshold(PadButton.L2, previous)) add(PadButton.L2)
            if (rightTrigger >= triggerThreshold(PadButton.R2, previous)) add(PadButton.R2)
        }
        motion[event.deviceId] = current
        val consumed = focused && (learning || (previous + current).any { intercept(device.descriptor, it) })
        val fresh = focused && event.eventTime >= cutoverAt
        for (direction in previous - current)
            gate.update(device.descriptor, ControlId(direction.name), Channel.HAT, false, event.eventTime, fresh)
        for (direction in current - previous) {
            if (gate.update(device.descriptor, ControlId(direction.name), Channel.HAT, true, event.eventTime, fresh))
                button(device.name, device.descriptor, direction, Gesture.ACTIVATE, event.eventTime)
        }
        if (learning && fresh && current.isEmpty() && previous.isEmpty()) {
            val sample = observedAxes.mapNotNull { axis ->
                if (device.getMotionRange(axis, event.source) == null) return@mapNotNull null
                val value = event.getAxisValue(axis)
                if (abs(value) < 0.25f) null else "${MotionEvent.axisToString(axis)}=${(value * 4).roundToInt() / 4f}"
            }.joinToString()
            if (axes.put(event.deviceId, sample) != sample && sample.isNotEmpty())
                observe(device.descriptor, "${device.name} · $sample · Observed")
        }
        return consumed
    }

    private fun axis(event: MotionEvent, axis: Int): Float =
        if (event.device.getMotionRange(axis, event.source) != null) event.getAxisValue(axis) else 0f

    private fun triggerThreshold(button: PadButton, held: Set<PadButton>) = if (button in held) 0.3f else 0.65f

    companion object {
        internal fun connectedControls(manager: InputManager): List<InputDevice> =
            manager.inputDeviceIds.asSequence().mapNotNull(manager::getInputDevice)
                .filter { it.gamepad() != null || it.directionalRemote() || it.externalKeyboard() }
                .sortedBy { it.name }.toList()

        internal data class ButtonCapabilities(val keys: Set<PadButton>, val axes: Set<PadButton>) {
            val buttons get() = keys + axes
            val gestureButtons get() = keys - axes
        }

        internal fun supportedButtons(device: InputDevice): Set<PadButton> = buttonCapabilities(device).buttons

        internal fun buttonCapabilities(device: InputDevice): ButtonCapabilities {
            val keys = reportedButtons(device)
            val axes = if (device.gamepad() != null) reportedAxes(device) else emptySet()
            return ButtonCapabilities(keys, axes)
        }

        private fun reportedButtons(device: InputDevice): Set<PadButton> = buildSet {
            fun addKeys(keys: Map<Int, PadButton>) {
                val keyCodes = keys.keys.toIntArray()
                val present = device.hasKeys(*keyCodes)
                for ((index, code) in keyCodes.withIndex()) if (present[index]) add(keys.getValue(code))
            }
            if (device.externalKeyboard()) addKeys(keyboardKeys)
            if (device.nonAlphabeticKeyboard()) addKeys(remoteKeyboardKeys)
            if (device.directionalRemote()) addKeys(directionalKeys)
            if (device.gamepad() != null) addKeys(buttonKeys)
        }

        private fun reportedAxes(device: InputDevice): Set<PadButton> = buildSet {
            fun reports(axis: Int) = device.getMotionRange(axis, InputDevice.SOURCE_JOYSTICK) != null
            if (reports(MotionEvent.AXIS_HAT_X)) addAll(listOf(PadButton.LEFT, PadButton.RIGHT))
            if (reports(MotionEvent.AXIS_HAT_Y)) addAll(listOf(PadButton.UP, PadButton.DOWN))
            if (reports(MotionEvent.AXIS_X)) addAll(listOf(PadButton.LEFT_STICK_LEFT, PadButton.LEFT_STICK_RIGHT))
            if (reports(MotionEvent.AXIS_Y)) addAll(listOf(PadButton.LEFT_STICK_UP, PadButton.LEFT_STICK_DOWN))
            if (reports(MotionEvent.AXIS_Z)) addAll(listOf(PadButton.RIGHT_STICK_LEFT, PadButton.RIGHT_STICK_RIGHT))
            if (reports(MotionEvent.AXIS_RZ)) addAll(listOf(PadButton.RIGHT_STICK_UP, PadButton.RIGHT_STICK_DOWN))
            if (reports(MotionEvent.AXIS_LTRIGGER) || reports(MotionEvent.AXIS_BRAKE)) add(PadButton.L2)
            if (reports(MotionEvent.AXIS_RTRIGGER) || reports(MotionEvent.AXIS_GAS)) add(PadButton.R2)
        }

        internal fun supportedKeyboardKeys(device: InputDevice): Set<Int> {
            if (!device.externalKeyboard()) return emptySet()
            val reserved = buildSet {
                addAll(keyboardKeys.keys)
                if (device.nonAlphabeticKeyboard()) addAll(remoteKeyboardKeys.keys)
                if (device.directionalRemote()) addAll(directionalKeys.keys)
                if (device.gamepad() != null) addAll(buttonKeys.keys)
            }
            return AndroidKeyboardControls.reportedKeys(device, reserved)
        }

        private fun InputDevice.externalKeyboard() =
            !isVirtual && isExternal && supportsSource(InputDevice.SOURCE_KEYBOARD)

        private fun InputDevice.nonAlphabeticKeyboard() =
            externalKeyboard() && keyboardType == InputDevice.KEYBOARD_TYPE_NON_ALPHABETIC

        private fun InputDevice.directionalRemote() =
            !isVirtual && isExternal && keyboardType != InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
                supportsSource(InputDevice.SOURCE_DPAD)

        private fun InputDevice?.gamepad(): InputDevice? = this?.takeIf {
            !it.isVirtual && (it.supportsSource(InputDevice.SOURCE_GAMEPAD) || it.supportsSource(InputDevice.SOURCE_JOYSTICK))
        }

        private val directionalKeys = mapOf(
            KeyEvent.KEYCODE_DPAD_UP to PadButton.UP, KeyEvent.KEYCODE_DPAD_DOWN to PadButton.DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT to PadButton.LEFT, KeyEvent.KEYCODE_DPAD_RIGHT to PadButton.RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER to PadButton.DPAD_CENTER,
        )
        private val buttonKeys = directionalKeys + mapOf(
            KeyEvent.KEYCODE_BUTTON_A to PadButton.SOUTH, KeyEvent.KEYCODE_BUTTON_B to PadButton.EAST,
            KeyEvent.KEYCODE_BUTTON_X to PadButton.WEST, KeyEvent.KEYCODE_BUTTON_Y to PadButton.NORTH,
            KeyEvent.KEYCODE_BUTTON_L1 to PadButton.L1, KeyEvent.KEYCODE_BUTTON_R1 to PadButton.R1,
            KeyEvent.KEYCODE_BUTTON_L2 to PadButton.L2, KeyEvent.KEYCODE_BUTTON_R2 to PadButton.R2,
            KeyEvent.KEYCODE_BUTTON_THUMBL to PadButton.L3, KeyEvent.KEYCODE_BUTTON_THUMBR to PadButton.R3,
            KeyEvent.KEYCODE_BUTTON_SELECT to PadButton.SELECT, KeyEvent.KEYCODE_BUTTON_START to PadButton.START,
            KeyEvent.KEYCODE_BUTTON_MODE to PadButton.MODE,
            KeyEvent.KEYCODE_BUTTON_1 to PadButton.BUTTON_1, KeyEvent.KEYCODE_BUTTON_2 to PadButton.BUTTON_2,
            KeyEvent.KEYCODE_BUTTON_3 to PadButton.BUTTON_3, KeyEvent.KEYCODE_BUTTON_4 to PadButton.BUTTON_4,
            KeyEvent.KEYCODE_BUTTON_5 to PadButton.BUTTON_5, KeyEvent.KEYCODE_BUTTON_6 to PadButton.BUTTON_6,
            KeyEvent.KEYCODE_BUTTON_7 to PadButton.BUTTON_7, KeyEvent.KEYCODE_BUTTON_8 to PadButton.BUTTON_8,
            KeyEvent.KEYCODE_BUTTON_9 to PadButton.BUTTON_9, KeyEvent.KEYCODE_BUTTON_10 to PadButton.BUTTON_10,
            KeyEvent.KEYCODE_BUTTON_11 to PadButton.BUTTON_11, KeyEvent.KEYCODE_BUTTON_12 to PadButton.BUTTON_12,
            KeyEvent.KEYCODE_BUTTON_13 to PadButton.BUTTON_13, KeyEvent.KEYCODE_BUTTON_14 to PadButton.BUTTON_14,
            KeyEvent.KEYCODE_BUTTON_15 to PadButton.BUTTON_15, KeyEvent.KEYCODE_BUTTON_16 to PadButton.BUTTON_16,
        )
        private val keyboardKeys = mapOf(
            KeyEvent.KEYCODE_F1 to PadButton.KEY_F1, KeyEvent.KEYCODE_F2 to PadButton.KEY_F2,
            KeyEvent.KEYCODE_F3 to PadButton.KEY_F3, KeyEvent.KEYCODE_F4 to PadButton.KEY_F4,
            KeyEvent.KEYCODE_F5 to PadButton.KEY_F5, KeyEvent.KEYCODE_F6 to PadButton.KEY_F6,
            KeyEvent.KEYCODE_F7 to PadButton.KEY_F7, KeyEvent.KEYCODE_F8 to PadButton.KEY_F8,
            KeyEvent.KEYCODE_F9 to PadButton.KEY_F9, KeyEvent.KEYCODE_F10 to PadButton.KEY_F10,
            KeyEvent.KEYCODE_F11 to PadButton.KEY_F11, KeyEvent.KEYCODE_F12 to PadButton.KEY_F12,
            KeyEvent.KEYCODE_PAGE_UP to PadButton.KEY_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN to PadButton.KEY_PAGE_DOWN,
            KeyEvent.KEYCODE_CAMERA to PadButton.KEY_CAMERA,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE to PadButton.KEY_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY to PadButton.KEY_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE to PadButton.KEY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT to PadButton.KEY_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS to PadButton.KEY_PREVIOUS,
            KeyEvent.KEYCODE_VOLUME_UP to PadButton.KEY_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN to PadButton.KEY_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE to PadButton.KEY_VOLUME_MUTE,
        )
        private val remoteKeyboardKeys = mapOf(
            KeyEvent.KEYCODE_ENTER to PadButton.KEY_REMOTE_ENTER,
            KeyEvent.KEYCODE_SPACE to PadButton.KEY_REMOTE_SPACE,
        )
        internal val keyboardButtons: List<PadButton> = keyboardKeys.values + remoteKeyboardKeys.values
        internal val gamepadButtons: List<PadButton> = PadButton.entries.filterNot { it.onScreen || it in keyboardButtons }
        private val observedAxes = listOf(MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z,
            MotionEvent.AXIS_RZ, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER,
            MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS)
    }
}
