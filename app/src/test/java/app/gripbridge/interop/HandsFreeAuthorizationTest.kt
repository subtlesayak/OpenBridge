package app.gripbridge.interop

import app.gripbridge.interop.HandsFreeAuthorization.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class HandsFreeAuthorizationTest {
    private val trigger = Trigger(DeviceId("watch"), ControlId("control"), Gesture.LONG_PRESS)
    private val binding = HandsFreeBinding(trigger, HandsFreeAction.VOICE_NOTE)

    @Test fun aFreshActivationMustMatchTheArmedDeviceControlGestureAndAction() {
        val arm = HandsFreeAuthorization(binding, armedAtNanos = 10L, untilNanos = 50L)
        val mismatches = listOf(
            binding.copy(trigger = trigger.copy(device = DeviceId("another-device"))),
            binding.copy(trigger = trigger.copy(control = ControlId("another-control"))),
            binding.copy(trigger = trigger.copy(gesture = Gesture.ACTIVATE)),
            binding.copy(action = HandsFreeAction.SOS_TEXT),
        )
        for (other in mismatches) {
            assertEquals(Decision.DIFFERENT_BINDING, arm.accept(other, InputEvent(other.trigger, 20L), 20L))
        }
        assertEquals(Decision.DIFFERENT_BINDING,
            arm.accept(binding, InputEvent(mismatches.first().trigger, 20L), 20L))
        assertEquals(Decision.ACCEPTED, arm.accept(binding, InputEvent(trigger, 20L), 20L))
    }

    @Test fun oldDuplicateFutureAndExpiredReceiptsCannotUseTheArm() {
        val arm = HandsFreeAuthorization(binding, armedAtNanos = 10L, untilNanos = 50L)
        fun press(received: Long, now: Long) = arm.accept(binding, InputEvent(trigger, received), now)
        assertEquals(Decision.STALE, press(10L, 20L))
        assertEquals(Decision.STALE, press(21L, 20L))
        assertEquals(Decision.ACCEPTED, press(20L, 20L))
        assertEquals(Decision.STALE, press(20L, 21L))
        assertEquals(Decision.ACCEPTED, press(21L, 22L))
        assertEquals(Decision.EXPIRED, press(49L, 50L))
    }

    @Test fun handsFreeIsAnAssignmentOutputWithNoVisibleDeviceCard() {
        val registration = HandsFreePhone.registration
        val device = Device(DeviceId("hands-free"), registration.ref.adapter, registration.label,
            registration.capabilities, listed = registration.listed)
        val directory = DeviceDirectory(mapOf(registration.ref to device))
        assertFalse(device in directory.listed(DeviceRole.OUTPUT))
        assertEquals(HandsFreeAction.entries.map(HandsFreeAction::capability), DeviceAssignments.endpoints(directory.devices)[device])
        assertNull(HandsFreeAction.CALL_CONTACT.normalize("112"))
        assertEquals("+12025550123", HandsFreeAction.SOS_TEXT.normalize("+1 (202) 555-0123"))
    }
}
