package app.gripbridge.interop

import app.gripbridge.core.PadAction
import app.gripbridge.core.PadButton
import org.junit.Assert.*
import org.junit.Test

class ControllerAssignmentSlotTest {
    @Test
    fun aSavedControllerOverridesTheWholeMappingAndCanReturnToTheSharedMapping() {
        val shared = ControllerAssignmentSlot(PadButton.SOUTH)
        val first = ControllerAssignmentSlot(PadButton.SOUTH, DeviceId("00000000-0000-0000-0000-000000000001"))
        val second = ControllerAssignmentSlot(PadButton.SOUTH, DeviceId("00000000-0000-0000-0000-000000000002"))
        val values = mutableMapOf(
            shared.action to PadAction.TAKE_PHOTO.name,
            shared.camera to "shared camera",
            second.action to PadAction.PLAY_PAUSE.name,
            second.player to "specific player",
        )

        assertEquals(shared, first.effective(values::containsKey))
        assertEquals(second, second.effective(values::containsKey))
        assertEquals("specific player", values[second.effective(values::containsKey).player])
        assertNull(values[second.effective(values::containsKey).camera])

        values[first.action] = PadAction.UNASSIGNED.name
        assertEquals(PadAction.UNASSIGNED.name, values[first.effective(values::containsKey).action])
        assertEquals(setOf(first, second), ControllerAssignmentSlot.overrides(values).toSet())
        for (key in first.keys) values.remove(key)
        assertEquals("shared camera", values[first.effective(values::containsKey).camera])
        assertEquals(listOf(second), ControllerAssignmentSlot.overrides(values))
    }
}
