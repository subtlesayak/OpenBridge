package app.gripbridge.interop

import app.gripbridge.core.TakeMacroSettings

/** Binds an existing camera routine to a registered target and its current link. */
internal data class ConfiguredCameraAction(val action: Action, val connectedAtNanos: Long) {
    fun matches(device: DeviceId, id: ActionId, openedAtNanos: Long): Boolean =
        matchesAction(device, id) && connectedAtNanos == openedAtNanos

    fun matchesAction(device: DeviceId, id: ActionId): Boolean = action.device == device && action.id == id

    companion object {
        fun resolve(
            settings: TakeMacroSettings,
            directory: DeviceDirectory,
            ref: DeviceRef,
            connectedAtNanos: Long,
        ): ConfiguredCameraAction? {
            if (!settings.cameraEnabled) return null
            val target = directory[ref]?.takeIf(Device::enabled) ?: return null
            val operation = when {
                settings.x4Preset != null -> {
                    if (ref.adapter != WifiCameraKind.INSTA360.adapter) return null
                    CameraOperation.PRESET
                }
                settings.shootingMode != null -> CameraOperation.from(settings.shootingMode)
                settings.cameraPhoto -> CameraOperation.PHOTO
                settings.recording -> CameraOperation.START
                else -> CameraOperation.STOP
            }
            val capability = target.capabilities.actions.firstOrNull { it.id == operation.action } ?: return null
            if (capability.requiresConfiguration && operation != CameraOperation.PRESET) return null
            return ConfiguredCameraAction(Action(target.id, operation.action), connectedAtNanos)
        }
    }
}
