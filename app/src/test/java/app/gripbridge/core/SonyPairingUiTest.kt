package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class SonyPairingUiTest {
    @Test fun pairedConnectedActiveActionsNeverShowRetryOrExpiryGuidance() {
        for(window in SonyPairingGate.WindowState.entries) {
            val ui = SonyPairingUi.render(true,true,12,true,window,40)
            assertEquals("Connected · waiting for grip input",ui.status)
            assertTrue(ui.guidance.contains("Test a button"))
            assertFalse(ui.guidance.contains("expired"))
            assertFalse(ui.guidance.contains("try again"))
            assertFalse(ui.guidance.contains("hold MOVIE"))
        }
    }
    @Test fun connectedUnconfirmedKeepsConsentAndPauseGuidanceAtEveryWindowState() {
        for(bond in listOf(10,11)) for(window in SonyPairingGate.WindowState.entries) {
            val ui = SonyPairingUi.render(true,true,bond,false,window,30)
            assertEquals("Connected · bond unconfirmed",ui.status)
            assertTrue(ui.guidance.contains("Pair prompt"))
            assertTrue(ui.guidance.contains("Remote actions paused"))
        }
    }
    @Test fun disconnectedBondedClosedWindowGivesOrdinaryReconnectInstruction() {
        val ui = SonyPairingUi.render(true,false,12,true,SonyPairingGate.WindowState.CLOSED,0)
        assertTrue(ui.guidance.contains("Press a button on the remote to reconnect"))
        assertTrue(ui.guidance.contains("Refresh grip connection"))
        assertFalse(ui.guidance.contains("try again"))
        assertEquals("",ui.countdown)
    }
    @Test fun savedPeerWithExplicitMissingBondRequiresPairingInsteadOfOrdinaryReconnect() {
        val missing = SonyPairingUi.render(true,false,10,true,SonyPairingGate.WindowState.CLOSED,0,
            savedPeerMissingBond = true)
        assertEquals("Saved pairing unavailable",missing.status)
        assertTrue(missing.guidance.contains("Android no longer has the saved grip pairing"))
        assertTrue(missing.guidance.contains("may replace its pairing with a Sony camera"))
        assertFalse(missing.guidance.contains("Press a button on the remote to reconnect"))

        val pairing = SonyPairingUi.render(true,false,10,false,SonyPairingGate.WindowState.OPEN,59,
            savedPeerMissingBond = true)
        assertEquals("59 seconds remaining",pairing.countdown)
        assertTrue(pairing.guidance.contains("hold MOVIE + C1"))
    }
    @Test fun allConnectionBondWindowActionCombinationsHaveConsistentStatusAndCountdown() {
        for(active in listOf(false,true)) for(connected in listOf(false,true))
            for(bond in 10..12) for(armed in listOf(false,true))
                for(window in SonyPairingGate.WindowState.entries) {
                    val ui = SonyPairingUi.render(active,connected,bond,armed,window,15)
                    assertEquals(active && window == SonyPairingGate.WindowState.OPEN,ui.countdown.isNotEmpty())
                    if(!active) { assertEquals("Bridge stopped",ui.status); assertFalse(ui.guidance.contains("hold MOVIE")) }
                    else if(connected) {
                        assertEquals(if(bond == 12) "Connected · waiting for grip input" else "Connected · bond unconfirmed",ui.status)
                        if(armed) assertFalse(ui.guidance.contains("before enabling"))
                    }
                }
    }
    @Test fun observedInputIsShownEvenWhenAndroidHasNotReportedTheBond() {
        for (bond in listOf(10, 12)) {
            val ui = SonyPairingUi.render(true,true,bond,true,SonyPairingGate.WindowState.CLOSED,0,
                inputReceived = true)
            assertEquals("Connected · grip input received",ui.status)
            assertTrue(ui.guidance.contains("OpenBridge received input on this connection"))
        }
    }

    @Test fun connectedPairedGripShowsAutomaticCompletionWhileInputSettles() {
        val ui = SonyPairingUi.render(true,true,12,false,SonyPairingGate.WindowState.CONSUMED,0)
        assertTrue(ui.guidance.contains("OpenBridge is enabling remote actions"))
    }
    @Test fun countdownTicksChangeStableLiveGuidanceOnlyAtThirtySecondMilestone() {
        val guidance = (60 downTo 1).map { seconds ->
            SonyPairingUi.render(true,false,10,false,SonyPairingGate.WindowState.OPEN,seconds).guidance
        }
        assertEquals(2,guidance.distinct().size)
        assertEquals(1,guidance.zipWithNext().count { (before,after) -> before != after })
        assertTrue(guidance.first().contains("60 seconds"))
        assertTrue(guidance.last().contains("30 seconds or less"))
        val expired = SonyPairingUi.render(true,false,10,false,SonyPairingGate.WindowState.EXPIRED,0)
        assertTrue(expired.guidance.contains("expired"))
        assertEquals("",expired.countdown)
    }
    @Test fun renderingUnconfirmedPeerNeverExtendsWindowOrRearmsAdmission() {
        val gate = SonyPairingGate(); gate.open(100)
        repeat(20) {
            SonyPairingUi.render(true,true,11,false,gate.windowState(60099),gate.remainingSeconds(60099))
        }
        assertEquals(1,gate.remainingSeconds(60099))
        assertEquals(0,gate.remainingSeconds(60100))
        assertFalse(gate.accept(false,60100,true,true,true).admitted)
    }
}
