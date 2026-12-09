package app.gripbridge.interop

import android.content.SharedPreferences

/** Saved watches share the existing single listener selection. */
internal class CasioWatchRegistrations(private val preferences: SharedPreferences) {
    val selectedAddress: String?
        get() = LegacyDeviceRegistrations.watchRef(preferences.getString(SELECTED, null))?.localId

    val activeAddress: String?
        get() = selectedAddress?.takeUnless { preferences.getBoolean(OFF, false) }

    fun snapshot(): List<DeviceRegistration> {
        val active = activeAddress
        return savedAddresses().mapNotNull { address ->
            val label = preferences.getString(LABEL_PREFIX + address, null)
            LegacyDeviceRegistrations.watch(address, enabled = address == active, label = label)
        }
    }

    fun remember(ref: DeviceRef, label: String?, activate: Boolean = false) {
        require(ref.adapter == LegacyDeviceRegistrations.watchAdapter)
        val edit = preferences.edit().putStringSet(SAVED, savedAddresses() + ref.localId)
        if (!label.isNullOrBlank()) edit.putString(LABEL_PREFIX + ref.localId, label)
        if (activate) edit.putString(SELECTED, ref.localId).putBoolean(OFF, false)
        edit.apply()
    }

    fun turnOff() {
        preferences.edit().putBoolean(OFF, true).apply()
    }

    fun forget(ref: DeviceRef) {
        require(ref.adapter == LegacyDeviceRegistrations.watchAdapter)
        val edit = preferences.edit().putStringSet(SAVED, savedAddresses() - ref.localId)
            .remove(LABEL_PREFIX + ref.localId)
        if (ref.localId == selectedAddress) edit.remove(SELECTED).remove(OFF)
        edit.apply()
    }

    // Older installs only saved the selected watch. Keep it in the list when adding or switching.
    private fun savedAddresses(): Set<String> =
        preferences.getStringSet(SAVED, emptySet()).orEmpty() + listOfNotNull(selectedAddress)

    private companion object {
        const val SAVED = "casio_saved_watches_v1"
        const val LABEL_PREFIX = "casio_saved_watch_label_v1_"
        const val SELECTED = "casio_watch"
        const val OFF = "casio_watch_off"
    }
}
