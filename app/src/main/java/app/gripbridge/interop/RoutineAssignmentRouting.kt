package app.gripbridge.interop

internal sealed interface RoutineLaunchResult {
    data object Started : RoutineLaunchResult
    data class Blocked(val detail: String) : RoutineLaunchResult
}

/** Adapts named routines into actions without exposing their execution policy to the router. */
internal object RoutineAssignmentRouting {
    val ref = DeviceRef(AdapterId("bridge-routines"), "local")
    private val executor = DeviceId("software:routines")

    fun registration(routines: List<Pair<String, String>>): DeviceRegistration =
        DeviceRegistration(ref, "Saved routines",
            DeviceCapabilities(actions = routines.map { (id, name) -> ActionCapability(actionId(id), name) }),
            listed = false)

    fun actionId(routine: String) = ActionId("routine.$routine")

    fun routineId(action: ActionId) = action.value.takeIf { it.startsWith("routine.") }
        ?.removePrefix("routine.")?.takeIf(String::isNotBlank)

    fun route(
        input: InputEvent,
        trigger: Trigger,
        routineId: String?,
        preview: Boolean = false,
        launch: (String, InputEvent) -> RoutineLaunchResult,
        onLaunch: (RoutineLaunchResult) -> Unit,
    ): List<AssignmentEngine.Decision> {
        if (routineId == null) return emptyList()
        val action = actionId(routineId)
        val endpoint = object : ActionEndpoint<RoutineLaunchResult> {
            override val actions = setOf(action)
            override fun execute(action: ActionId, input: InputEvent, onReceipt: (RoutineLaunchResult) -> Unit) {
                onReceipt(launch(routineId, input))
            }
        }
        val assignment = Assignment(trigger, listOf(Action(executor, action)))
        return AssignmentEngine<RoutineLaunchResult> { device -> endpoint.takeIf { device == executor } }
            .route(input, listOf(assignment), preview) { _, result -> onLaunch(result) }
    }
}
