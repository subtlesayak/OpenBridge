package app.gripbridge.core

import app.gripbridge.core.TargetDelivery.State
import app.gripbridge.insta360.X4Preset
import app.gripbridge.interop.ActionReceipt
import app.gripbridge.interop.ActionStatus
import app.gripbridge.interop.RoutinePlan
import app.gripbridge.interop.RoutineStep
import app.gripbridge.remote.WakeOnLanTarget

internal enum class TakeMacro(val label: String, val recording: Boolean) {
    START("Start take", true), STOP("Stop take", false);

    val routine get() = RoutineRef(name, label, recording)
}

internal data class RoutineRef(val id: String, val label: String = "New routine", val recording: Boolean = true) {
    val isCustom get() = customId.matches(id)

    companion object {
        const val LIST_KEY = "take_custom_ids"
        const val MAX_CUSTOM = 12
        private val customId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        fun customIds(value: String?): List<String> =
            value.orEmpty().split(',').filter(customId::matches).distinct().take(MAX_CUSTOM)
    }
}

internal fun sonyRoutineKey(profile: RemoteProfile, key: SonyKey): String =
    if (profile == RemoteProfile.COMBINED) "take_sony_${key.name}" else "take_sony_${profile.name}_${key.name}"

internal val bankRoutineButtons = listOf(SonyKey.MOVIE, SonyKey.C1, SonyKey.AF_ON, SonyKey.SHUTTER_HALF, SonyKey.SHUTTER_FULL)

internal fun bankRoutineKey(mode: RockerMode, key: SonyKey): String = "grip_bank_${mode.name}_routine_${key.name}"

internal data class MacroStepPolicy(val timeoutSeconds: Int, val continueOnFailure: Boolean = false) {
    init { require(timeoutSeconds in 1..MAX_TIMEOUT_SECONDS) }

    companion object {
        const val MAX_TIMEOUT_SECONDS = 30
    }
}

internal enum class RoutineCondition(val label: String) {
    ALWAYS("Always"), CAMERA_READY("Camera ready"), PLAYER_ACTIVE("Selected player active"),
    RIDE_ACTIVE("Ride active")
}

internal enum class RoutineCameraLink { PRIMARY, SECONDARY, WIFI }

internal enum class ShootingMode(val label: String) {
    PHOTO("Photo"), VIDEO("Video")
}

internal enum class RoutineStepKind(val label: String) {
    CAMERA("Camera"), PHONE("Android media"), OBS("OBS"), RIDE("Ride highlight"), MIC("USB microphone"),
    TASKER("Tasker"), WAKE("Wake computer"), DESKTOP("Computer media"), PHONE_CONTROL("Phone action");

    companion object {
        val slots = entries.mapTo(mutableSetOf()) { it.name }.toSet()

        fun parseOrder(value: String?): List<RoutineStepKind>? {
            val tokens = value?.split(',') ?: return null
            val order = tokens.map { token -> entries.firstOrNull { it.name == token } ?: return null }
            if (order.toSet().size != order.size) return null
            val hasPhoneControl = PHONE_CONTROL in order
            val missing = entries - order.toSet() - PHONE_CONTROL
            if (missing.isEmpty()) return if (hasPhoneControl) order else order + PHONE_CONTROL
            if (missing !in listOf(listOf(DESKTOP), listOf(WAKE, DESKTOP), listOf(TASKER, WAKE, DESKTOP),
                    listOf(MIC, TASKER, WAKE, DESKTOP))) return null
            val restored = if (WAKE in missing) withWakeBeforeObs(order + missing.takeWhile { it != WAKE }) else order
            return withDesktopAfterPhone(restored).let { if (hasPhoneControl) it else it + PHONE_CONTROL }
        }

        fun withWakeBeforeObs(order: List<RoutineStepKind>): List<RoutineStepKind> =
            order.toMutableList().apply { add(indexOf(OBS), WAKE) }

        fun withDesktopAfterPhone(order: List<RoutineStepKind>): List<RoutineStepKind> =
            order.toMutableList().apply { add(indexOf(PHONE) + 1, DESKTOP) }
    }
}

