package app.gripbridge.interop

internal enum class RoutineStartControl(val id: ControlId, val label: String) {
    RUN_NOW(ControlId("run_now"), "Run now"),
    SCHEDULE(ControlId("schedule"), "Scheduled start"),
    CAMERA_RECORDING(ControlId("camera_recording"), "Camera recording change"),
    RIDE_START(ControlId("ride_start"), "Ride start"),
}

/** Adapts named routines into actions without exposing their execution policy to the router. */
internal object RoutineAssignmentRouting {
    val ref = DeviceRef(AdapterId("bridge-routines"), "local")

    fun registration(routines: List<Pair<String, String>>): DeviceRegistration =
        DeviceRegistration(ref, "Saved routines",
            DeviceCapabilities(
                controls = RoutineStartControl.entries.map { Control(it.id, it.label, setOf(Gesture.ACTIVATE)) },
                actions = routines.map { (id, name) -> ActionCapability(actionId(id), name) },
            ),
            listed = false)

    fun actionId(routine: String) = ActionId("routine.$routine")

    fun routineId(action: ActionId) = action.value.takeIf { it.startsWith("routine.") }
        ?.removePrefix("routine.")?.takeIf(String::isNotBlank)

    fun startInput(device: DeviceId, control: RoutineStartControl, timeNanos: Long): InputEvent =
        InputEvent(Trigger(device, control.id, Gesture.ACTIVATE), timeNanos)
}
