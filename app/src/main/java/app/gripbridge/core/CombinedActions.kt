package app.gripbridge.core

internal data class CombinedActions(
    val photo: Boolean = false,
    val android: MediaMappingAction = MediaMappingAction.UNASSIGNED,
    val desktop: MediaMappingAction = MediaMappingAction.UNASSIGNED,
) {
    init { require(desktop.availableOnDesktop) }

    val assigned get() = photo || android != MediaMappingAction.UNASSIGNED || desktop != MediaMappingAction.UNASSIGNED
}
