package app.gripbridge.interop

import app.gripbridge.core.PadButton
import app.gripbridge.core.PhoneControl
import java.util.Locale

/** The local screen supplies input and Android supplies the supported phone actions. */
internal object AndroidPhoneDevice {
    val ref = DeviceRef(AdapterId("android-phone"), "local")
    private val commands = PhoneControl.entries.associateBy { ActionId("phone.${it.name.lowercase(Locale.ROOT)}") }
    private val buttons = PadButton.phoneButtons.map { Control(ControlId(it.name), it.label, setOf(Gesture.ACTIVATE)) }

    fun registration(hasFlashlight: Boolean): DeviceRegistration {
        val actions = commands.mapNotNull { (id, command) ->
            val available = hasFlashlight || command !in setOf(PhoneControl.FLASHLIGHT_ON, PhoneControl.FLASHLIGHT_OFF)
            ActionCapability(id, command.label, requiresConfiguration = command.shortcut != null)
                .takeIf { available }
        }
        return DeviceRegistration(ref, "Phone controls",
            DeviceCapabilities(controls = buttons, actions = actions, inputDelivery = InputDelivery.PHONE_BUTTONS))
    }

    fun command(action: ActionId): PhoneControl? = commands[action]

    fun actionId(command: PhoneControl): ActionId? = commands.entries.firstOrNull { it.value == command }?.key
}
