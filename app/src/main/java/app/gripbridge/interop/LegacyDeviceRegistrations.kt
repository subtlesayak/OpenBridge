package app.gripbridge.interop

import android.content.SharedPreferences
import app.gripbridge.core.CameraBookmark
import app.gripbridge.core.assignableRemoteKeys
import app.gripbridge.core.label
import java.util.Locale
import org.avmedia.gshockapi.io.IO.WatchButton

/** Compatibility projection from the existing pairing and camera bookmark stores. */
internal object LegacyDeviceRegistrations {
    val gripAdapter = AdapterId("sony-grip")
    val watchAdapter = AdapterId("casio-watch")
    val djiAdapter = AdapterId("dji-ble")
    val legacyGrip = DeviceId("legacy:grip-slot")
    val legacyWatch = DeviceId("legacy:watch-slot")
    val activeCamera = DeviceId("legacy:active-camera")

    fun gripRef(address: String?) = bluetoothRef(gripAdapter, address)
    fun watchRef(address: String?) = bluetoothRef(watchAdapter, address)
    fun djiRef(address: String?) = bluetoothRef(djiAdapter, address)

    private fun bluetoothRef(adapter: AdapterId, address: String?) =
        address?.takeIf(String::isNotBlank)?.let { DeviceRef(adapter, it.uppercase(Locale.ROOT)) }

    private val gripCapabilities = DeviceCapabilities(
        controls = assignableRemoteKeys.map { key -> Control(ControlId(key.name), key.label(), setOf(Gesture.ACTIVATE)) },
        inputDelivery = InputDelivery.BRIDGE_RUNNING,
    )

    private val watchCapabilities = DeviceCapabilities(
        controls = listOf(
            WatchButton.LOWER_RIGHT to "Lower-right short press",
            WatchButton.LOWER_LEFT to "CNCT hold",
            WatchButton.FIND_PHONE to "FIND hold",
        ).map { (button, label) -> Control(ControlId(button.name), label, setOf(Gesture.ACTIVATE)) },
        inputDelivery = InputDelivery.BRIDGE_RUNNING,
    )

    fun grip(address: String?): DeviceRegistration? =
        gripRef(address)?.let { DeviceRegistration(it, "Sony grip", gripCapabilities) }

    fun watch(address: String?, enabled: Boolean = true, label: String? = null): DeviceRegistration? =
        watchRef(address)?.let { DeviceRegistration(it, label ?: "Casio watch", watchCapabilities, enabled = enabled) }

    fun cameras(bookmarks: List<CameraBookmark>): List<DeviceRegistration> =
        bookmarks.mapNotNull { camera ->
            djiRef(camera.address)?.let { DeviceRegistration(it, camera.name, DjiAssignmentRouting.capabilities) }
        }
}

/** A versioned, private namespace. The legacy values remain available to older builds. */
internal class DeviceIdentityPreferences(private val preferences: SharedPreferences) : DeviceIdentityStore {
    override fun read(): Map<String, DeviceId> = preferences.all.mapNotNull { (key, value) ->
        (value as? String)?.takeIf { it.isNotBlank() }?.let { key to DeviceId(it) }
    }.toMap()

    override fun write(identities: Map<String, DeviceId>): Boolean {
        val edit = preferences.edit().clear()
        for ((key, id) in identities) edit.putString(key, id.value)
        return edit.commit()
    }
}
