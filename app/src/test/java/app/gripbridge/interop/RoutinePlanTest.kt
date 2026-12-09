package app.gripbridge.interop

import app.gripbridge.core.MediaMappingAction
import app.gripbridge.core.RoutineStepKind
import app.gripbridge.core.TakeMacroSettings
import org.junit.Assert.*
import org.junit.Test

class RoutinePlanTest {
    private val media = RoutineStep.BuiltIn(RoutineStepKind.PHONE.name)
    private val obs = RoutineStep.BuiltIn(RoutineStepKind.OBS.name)
    private val shutter = RoutineStep.DeviceAction(Action(DeviceId("saved-camera"), ActionId("camera.capture_photo")),
        RoutineStepPolicy(9, continueOnFailure = true))

    @Test
    fun mixedOrderSurvivesTheLocalSaveAndLegacyOrderRemainsUsable() {
        val old = TakeMacroSettings(cameraEnabled = false, phoneAction = MediaMappingAction.PLAY_PAUSE, obsRecording = true)
        assertEquals(listOf(media, obs), old.steps())
        val plan = listOf(obs, shutter, media, shutter)
        val edited = old.withSteps(plan)
        assertEquals(plan, edited.steps())
        val saved = RoutinePlan.encode(edited.steps())
        val loaded = edited.copy(devicePlan = RoutinePlan.read(saved, RoutineStepKind.slots))
        assertEquals(plan, loaded.steps())
        assertEquals(listOf(obs, media), loaded.copy(devicePlan = emptyList()).steps())
        assertNull(RoutinePlan.encode(loaded.withSteps(listOf(media, obs)).steps()))
    }

    @Test
    fun anUnreadablePlanRequiresReassignmentInsteadOfFallingBackToItsLegacySteps() {
        val malformed = "v1\nbuiltin|OBS\nbuiltin|OBS\ndevice|10|false|camera|capture"
        val read = RoutinePlan.read(malformed, RoutineStepKind.slots)
        assertEquals(listOf(RoutineStep.DeviceAction(null, RoutineStepPolicy(7))), read)
        val settings = TakeMacroSettings(cameraEnabled = false, obsRecording = true, devicePlan = read)
        assertEquals(read + obs, settings.steps())
        assertTrue(settings.hasActions)
    }

    @Test
    fun anInvalidPortableLabelLeavesThePlanRequiringReassignment() {
        val malformed = "v2\nbuiltin|PHONE\nreassign|11|true|invalid!|invalid!"
        assertEquals(listOf(RoutineStep.DeviceAction(null, RoutineStepPolicy(7))),
            RoutinePlan.read(malformed, RoutineStepKind.slots))
    }
}
