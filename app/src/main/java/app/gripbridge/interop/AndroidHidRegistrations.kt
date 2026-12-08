package app.gripbridge.interop

import android.content.SharedPreferences
import android.view.InputDevice
import app.gripbridge.core.PadButton
import app.gripbridge.remote.AndroidGamepadInput

internal class AndroidHidRegistrations(private val preferences: SharedPreferences) {
    fun contains(descriptor: String): Boolean = preferences.contains("${descriptor}.label")

    fun save(device: InputDevice): Boolean {
        val descriptor = device.descriptor.takeIf(String::isNotBlank) ?: return false
        val buttons = AndroidGamepadInput.supportedButtons(device)
        if (buttons.isEmpty()) return false
        return preferences.edit()
            .putString("${descriptor}.label", device.name)
            .putStringSet("${descriptor}.buttons", buttons.mapTo(mutableSetOf()) { it.name })
            .commit()
    }

    fun remove(ref: DeviceRef) {
        if (ref.adapter != adapter) return
        preferences.edit().remove("${ref.localId}.label").remove("${ref.localId}.buttons").apply()
    }

    private var previous: Map<String, *>? = null
    private var cached = emptyList<DeviceRegistration>()

    fun snapshot(): List<DeviceRegistration> {
        val values = preferences.all
        if (values != previous) {
            cached = values.mapNotNull { (key, value) ->
                val label = value as? String ?: return@mapNotNull null
                if (!key.endsWith(".label")) return@mapNotNull null
                val descriptor = key.removeSuffix(".label")
                val buttons = values["${descriptor}.buttons"] as? Set<*> ?: emptySet<Any>()
                val controls = PadButton.entries.filter { it.name in buttons }.map { button ->
                    Control(ControlId(button.name), button.label, setOf(Gesture.ACTIVATE))
                }
                DeviceRegistration(ref(descriptor), label,
                    DeviceCapabilities(controls = controls, inputDelivery = InputDelivery.APP_IN_FOCUS))
            }
            previous = values
        }
        return cached
    }

    companion object {
        val adapter = AdapterId("android-hid")
        fun ref(descriptor: String) = DeviceRef(adapter, descriptor)
    }
}