/** Preset names used in older preferences and exported profile files. */
internal enum class RoutineOrder(vararg steps: RoutineStepKind) {
    CAMERA_FIRST(RoutineStepKind.CAMERA, RoutineStepKind.PHONE, RoutineStepKind.OBS, RoutineStepKind.RIDE),
    PHONE_FIRST(RoutineStepKind.PHONE, RoutineStepKind.CAMERA, RoutineStepKind.OBS, RoutineStepKind.RIDE),
    OBS_FIRST(RoutineStepKind.OBS, RoutineStepKind.CAMERA, RoutineStepKind.PHONE, RoutineStepKind.RIDE),
    RIDE_FIRST(RoutineStepKind.RIDE, RoutineStepKind.CAMERA, RoutineStepKind.PHONE, RoutineStepKind.OBS);

    val steps = RoutineStepKind.withDesktopAfterPhone(
        RoutineStepKind.withWakeBeforeObs(steps.toList() + listOf(RoutineStepKind.MIC, RoutineStepKind.TASKER)),
    ) + RoutineStepKind.PHONE_CONTROL

    companion object {
        fun restore(custom: String?, preset: String?): List<RoutineStepKind> =
            RoutineStepKind.parseOrder(custom) ?: (entries.firstOrNull { it.name == preset } ?: CAMERA_FIRST).steps
    }
}

internal enum class RoutineMicPreset(val label: String, val clippingEnabled: Boolean? = null) {
    NONE("Unassigned"), CLIPPING_ON("Clipping control on", true), CLIPPING_OFF("Clipping control off", false)
}

internal enum class PhoneControl(val label: String) {
    FLASHLIGHT_ON("Turn flashlight on"), FLASHLIGHT_OFF("Turn flashlight off"),
    DND_ON("Turn OpenBridge Do Not Disturb on"), DND_OFF("Turn OpenBridge Do Not Disturb off"),
    OPEN_APP("Open app");
}

internal data class TakeMacroSettings(
    val camera: MacroStepPolicy = MacroStepPolicy(7),
    val phoneAction: MediaMappingAction = MediaMappingAction.UNASSIGNED,
    val phone: MacroStepPolicy = MacroStepPolicy(2),
    val obsRecording: Boolean = false,
    val obs: MacroStepPolicy = MacroStepPolicy(8),
    val name: String? = null,
    val condition: RoutineCondition = RoutineCondition.ALWAYS,
    val order: List<RoutineStepKind> = RoutineOrder.CAMERA_FIRST.steps,
    val cameraEnabled: Boolean = true,
    val rideHighlight: Boolean = false,
    val ride: MacroStepPolicy = MacroStepPolicy(3),
    val recording: Boolean = true,
    val micPreset: RoutineMicPreset = RoutineMicPreset.NONE,
    val mic: MacroStepPolicy = MacroStepPolicy(8),
    val taskerEnabled: Boolean = false,
    val taskerTask: String? = null,
    val tasker: MacroStepPolicy = MacroStepPolicy(3),
    val wakeEnabled: Boolean = false,
    val wakeTarget: WakeOnLanTarget? = null,
    val waitForObs: Boolean = false,
    val wake: MacroStepPolicy = MacroStepPolicy(20),
    val cameraTarget: String? = null,
    val desktopAction: MediaMappingAction = MediaMappingAction.UNASSIGNED,
    val desktop: MacroStepPolicy = MacroStepPolicy(2),
    val phonePlayer: String? = null,
    val cameraPhoto: Boolean = false,
    val obsNeedsAssignment: Boolean = false,
    val micNeedsAssignment: Boolean = false,
    val micReceiverSerial: String? = null,
    val phoneControl: PhoneControl? = null,
    val shortcutApp: String? = null,
    val phoneControlPolicy: MacroStepPolicy = MacroStepPolicy(3),
    val shootingMode: ShootingMode? = null,
    val x4Preset: X4Preset? = null,
    val devicePlan: List<RoutineStep> = emptyList(),
) {
    val usesObs get() = obsRecording || (wakeEnabled && waitForObs)
    init { require(order.size == RoutineStepKind.entries.size && order.toSet().size == order.size) }

    val hasActions get() = devicePlan.any { it is RoutineStep.DeviceAction } || order.any(::includes)
    val usesSelectedPhonePlayer get() = phoneAction.usesSelectedPhonePlayer
    val deviceSteps get() = devicePlan.filterIsInstance<RoutineStep.DeviceAction>()

    fun steps(): List<RoutineStep> = RoutinePlan.merge(devicePlan,
        order.filter(::includes).map { RoutineStep.BuiltIn(it.name) })

    fun withSteps(steps: List<RoutineStep>): TakeMacroSettings {
        val ordered = steps.filterIsInstance<RoutineStep.BuiltIn>().map { RoutineStepKind.valueOf(it.slot) }
        val iterator = ordered.iterator()
        return copy(order = order.map { if (it in ordered) iterator.next() else it },
            devicePlan = steps.takeIf { it.any { step -> step is RoutineStep.DeviceAction } }.orEmpty())
    }

    fun includes(step: RoutineStepKind) = when (step) {
        RoutineStepKind.CAMERA -> cameraEnabled
        RoutineStepKind.PHONE -> phoneAction != MediaMappingAction.UNASSIGNED
        RoutineStepKind.DESKTOP -> desktopAction != MediaMappingAction.UNASSIGNED
        RoutineStepKind.OBS -> obsRecording
        RoutineStepKind.RIDE -> rideHighlight
        RoutineStepKind.MIC -> micPreset != RoutineMicPreset.NONE
        RoutineStepKind.TASKER -> taskerEnabled
        RoutineStepKind.WAKE -> wakeEnabled
        RoutineStepKind.PHONE_CONTROL -> phoneControl != null
    }
}

