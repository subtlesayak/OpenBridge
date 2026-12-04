package app.gripbridge.insta360

import app.gripbridge.core.TargetDelivery.State
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class X4CommandOutcomeTest {
    @Test fun failureBeforeWriteKeepsThePreflightMessage() {
        val delivery = X4CommandOutcome().finish("Confirmed", Result.failure(IOException("Set the X4 to Photo mode.")))

        assertEquals(State.FAILED, delivery.state)
        assertEquals("Set the X4 to Photo mode.", delivery.detail)
    }

    @Test fun missingConfirmationAfterWriteAsksTheUserToCheckTheCamera() {
        val outcome = X4CommandOutcome().apply { writeMayHaveApplied = true }

        val delivery = outcome.finish("Confirmed", Result.failure(IOException("Response timed out.")))

        assertEquals(State.UNKNOWN, delivery.state)
        assertTrue(delivery.detail.contains("Check the camera"))
    }

    @Test fun successfulReadbackConfirmsTheChange() {
        val outcome = X4CommandOutcome().apply { writeMayHaveApplied = true }

        val delivery = outcome.finish("X4 confirmed Photo mode.", Result.success(Unit))

        assertEquals(State.ACKNOWLEDGED, delivery.state)
        assertEquals("X4 confirmed Photo mode.", delivery.detail)
    }
}
