package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class SonyPairingCompletionTest {
    @Test fun bondedLinkAutomaticallyEnablesAfterOneSecondOfQuiet() {
        val pairing = SonyPairingCompletion()
        assertFalse(pairing.ready(false, false, 1_000))
        assertFalse(pairing.ready(true, false, 1_500))
        assertFalse(pairing.ready(true, false, 2_499))
        assertTrue(pairing.ready(true, false, 2_500))
    }

    @Test fun pairingInputOrLinkLossRestartsTheQuietPeriod() {
        val pairing = SonyPairingCompletion()
        assertFalse(pairing.ready(true, false, 500))
        pairing.resetQuietPeriod()
        assertFalse(pairing.ready(true, false, 1_500))
        assertFalse(pairing.ready(false, false, 2_500))
        assertFalse(pairing.ready(true, false, 3_000))
        assertTrue(pairing.ready(true, false, 4_000))
    }

    @Test fun confirmedBondCanFinishAfterDisconnectWhileSavedBondRemains() {
        val pairing = SonyPairingCompletion()
        assertFalse(pairing.ready(false, true, 500))
        assertFalse(pairing.ready(false, true, 1_500))
        pairing.confirmBond()
        pairing.resetQuietPeriod()
        assertFalse(pairing.ready(false, true, 2_000))
        assertFalse(pairing.ready(false, false, 3_000))
        assertFalse(pairing.ready(false, true, 3_500))
        assertTrue(pairing.ready(false, true, 4_500))
        pairing.begin()
        assertFalse(pairing.ready(false, true, 5_500))
    }

    @Test fun heldPairingInputStaysBlockedAfterAutomaticCompletion() {
        val pairing = SonyPairingCompletion()
        val fence = SonyGalleryInputFence()
        val decoder = SonyCommandDecoder()
        decoder.decode(hexBytes("01 0F"), 100)
        assertFalse(pairing.ready(true, false, 200))
        assertTrue(pairing.ready(true, false, 1_200))
        fence.cutOver(decoder.pressedKeys(), 1_200_000_000)
        assertFalse(fence.allow(decoder.decode(hexBytes("01 0F"), 1_250)!!, 1_250_000_000))
        assertFalse(fence.allow(decoder.decode(hexBytes("01 0E"), 1_350)!!, 1_350_000_000))
        assertTrue(fence.allow(decoder.decode(hexBytes("01 0F"), 1_450)!!, 1_450_000_000))
    }
}