internal val MediaMappingAction.usesSelectedPhonePlayer
    get() = this != MediaMappingAction.UNASSIGNED && this != MediaMappingAction.RESUME_LAST

internal fun taskerTaskName(value: String): String? =
    value.trim().takeIf { it.length in 1..200 && it.none(Char::isISOControl) }

internal class RecordingRoutineStart(private val target: Recording, private var previous: Recording) {
    init { require(target != Recording.UNKNOWN && previous != Recording.UNKNOWN) }

    var confirmedAt: Long? = null; private set
    var missed: String? = null; private set

    fun observe(state: Recording, now: Long) {
        if (missed != null) return
        if (state == Recording.UNKNOWN) {
            missed = "The camera stopped reporting a confirmed recording state."
        } else if (confirmedAt != null && state != target) {
            missed = "The camera changed recording state again."
        } else if (confirmedAt == null && state != previous && state == target) {
            confirmedAt = now
        }
        previous = state
    }
}

/** Call from the bridge owner thread, including completions. A completion never dispatches the next step. */
internal class TakeMacroRunner(private val now: () -> Long, private val publish: (String) -> Unit) {
    class Step private constructor(
        val title: String,
        val policy: MacroStepPolicy,
        val cancel: () -> Unit,
        val kind: RoutineStepKind?,
        val request: (deadlineMs: Long, complete: (ActionReceipt) -> Unit) -> Unit,
    ) {
        constructor(
            title: String,
            policy: MacroStepPolicy,
            cancel: () -> Unit = {},
            kind: RoutineStepKind? = null,
            observesCompletion: Boolean = false,
            send: (deadlineMs: Long, complete: (TargetDelivery) -> Unit) -> Unit,
        ) : this(title, policy, cancel, kind, { deadline, receive ->
            send(deadline) { receive(ActionReceipt(it, observesCompletion)) }
        })

        companion object {
            fun withReceipt(
                title: String,
                policy: MacroStepPolicy,
                cancel: () -> Unit,
                kind: RoutineStepKind? = null,
                request: (deadlineMs: Long, complete: (ActionReceipt) -> Unit) -> Unit,
            ) = Step(title, policy, cancel, kind, request)
        }
    }

    data class Trigger(
        val deadlineMs: Long,
        val description: String,
        val recordingChange: RecordingRoutineStart? = null,
        val requiresCamera: Boolean = false,
        val requiresMicrophone: Boolean = false,
        val cameraLink: RoutineCameraLink = RoutineCameraLink.PRIMARY,
        val requiresDesktop: Boolean = false,
        val rideId: String? = null,
        val unavailable: () -> String?,
    )

    private class Run(
        val name: String,
        val steps: List<Step>,
        var trigger: Trigger?,
        val owner: Any?,
        val onFinished: (ActionReceipt) -> Unit,
        val onSuccess: () -> Unit,
    ) {
        val results = mutableListOf<Pair<Long, ActionReceipt>>()
        var waiting: Step? = null
        var stepStartedAt = 0L
        var deadline = 0L
    }

