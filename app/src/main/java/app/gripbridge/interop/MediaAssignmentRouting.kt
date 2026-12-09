package app.gripbridge.interop

import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.label
import java.util.Locale

internal enum class MediaEndpointKind(val adapter: AdapterId) {
    PHONE(AdapterId("android-media")),
    COMPUTER(AdapterId("desktop-hid"));

    val unavailable get() = DeviceId("legacy:media:$name")
}

internal object MediaAssignmentRouting {
    private val capabilities = MediaEndpointKind.entries.associateWith(::mediaCapabilities)

    val phone = DeviceRegistration(DeviceRef(MediaEndpointKind.PHONE.adapter, "local"), "Phone media",
        capabilities.getValue(MediaEndpointKind.PHONE))

    fun computerRef(address: String?) = address?.takeIf(String::isNotBlank)?.let {
        DeviceRef(MediaEndpointKind.COMPUTER.adapter, it.uppercase(Locale.ROOT))
    }

    fun computer(address: String, label: String) = computerRef(address)?.let {
        DeviceRegistration(it, label, capabilities.getValue(MediaEndpointKind.COMPUTER))
    }

    fun actionId(action: MediaMappingAction) = ActionId("media.${action.name.lowercase(Locale.ROOT)}")

    fun mapping(action: ActionId): MediaMappingAction? =
        MediaMappingAction.entries.firstOrNull { it != MediaMappingAction.UNASSIGNED && actionId(it) == action }

    fun savedAction(
        directory: DeviceDirectory, kind: MediaEndpointKind, mapping: MediaMappingAction, computer: DeviceRef? = null,
    ): Action {
        val ref = when (kind) {
            MediaEndpointKind.PHONE -> phone.ref
            MediaEndpointKind.COMPUTER -> computer?.takeIf { it.adapter == kind.adapter }
        }
        return Action(directory[ref]?.id ?: kind.unavailable, actionId(mapping))
    }

    private fun mediaCapabilities(kind: MediaEndpointKind) = DeviceCapabilities(
        actions = MediaMappingAction.options(kind == MediaEndpointKind.COMPUTER)
            .filterNot { it == MediaMappingAction.UNASSIGNED }
            .map { action -> ActionCapability(actionId(action), action.label()) },
    )
}
