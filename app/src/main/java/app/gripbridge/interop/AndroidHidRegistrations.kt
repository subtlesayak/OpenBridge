package app.gripbridge.interop

import android.content.SharedPreferences
import android.view.InputDevice
import app.gripbridge.core.PadButton
import app.gripbridge.remote.AndroidGamepadInput
import app.gripbridge.remote.AndroidKeyboardControls
import app.gripbridge.remote.androidKeyGestures

internal class AndroidHidRegistrations(private val preferences: SharedPreferences) {
    fun contains(descriptor: String): Boolean = preferences.contains("${descriptor}.label")

    fun save(device: InputDevice): Boolean {
        val descriptor = device.descriptor.takeIf(String::isNotBlank) ?: return false
        val capabilities = AndroidGamepadInput.buttonCapabilities(device)
        val keys = AndroidGamepadInput.supportedKeyboardKeys(device)
        if (capabilities.buttons.isEmpty() && keys.isEmpty()) return false
        return preferences.edit()
            .putString("${descriptor}.label", device.name)
            .putStringSet("${descriptor}.buttons", capabilities.buttons.mapTo(mutableSetOf(), PadButton::name))
            .putStringSet("${descriptor}.gesture_buttons", capabilities.gestureButtons.mapTo(mutableSetOf(), PadButton::name))
            .putStringSet("${descriptor}.keys", keys.mapTo(mutableSetOf(), Int::toString))
            .commit()
    }

    fun refreshCapabilities(device: InputDevice) {
        val descriptor = device.descriptor
        if (!contains(descriptor)) return
        val capabilities = AndroidGamepadInput.buttonCapabilities(device)
        val keys = AndroidGamepadInput.supportedKeyboardKeys(device).map(Int::toString)
        val edit = preferences.edit()
        fun update(field: String, reported: Collection<String>, remove: Collection<String> = emptySet()) {
            val key = "$descriptor.$field"
            val previous = preferences.getStringSet(key, emptySet()).orEmpty()
            val updated = previous + reported - remove.toSet()
            if (updated != previous) edit.putStringSet(key, updated)
        }
        update("buttons", capabilities.buttons.map(PadButton::name))
        update("keys", keys)
        // Android can temporarily stop reporting keys while a device disconnects.
        update("gesture_buttons", capabilities.gestureButtons.map(PadButton::name),
            remove = capabilities.axes.map(PadButton::name))
        edit.apply()
    }

    fun remove(ref: DeviceRef) {
        if (ref.adapter != adapter) return
        preferences.edit().remove("${ref.localId}.label").remove("${ref.localId}.buttons")
            .remove("${ref.localId}.keys").remove("${ref.localId}.gesture_buttons").apply()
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
                val gestureButtons = values["${descriptor}.gesture_buttons"] as? Set<*> ?: emptySet<Any>()
                val keys = values["${descriptor}.keys"] as? Set<*> ?: emptySet<Any>()
                val keyboard = keys.mapNotNull { (it as? String)?.toIntOrNull() }.sorted()
                    .mapNotNull { AndroidKeyboardControls[it] }
                val controls = PadButton.entries.filter { it.name in buttons }.map { button ->
                    val gestures = if (button.name in gestureButtons) androidKeyGestures else setOf(Gesture.ACTIVATE)
                    Control(ControlId(button.name), button.label, gestures)
                } + keyboard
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

        fun unregisteredId(descriptor: String) = DeviceId("legacy:hid:${ref(descriptor).storageKey()}")
    }
}
