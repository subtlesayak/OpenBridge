package app.gripbridge.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.avmedia.gshockapi.io.IO.WatchButton

class CasioWatchSetupTest {
    @Test fun normalSetupCompletes() = runBlocking {
        assertTrue(awaitCasioSetup(1_000) {})
    }

    @Test fun libraryWrappedTimeoutStillUsesWatchSetupDeadline() = runBlocking {
        assertFalse(awaitCasioSetup(20) {
            try {
                awaitCancellation()
            } catch (failure: CancellationException) {
                throw IllegalStateException("Timed out waiting for watch connection", failure)
            }
        })
    }

    @Test fun failedReadUsesOnlyTheTimeLeftSinceTheAdvertisement() {
        val advertisement = 60_000_000_000L
        assertEquals(14_000L, remainingCasioRecoveryMs(14_000L, advertisement, advertisement))
        assertEquals(1_500L, remainingCasioRecoveryMs(14_000L, advertisement, advertisement + 12_500_000_000L))
        assertEquals(0L, remainingCasioRecoveryMs(14_000L, advertisement, advertisement + 15_000_000_000L))
    }

    @Test fun interruptedButtonReadEntersRecoveryAndTheNextReadCanDeliver() = runBlocking {
        assertNull(readCasioButton(1_000) { throw IllegalStateException("Interrupted GATT read") })
        assertNull(readCasioButton(20) {
            try {
                awaitCancellation()
            } catch (failure: CancellationException) {
                throw IllegalStateException("Wrapped button read timeout", failure)
            }
        })
        assertEquals(WatchButton.LOWER_RIGHT, readCasioButton(1_000) { WatchButton.LOWER_RIGHT })
    }

    @Test fun stoppingTheListenerDoesNotTurnCancellationIntoAFailedRead() = runBlocking {
        val failure = runCatching { readCasioButton(1_000) { throw CancellationException("Stopped") } }
        assertTrue(failure.exceptionOrNull() is CancellationException)
    }
}
