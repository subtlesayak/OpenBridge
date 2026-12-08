package app.gripbridge.interop

import app.gripbridge.remote.GadgetbridgeGesture

internal object GadgetbridgeRegistration {
    val ref = DeviceRef(AdapterId("gadgetbridge"), "local")
    private val button = ControlId("watch.button")

    private fun normalizedGesture(value: GadgetbridgeGesture) = when (value) {
        GadgetbridgeGesture.SINGLE -> Gesture.ACTIVATE
        GadgetbridgeGesture.DOUBLE -> Gesture.DOUBLE_PRESS
        GadgetbridgeGesture.TRIPLE -> Gesture.TRIPLE_PRESS
        GadgetbridgeGesture.LONG -> Gesture.LONG_PRESS
    }

    private val descriptor = DeviceRegistration(
        ref,
        "Gadgetbridge watch",
        DeviceCapabilities(
            controls = listOf(Control(button, "Watch button", GadgetbridgeGesture.entries.mapTo(mutableSetOf(), ::normalizedGesture))),
            inputDelivery = InputDelivery.COMPANION_FORWARDING,
        ),
    )

    fun saved(enabled: Boolean, configured: Boolean): DeviceRegistration? =
        descriptor.takeIf { configured || enabled }?.copy(enabled = enabled)

    fun input(device: DeviceId, gesture: GadgetbridgeGesture, receivedAtNanos: Long) =
        InputEvent(Trigger(device, button, normalizedGesture(gesture)), receivedAtNanos)
}