    private var run: Run? = null
    var summary = ""; private set
    val armed get() = run?.trigger != null
    val executing get() = run != null && !armed
    val awaitingRecordingChange get() = run?.trigger?.recordingChange != null

    fun start(
        name: String,
        steps: List<Step>,
        trigger: Trigger? = null,
        owner: Any? = null,
        onFinished: (ActionReceipt) -> Unit = {},
        onSuccess: () -> Unit = {},
    ): Boolean {
        if (run != null || steps.isEmpty()) return false
        val current = Run(name, steps.toList(), trigger, owner, onFinished, onSuccess)
        run = current
        if (trigger == null) tick() else report(current, "Armed · ${trigger.description}")
        return true
    }

    fun tick() {
        val current = run ?: return
        current.trigger?.let { trigger ->
            val time = now()
            val change = trigger.recordingChange
            val readyAt = change?.confirmedAt
            val missed = when {
                change == null && time < trigger.deadlineMs -> return
                change == null && time - trigger.deadlineMs >= 5_000L -> "The phone was unavailable at the scheduled time."
                change?.missed != null -> change.missed
                change != null && (readyAt ?: time) >= trigger.deadlineMs -> "No matching camera change within 15 minutes."
                change != null && readyAt == null -> return
                readyAt != null && time - readyAt >= 5_000L -> "The phone was unavailable when recording changed."
                else -> trigger.unavailable()
            }
            if (missed != null) {
                missConnection(current, missed)
                return
            }
            current.trigger = null
        }
        val waiting = current.waiting
        if (waiting != null) {
            if (now() >= current.deadline) {
                finishStep(current, waiting, timeout(), cancelPending = true)
            }
            return
        }
        val step = current.steps.getOrNull(current.results.size) ?: return
        current.waiting = step
        current.stepStartedAt = now()
        current.deadline = current.stepStartedAt + step.policy.timeoutSeconds * 1000L
        report(current, "Waiting for ${step.title}")
        try {
            val index = current.results.size
            step.request(current.deadline) { delivery ->
                if (run === current && current.waiting === step && current.results.size == index) {
                    val expired = now() >= current.deadline
                    finishStep(current, step, if (expired) timeout() else delivery, cancelPending = expired)
                }
            }
        } catch (_: RuntimeException) {
            if (run === current && current.waiting === step)
                finishStep(current, step, ActionReceipt(TargetDelivery(State.UNKNOWN, "The target ended the request. Outcome unknown.")),
                    cancelPending = true)
        }
    }

    /** Signals a newly confirmed, timely event. The owner still dispatches on its next tick. */
    fun observeRecording(state: Recording, link: RoutineCameraLink = RoutineCameraLink.PRIMARY): Boolean {
        val trigger = run?.trigger?.takeIf { it.cameraLink == link } ?: return false
        val change = trigger.recordingChange ?: return false
        val previouslyConfirmed = change.confirmedAt != null
        val time = now()
        change.observe(state, time)
        return !previouslyConfirmed && change.confirmedAt != null && time < trigger.deadlineMs
    }

    private fun timeout() = ActionReceipt(TargetDelivery(State.UNKNOWN, "Timed out. Outcome unknown."))

    private fun finishStep(current: Run, step: Step, delivery: ActionReceipt, cancelPending: Boolean = false) {
        // A transport can report cancellation to its completion callback synchronously.
        current.waiting = null
        val durationMs = now() - current.stepStartedAt
        val cleanedUp = !cancelPending || cancelStep(step)
        val result = if (cleanedUp) delivery else cleanupFailed(delivery)
        current.results += durationMs to result
        val unsuccessful = !delivery.accepted
        val hasMore = current.results.size < current.steps.size
        val stopped = hasMore && (!cleanedUp || (unsuccessful && !step.policy.continueOnFailure))
        if (stopped || !hasMore) run = null
        report(current, "", skipped = stopped)
        if (!hasMore && current.results.all { it.second.accepted }) current.onSuccess()
        if (stopped || !hasMore) current.onFinished(routineDelivery(current))
    }

