package app.gripbridge.interop

import app.gripbridge.core.PadButton

/** A missing override inherits the entire shared mapping. An explicit Unassigned silences the button. */
internal data class ControllerAssignmentSlot(val button: PadButton, val device: DeviceId? = null) {
    private val prefix = if (device == null) "gamepad_${button.name}" else "hid_v1_${device.value}_${button.name}"
    val action get() = prefix
    val routine get() = "${prefix}_routine"
    val playback get() = "${prefix}_media_target"
    val camera get() = "${prefix}_camera_target"
    val player get() = "${prefix}_phone_player"
    val keys get() = listOf(action, routine, playback, camera, player)

    fun effective(has: (String) -> Boolean): ControllerAssignmentSlot =
        if (device != null && !has(action)) copy(device = null) else this

    companion object {
        fun overrides(values: Map<String, *>): List<ControllerAssignmentSlot> =
            values.keys.mapNotNull { key ->
                val match = actionKey.matchEntire(key) ?: return@mapNotNull null
                val button = PadButton.entries.firstOrNull { it.name == match.groupValues[2] && !it.onScreen }
                    ?: return@mapNotNull null
                ControllerAssignmentSlot(button, DeviceId(match.groupValues[1]))
            }

        private val actionKey = Regex("hid_v1_([0-9a-f-]{36})_([A-Z0-9_]+)")
    }
}
