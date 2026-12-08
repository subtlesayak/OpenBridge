package app.gripbridge.interop

import app.gripbridge.core.SonyKey
import org.avmedia.gshockapi.io.IO.WatchButton

internal object LegacyInputEvents {
    fun activation(device: DeviceId, control: ControlId, receivedAtNanos: Long) =
        InputEvent(Trigger(device, control, Gesture.ACTIVATE), receivedAtNanos)

    fun gripInput(device: DeviceId, key: SonyKey, receivedAtNanos: Long) =
        activation(device, ControlId(key.name), receivedAtNanos)

    fun watchInput(device: DeviceId, button: WatchButton, receivedAtNanos: Long) =
        activation(device, ControlId(button.name), receivedAtNanos)
}
