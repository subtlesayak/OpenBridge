package app.gripbridge.interop

import android.content.SharedPreferences
import app.gripbridge.mic.DjiMicUsbProtocol
import app.gripbridge.remote.ObsAddress

/** OBS settings and a verified USB receiver appear in Devices even when they are offline. */
internal object SavedOutputDevices {
    val obsAdapter = AdapterId("obs")
    val microphoneAdapter = AdapterId("dji-mic-usb")
    val legacyX4 = DeviceRef(WifiCameraKind.INSTA360.adapter, "legacy-verified-camera")

    fun obsRef(address: ObsAddress) = DeviceRef(obsAdapter, "${address.ip}:${address.port}")

    fun obs(address: ObsAddress?): DeviceRegistration? = address?.let {
        DeviceRegistration(obsRef(it), "OBS Studio",
            DeviceCapabilities(actions = ObsRecordingAction.entries.map(ObsRecordingAction::capability)))
    }

    fun receiverRef(identity: DjiMicUsbProtocol.Identity) =
        receiverRef(identity.serial)

    fun receiverRef(serial: String) =
        DeviceRef(microphoneAdapter, DeviceRef(microphoneAdapter, serial).storageKey())

    fun microphone(key: String, label: String) = DeviceRegistration(
        DeviceRef(microphoneAdapter, key), label,
        DeviceCapabilities(actions = MicrophoneAction.entries.map(MicrophoneAction::capability)),
    )

    fun legacyX4() = DeviceRegistration(legacyX4, "Insta360 X4", DeviceCapabilities(
        actions = CameraOperation.entries.map { ActionCapability(it.action, it.label, requiresConfiguration = true) },
    ))
}

internal enum class ObsRecordingAction(val capability: ActionCapability, val recording: Boolean) {
    START(ActionCapability(ActionId("obs.start_recording"), "Start recording"), true),
    STOP(ActionCapability(ActionId("obs.stop_recording"), "Stop recording"), false),
}

internal enum class MicrophoneAction(val capability: ActionCapability, val clippingEnabled: Boolean) {
    CLIPPING_ON(ActionCapability(ActionId("mic.clipping_on"), "Turn clipping control on"), true),
    CLIPPING_OFF(ActionCapability(ActionId("mic.clipping_off"), "Turn clipping control off"), false);
}

/** Remembers computers independently of which saved profile selects them. */
internal class SavedComputers(
    private val read: () -> Map<String, String>,
    private val writeChanges: (Map<String, String>) -> Unit,
) {
    constructor(preferences: SharedPreferences) : this(
        read = {
            preferences.all.mapNotNull { (address, name) -> (name as? String)?.let { address to it } }.toMap()
        },
        writeChanges = { changes ->
            val edit = preferences.edit()
            for ((address, name) in changes) edit.putString(address, name)
            edit.apply()
        },
    )

    fun reconcile(selections: Map<String, String>): List<DeviceRegistration> {
        val saved = read()
        val changes = selections.mapNotNull { (address, name) ->
            MediaAssignmentRouting.computerRef(address)?.localId?.let { it to name }
        }.toMap().filter { (address, name) -> saved[address] != name }
        if (changes.isNotEmpty()) writeChanges(changes)
        return (saved + changes).mapNotNull { (address, name) -> MediaAssignmentRouting.computer(address, name) }
    }
}

/** A successful receiver read retains its label and opaque key. */
internal class SavedMicrophone(private val preferences: SharedPreferences) {
    fun remember(identity: DjiMicUsbProtocol.Identity) {
        val key = SavedOutputDevices.receiverRef(identity).localId
        if (preferences.getString("key", null) != key || preferences.getString("label", null) != identity.name) {
            preferences.edit().putString("key", key).putString("label", identity.name).apply()
        }
    }

    fun registration(): DeviceRegistration? {
        val key = preferences.getString("key", null) ?: return null
        val label = preferences.getString("label", null) ?: return null
        return SavedOutputDevices.microphone(key, label)
    }

    fun forget(ref: DeviceRef) {
        if (registration()?.ref == ref) preferences.edit().clear().apply()
    }
}
