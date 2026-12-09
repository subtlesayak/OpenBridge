package app.gripbridge.interop

internal enum class ProfileAction(val capability: ActionCapability) {
    NEXT_CONTROL_TARGET(ActionCapability(ActionId("profile.next_target"), "Switch control target")),
    NEXT_PROFILE(ActionCapability(ActionId("profile.next_named"), "Next named profile"));

    companion object {
        val ref = DeviceRef(AdapterId("bridge-profiles"), "local")
        val registration = DeviceRegistration(ref, "OpenBridge profiles",
            DeviceCapabilities(actions = entries.map(ProfileAction::capability)), listed = false)

        fun find(action: ActionId): ProfileAction? = entries.firstOrNull { it.capability.id == action }
    }
}