    private fun routineDelivery(current: Run): ActionReceipt {
        val states = current.results.map { it.second.status }
        return when {
            states.any { it == ActionStatus.UNCONFIRMED || it == ActionStatus.WAITING } ->
                ActionReceipt(TargetDelivery(State.UNKNOWN, "A routine step could not be confirmed. See Routines."))
            current.results.size != current.steps.size || ActionStatus.FAILED in states ->
                ActionReceipt(TargetDelivery.failed("The routine ended with failed or skipped steps. See Routines."))
            ActionStatus.SENT in states ->
                ActionReceipt(TargetDelivery.sent("Routine finished. Some steps report delivery only."))
            ActionStatus.ACKNOWLEDGED in states ->
                ActionReceipt(TargetDelivery(State.ACKNOWLEDGED, "Routine finished. Some steps report acknowledgment only."))
            else -> ActionReceipt(TargetDelivery(State.ACKNOWLEDGED, "All routine steps were confirmed."), observedCompletion = true)
        }
    }

    fun cameraConnectionChanged(link: RoutineCameraLink = RoutineCameraLink.PRIMARY) {
        val current = run ?: return
        val trigger = current.trigger ?: return
        if (trigger.cameraLink != link || (!trigger.requiresCamera && trigger.recordingChange == null)) return
        missConnection(current, "Camera connection changed. Arm the routine again.")
    }

    fun microphoneConnectionChanged() {
        val current = run ?: return
        if (current.trigger?.requiresMicrophone == true) {
            missConnection(current, "USB microphone connection changed. Read the receiver again before arming.")
            return
        }
        val step = current.waiting?.takeIf { it.kind == RoutineStepKind.MIC } ?: return
        val delivery = TargetDelivery(State.UNKNOWN, "USB microphone connection changed. Read the receiver to verify the setting.")
        finishStep(current, step, ActionReceipt(delivery),
            cancelPending = true)
    }

    fun desktopConnectionChanged() {
        val current = run ?: return
        if (current.trigger?.requiresDesktop != true) return
        missConnection(current, "Computer connection changed. Arm the routine again.")
    }

    fun rideSessionChanged(rideId: String?) {
        val current = run ?: return
        val expectedRide = current.trigger?.rideId ?: return
        if (rideId != expectedRide) {
            missConnection(current, "The original ride is no longer active. Arm the routine again.")
        }
    }

    private fun missConnection(current: Run, reason: String) {
        run = null
        report(current, "Missed · $reason", skipped = true)
        current.onFinished(ActionReceipt(TargetDelivery.failed(reason)))
    }

    fun cancel(reason: String, owner: Any? = null) {
        val current = run ?: return
        if (owner != null && current.owner !== owner) return
        run = null
        current.waiting?.let { step ->
            val durationMs = now() - current.stepStartedAt
            val delivery = ActionReceipt(TargetDelivery(State.UNKNOWN, "Interrupted. Outcome unknown."))
            current.results += durationMs to if (cancelStep(step)) delivery else cleanupFailed(delivery)
        }
        report(current, if (current.trigger == null) reason else "Canceled · $reason", skipped = true)
        val delivery = if (current.results.isEmpty()) TargetDelivery.failed(reason)
            else TargetDelivery(State.UNKNOWN, "Routine interrupted. See Routines.")
        current.onFinished(ActionReceipt(delivery))
    }

    fun clear() {
        val current = run
        run = null
        current?.waiting?.let(::cancelStep)
        summary = ""
        current?.onFinished(ActionReceipt(TargetDelivery(State.UNKNOWN, "Routine interrupted.")))
    }

    private fun cancelStep(step: Step): Boolean = try {
        step.cancel()
        true
    } catch (_: RuntimeException) {
        false
    }

    private fun cleanupFailed(receipt: ActionReceipt) =
        ActionReceipt(TargetDelivery(State.UNKNOWN, "${receipt.delivery.detail} Pending request cleanup failed."))

    private fun report(current: Run, status: String, skipped: Boolean = false) {
        summary = buildString {
            appendLine(current.name)
            for ((index, result) in current.results.withIndex()) {
                val (elapsedMs, receipt) = result
                appendLine("${current.steps[index].title} · ${receipt.status.label} · ${receipt.delivery.detail} [${elapsedMs} ms]")
            }
            if (skipped) {
                for (index in current.results.size until current.steps.size) {
                    appendLine("${current.steps[index].title} · Skipped")
                }
            }
            append(status)
        }.trimEnd()
        publish(summary)
    }
}
