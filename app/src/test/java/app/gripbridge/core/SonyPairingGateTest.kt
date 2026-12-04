package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class SonyPairingGateTest {
    @Test fun failedCandidateKeepsSavedPeerAndOnlyCurrentBondCanReplaceIt() {
        val gate = SonyPairingGate()
        val first = SonyGattReceipts.Token(1, "new-peer", 101)
        val replacement = SonyGattReceipts.Token(1, "new-peer", 201)
        var saved = "previous-peer"
        val remember: (String) -> Unit = { saved = it }

        gate.open(100)
        assertTrue(gate.accept(false, 101, false, true, true, receipt = first).admitted)
        assertFalse(gate.confirmCandidate(first, { false }, remember))
        assertEquals("previous-peer", saved)
        gate.discardCandidate(first)

        gate.open(200)
        assertTrue(gate.accept(false, 201, false, true, true, receipt = replacement).admitted)
        assertFalse(gate.confirmCandidate(first, { true }, remember))
        assertEquals("previous-peer", saved)
        assertTrue(gate.confirmCandidate(replacement, { true }, remember))
        assertEquals("new-peer", saved)
        assertFalse(gate.confirmCandidate(replacement, { true }, remember))
    }

    @Test fun unknownPeerRequiresAnExplicitLiveWindow() {
        val gate=SonyPairingGate()
        assertFalse(gate.accept(false,100,true,true,true).admitted)
        gate.open(100);assertTrue(gate.accept(false,101,true,true,true).admitted)
        assertFalse(gate.accept(false,102,true,true,true).admitted)
    }
    @Test fun normalKnownReconnectNeverStartsBondRecovery() {
        val gate=SonyPairingGate()
        repeat(10){val decision=gate.accept(true,it.toLong(),true,true,false);assertTrue(decision.admitted);assertFalse(decision.requestTypedBond)}
    }
    @Test fun ordinaryKnownAddressWithoutBondOrEncryptionIsRejected() {
        val gate=SonyPairingGate()
        assertFalse(gate.accept(true,100,true,true,true).admitted)
        assertTrue(gate.accept(true,101,true,true,true,sessionEncrypted=true).admitted)
        assertFalse(gate.accept(false,102,true,true,true,sessionEncrypted=true).admitted)
    }
    @Test fun visualRemainingTimeRoundsUpWithoutChangingTheDeadline() {
        val gate=SonyPairingGate();gate.open(100)
        assertEquals(60,gate.remainingSeconds(100))
        assertEquals(60,gate.remainingSeconds(101))
        assertEquals(30,gate.remainingSeconds(30100))
        assertEquals(1,gate.remainingSeconds(60099))
        assertEquals(0,gate.remainingSeconds(60100))
        gate.open(70000);gate.accept(true,70001,false,true,false)
        assertEquals(0,gate.remainingSeconds(70002))
    }
    @Test fun approvedRecoveryIsExactlyOnceAndOnlyForMissingBond() {
        val gate=SonyPairingGate();gate.open(100)
        assertTrue(gate.accept(true,101,true,true,true).requestTypedBond)
        assertFalse(gate.accept(true,102,true,true,true).requestTypedBond)
        gate.open(200);assertFalse(gate.accept(true,201,true,true,false).requestTypedBond)
    }
    @Test fun disabledRecoveryOrOldApiNeverRequestsTypedBond() {
        val gate=SonyPairingGate();gate.open(100)
        assertFalse(gate.accept(true,101,false,true,true).requestTypedBond)
        gate.open(200);assertFalse(gate.accept(true,201,true,false,true).requestTypedBond)
    }
    @Test fun expiryAndCloseCannotAdmitNewPeerOrRequestRecovery() {
        val gate=SonyPairingGate();gate.open(100)
        assertFalse(gate.accept(false,60100,true,true,true).admitted)
        assertFalse(gate.accept(true,60101,true,true,true).requestTypedBond)
        gate.open(70000);gate.close();assertFalse(gate.accept(false,70001,true,true,true).admitted)
    }
    @Test fun knownPeerConsumesTheApprovalBeforeAnotherUnknownCanArrive() {
        val gate=SonyPairingGate();gate.open(100)
        assertTrue(gate.accept(true,101,false,true,false).admitted)
        assertFalse(gate.accept(false,102,false,true,true).admitted)
    }
    @Test fun advertisingWindowExpiresWithoutAConnection() {
        val gate=SonyPairingGate()
        assertFalse(gate.isOpen(100))
        gate.open(100)
        assertTrue(gate.isOpen(60099))
        assertFalse(gate.isOpen(60100))
        gate.open(60200)
        assertTrue(gate.isOpen(60201))
        gate.close()
        assertFalse(gate.isOpen(60202))
    }
    @Test fun acceptedPeerClearsAdvertisedPairingFlagUntilUserReopens() {
        val gate=SonyPairingGate();gate.open(100)
        assertEquals(0xEC,SonyAdvertisement.manufacturerData(gate.isOpen(101))[7].toInt() and 255)
        gate.accept(true,102,false,true,true)
        assertEquals(0xAC,SonyAdvertisement.manufacturerData(gate.isOpen(103))[7].toInt() and 255)
        gate.open(200)
        assertEquals(0xEC,SonyAdvertisement.manufacturerData(gate.isOpen(201))[7].toInt() and 255)
    }
    @Test fun observationReportsTheExactExpiryWithoutExtendingAdmission() {
        val gate=SonyPairingGate()
        assertEquals(SonyPairingGate.WindowState.CLOSED,gate.windowState(100))
        gate.open(100)
        repeat(10) { assertEquals(SonyPairingGate.WindowState.OPEN,gate.windowState(60099)) }
        assertEquals(SonyPairingGate.WindowState.EXPIRED,gate.windowState(60100))
        assertFalse(gate.accept(false,60100,true,true,true).admitted)
        assertEquals(SonyPairingGate.WindowState.EXPIRED,gate.windowState(60101))
    }
    @Test fun admittedConnectionConsumesWindowWithoutClaimingABond() {
        val gate=SonyPairingGate();gate.open(100)
        assertTrue(gate.accept(false,101,false,true,true).admitted)
        assertEquals(SonyPairingGate.WindowState.CONSUMED,gate.windowState(102))
        assertEquals(SonyPairingGate.WindowState.CONSUMED,gate.windowState(60101))
        assertFalse(gate.accept(false,103,false,true,true).admitted)
    }
    @Test fun readingConsumedStateCannotRearmTypedRecovery() {
        val gate=SonyPairingGate();gate.open(100)
        assertTrue(gate.accept(true,101,true,true,true).requestTypedBond)
        repeat(10) {
            assertEquals(SonyPairingGate.WindowState.CONSUMED,gate.windowState(102L+it))
            assertFalse(gate.accept(true,102L+it,true,true,true).requestTypedBond)
        }
    }
    @Test fun explicitReopenReplacesConsumedAndExpiredStatus() {
        val gate=SonyPairingGate();gate.open(100)
        gate.accept(true,101,false,true,true)
        gate.open(200)
        assertEquals(SonyPairingGate.WindowState.OPEN,gate.windowState(201))
        assertEquals(SonyPairingGate.WindowState.EXPIRED,gate.windowState(60200))
        gate.open(60300)
        assertEquals(SonyPairingGate.WindowState.OPEN,gate.windowState(60301))
        assertTrue(gate.accept(false,60301,false,true,true).admitted)
    }
    @Test fun stopClearsConsumedOrExpiredPresentationWithoutApprovingAnotherPeer() {
        val gate=SonyPairingGate();gate.open(100)
        gate.accept(true,101,false,true,true);gate.close()
        assertEquals(SonyPairingGate.WindowState.CLOSED,gate.windowState(102))
        gate.open(200)
        assertEquals(SonyPairingGate.WindowState.EXPIRED,gate.windowState(60200))
        gate.close()
        assertEquals(SonyPairingGate.WindowState.CLOSED,gate.windowState(60201))
        assertFalse(gate.accept(false,60201,true,true,true).admitted)
        assertFalse(gate.accept(true,60202,true,true,true).requestTypedBond)
        assertEquals(SonyPairingGate.WindowState.CLOSED,gate.windowState(60203))
    }
}
