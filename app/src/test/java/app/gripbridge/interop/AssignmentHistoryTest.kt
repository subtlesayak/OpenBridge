package app.gripbridge.interop

import org.junit.Assert.*
import org.junit.Test

class AssignmentHistoryTest {
    @Test
    fun lateResultsUpdateTheirOwnInputAndExpiredRecordsStayOutOfHistory() {
        val adapter = AdapterId("fixture")
        val trigger = Trigger(DeviceId("remote"), ControlId("button"), Gesture.DOUBLE_PRESS)
        val input = InputEvent(trigger, 10)
        val photo = Action(DeviceId("camera"), ActionId("photo"))
        val pause = Action(DeviceId("player"), ActionId("pause"))
        val control = Control(trigger.control, "Watch button", setOf(Gesture.ACTIVATE, Gesture.DOUBLE_PRESS))
        val devices = DeviceDirectory(mapOf(
            DeviceRef(adapter, "remote") to Device(trigger.device, adapter, "Watch", DeviceCapabilities(controls = listOf(control))),
            DeviceRef(adapter, "camera") to Device(photo.device, adapter, "Camera",
                DeviceCapabilities(actions = listOf(ActionCapability(photo.id, "Take photo")))),
            DeviceRef(adapter, "player") to Device(pause.device, adapter, "Player",
                DeviceCapabilities(actions = listOf(ActionCapability(pause.id, "Pause")))),
        ))
        val history = AssignmentHistory(capacity = 2)
        val ride = Profile("ride", "Weekend ride")
        val media = Profile("media", "Phone controls")
        history.start(1, input, listOf(photo, pause), devices, ride, 100)
        val first = AssignmentExecution(listOf(photo, pause), { 0L }, { 100 }) { history.update(1, it.results) }
        history.start(2, input.copy(receivedAtNanos = 20), listOf(pause), devices, media, 200)
        val second = AssignmentExecution(listOf(pause), { 0L }, { 100 }) { history.update(2, it.results) }

        second.record(pause, ActionReceipt(ActionStatus.SENT, "Pause sent"))
        first.record(photo, ActionReceipt(ActionStatus.ACKNOWLEDGED, "Shutter accepted"))
        first.cancel("Player disconnected")
        first.record(pause, ActionReceipt(ActionStatus.SENT, "Late response"))
        val (latest, previous) = history.recent()
        assertEquals(200L, latest.startedAtMillis)
        assertEquals(media, latest.profile)
        assertEquals(ActionStatus.SENT, latest.outputs.single().receipt?.status)
        assertEquals(input, previous.input)
        assertEquals(control, previous.control)
        assertEquals(ride, previous.profile)
        assertEquals(listOf("Take photo · Camera", "Pause · Player"), previous.outputs.map { it.label })
        assertEquals(listOf(ActionStatus.ACKNOWLEDGED, ActionStatus.UNCONFIRMED),
            previous.outputs.map { it.receipt?.status })

        history.start(3, input, listOf(photo), devices, ride.copy(name = "Renamed ride"), 300)
        history.update(1, first.results())
        assertEquals(listOf(300L, 200L), history.recent().map { it.startedAtMillis })
        assertNull(history.latest?.outputs?.single()?.receipt)
    }

    @Test
    fun djiCommandsReportCompletionOnlyForActionsWithStatusReadback() {
        assertFalse(DjiAssignmentRouting.observesCompletion(ActionId("camera.capture_photo"), inVideoMode = false))
        assertFalse(DjiAssignmentRouting.observesCompletion(ActionId("camera.next_mode"), inVideoMode = true))
        assertFalse(DjiAssignmentRouting.observesCompletion(ActionId("camera.shutter_by_mode"), inVideoMode = false))
        assertTrue(DjiAssignmentRouting.observesCompletion(ActionId("camera.shutter_by_mode"), inVideoMode = true))
        assertTrue(DjiAssignmentRouting.observesCompletion(ActionId("camera.photo_mode"), inVideoMode = true))
        assertTrue(DjiAssignmentRouting.observesCompletion(ActionId("camera.stop_recording"), inVideoMode = true))
    }
}
