package app.gripbridge.core

import app.gripbridge.core.GamepadPressGate.Channel.HAT
import app.gripbridge.core.GamepadPressGate.Channel.KEY
import org.junit.Assert.*
import org.junit.Test

class GamepadPressGateTest {
    @Test fun controllerTimestampKeepsInputDelayAndElapsedClockOffset() {
        assertEquals(49_800_000_000L, gamepadEventElapsedNanos(9_800, 10_000, 50_000))
        assertNull(gamepadEventElapsedNanos(10_001, 10_000, 50_000))
        assertNull(gamepadEventElapsedNanos(-1, 10_000, 50_000))
    }

    @Test fun playbackTargetCanBePinnedOrFollowOnlyAnUnambiguousMediaProfile() {
        val follow = PadMediaTarget.FOLLOW_TARGET
        assertEquals(PadMediaTarget.PHONE, follow.resolve(RemoteProfile.ANDROID_MEDIA))
        assertEquals(PadMediaTarget.COMPUTER, follow.resolve(RemoteProfile.DESKTOP_MEDIA))
        assertNull(follow.resolve(RemoteProfile.CAMERA))
        assertNull(follow.resolve(RemoteProfile.COMBINED))
        assertEquals(PadMediaTarget.PHONE, PadMediaTarget.PHONE.resolve(RemoteProfile.DESKTOP_MEDIA))
        assertEquals(PadMediaTarget.COMPUTER, PadMediaTarget.COMPUTER.resolve(RemoteProfile.ANDROID_MEDIA))
    }

    @Test fun pinnedCameraResolvesOnlyItsAuthorizedLink() {
        val primary = "primary link"
        val secondary = "secondary link"
        val authorized = mutableMapOf(primary to "ride camera", secondary to "tripod camera")
        fun route(pin: String?) = gamepadCameraLink(pin, primary, secondary, authorized::get)

        assertEquals(primary, route(null))
        assertEquals(primary, route("ride camera"))
        assertEquals(secondary, route("tripod camera"))
        authorized.remove(secondary)
        assertNull(route("tripod camera"))
        assertEquals(primary, route("ride camera"))
        authorized[secondary] = "replacement camera"
        assertNull(route("tripod camera"))
        assertEquals(secondary, route("replacement camera"))
    }

    @Test fun mergesKeyAndHatAndSuppressesDelayedDuplicate() {
        val gate = GamepadPressGate<PadButton>()
        val pad = "controller"
        val button = PadButton.UP
        assertTrue(gate.update(pad, button, KEY, true, 100, true))
        assertFalse(gate.update(pad, button, KEY, false, 120, true))
        assertFalse(gate.update(pad, button, HAT, true, 125, true))
        assertFalse(gate.update(pad, button, KEY, true, 130, true))
        assertFalse(gate.update(pad, button, HAT, false, 140, true))
        assertFalse(gate.update(pad, button, KEY, true, 200, true))
        assertFalse(gate.update(pad, button, KEY, false, 210, true))
        assertTrue(gate.update(pad, button, KEY, true, 220, true))
    }

    @Test fun stickDirectionUsesTheDominantAxisAndRearmsAtCenter() {
        val stick = GamepadStick.LEFT
        assertNull(stick.direction(0.45f, -0.6f, emptySet()))
        val left = stick.direction(-0.85f, -0.72f, emptySet())
        assertEquals(PadButton.LEFT_STICK_LEFT, left)
        val held = setOf(checkNotNull(left))
        assertEquals(left, stick.direction(-0.42f, -0.65f, held))
        assertNull(stick.direction(-0.12f, -0.35f, held))
        assertEquals(PadButton.LEFT_STICK_UP, stick.direction(0.1f, -1f, emptySet()))
        assertEquals(PadButton.RIGHT_STICK_DOWN, GamepadStick.RIGHT.direction(-0.7f, 0.92f, held))
    }

    @Test fun analogAndDigitalTriggerRepresentationsDispatchOnePress() {
        val gate = GamepadPressGate<PadButton>()
        val pad = "controller"
        val button = PadButton.L2
        assertTrue(gate.update(pad, button, HAT, true, 100, true))
        assertFalse(gate.update(pad, button, KEY, true, 120, true))
        assertFalse(gate.update(pad, button, HAT, false, 500, true))
        assertFalse(gate.update(pad, button, KEY, false, 510, true))
        assertTrue(gate.update(pad, button, KEY, true, 560, true))
        assertFalse(gate.update(pad, button, HAT, true, 570, true))
    }

    @Test fun cutoverRequiresReleaseAndRepeatCannotStartACommand() {
        val gate = GamepadPressGate<PadButton>()
        val pad = "controller"
        val button = PadButton.L1
        assertTrue(gate.update(pad, button, KEY, true, 100, true))
        gate.cutover()
        assertFalse(gate.update(pad, button, KEY, true, 110, true))
        assertFalse(gate.update(pad, button, KEY, false, 120, true))
        assertFalse(gate.update(pad, button, KEY, true, 130, false))
        assertFalse(gate.update(pad, button, KEY, true, 140, true))
        assertFalse(gate.update(pad, button, KEY, false, 150, false))
        assertTrue(gate.update(pad, button, KEY, true, 160, true))
    }

    @Test fun focusLossRecoversMissingKeyReleaseAndKeepsHeldAxesBlocked() {
        val gate = GamepadPressGate<PadButton>()
        val pad = "controller"
        assertTrue(gate.update(pad, PadButton.KEY_F1, KEY, true, 100, true))
        assertTrue(gate.update(pad, PadButton.L2, HAT, true, 100, true))
        gate.loseWindowFocus()
        gate.cutover()

        assertTrue(gate.update(pad, PadButton.KEY_F1, KEY, true, 200, true))
        assertFalse(gate.update(pad, PadButton.L2, KEY, true, 200, true))
        assertFalse(gate.update(pad, PadButton.L2, HAT, false, 210, true))
        assertFalse(gate.update(pad, PadButton.L2, KEY, false, 211, true))
        assertTrue(gate.update(pad, PadButton.L2, HAT, true, 220, true))
    }

    @Test fun mappedAndUnmappedKeySequencesKeepTheInitialInterceptionDecision() {
        val gate = GamepadPressGate<PadButton>()
        val pad = "keyboard"
        val button = PadButton.KEY_VOLUME_UP
        assertTrue(gate.interceptKey(pad, button, down = true, fresh = true) { true })
        gate.cutover()
        assertTrue(gate.interceptKey(pad, button, down = true, fresh = false) { false })
        assertTrue(gate.interceptKey(pad, button, down = false, fresh = false) { false })

        assertFalse(gate.interceptKey(pad, button, down = true, fresh = true) { false })
        gate.cutover()
        assertFalse(gate.interceptKey(pad, button, down = true, fresh = false) { true })
        assertFalse(gate.interceptKey(pad, button, down = false, fresh = false) { true })
        assertTrue(gate.interceptKey(pad, button, down = true, fresh = true) { true })
        gate.loseWindowFocus()
        assertFalse(gate.interceptKey(pad, button, down = false, fresh = false) { true })
    }
}
