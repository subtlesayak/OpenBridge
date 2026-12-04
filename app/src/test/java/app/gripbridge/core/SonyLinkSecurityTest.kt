package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class SonyLinkSecurityTest {
    @Test fun leKeyLossRequiresFreshEncryptionWithoutReplayingQueuedInput() {
        val link = SonyLinkSecurity()
        link.connect(100, 0, 12)
        link.observeEncryption(encrypted(110))
        link.observeLeKeyMissing(120)
        assertFalse(link.sessionEncrypted)
        assertFalse(link.acceptWrite(true, true, 12, 125, encryptedAttWrite = true))
        link.observeEncryption(encrypted(119))
        assertFalse(allowed(link, time = 127))
        link.observeEncryption(encrypted(130))
        assertFalse(link.acceptWrite(true, true, 12, 131, 129, encryptedAttWrite = true))
        assertTrue(allowed(link, time = 131))
        link.observeLeKeyMissing(120)
        assertTrue(allowed(link, time = 132))
    }

    @Test fun initialPairingExceptionCannotOverrideEncryptionFailureOrDowngrade() {
        val failures = listOf(
            SonySecurityDiagnostics.captureEncryption(130,2,0,false,0,2),
            SonySecurityDiagnostics.captureEncryption(130,2,5,true,16,2),
            SonySecurityDiagnostics.captureEncryption(130,2,0,true,7,2),
            SonySecurityDiagnostics.captureEncryption(130,2,0,true,16,1),
            SonySecurityDiagnostics.captureEncryption(130,2,0,true,null,2),
        )
        for (failure in failures) {
            val link = SonyLinkSecurity()
            link.connect(100,60100,10)
            link.observeBond(SonySecurityDiagnostics.captureBond(105,10,11))
            link.observeEncryption(encrypted(110))
            link.observeEncryption(failure)
            assertFalse(failure.toString(), allowed(link,11,140))
            link.observeBond(SonySecurityDiagnostics.captureBond(150,11,12))
            assertFalse("Bond completion cannot override failed encryption", allowed(link,12,160))
            link.observeEncryption(encrypted(170))
            assertFalse("Recovery must not replay pre-recovery input", link.acceptWrite(true,true,12,180,160))
            assertTrue("A fresh press after confirmed encryption works", allowed(link,12,180))
        }
    }

    @Test fun explicitPreviousBondDetectsLossWhenEarlierBondBroadcastWasMissed() {
        val link = SonyLinkSecurity()
        link.connect(100,60100,11)
        link.observeBond(SonySecurityDiagnostics.captureBond(110,12,10))
        assertTrue(link.bondLostDuringSession)
        link.observeBond(SonySecurityDiagnostics.captureBond(120,10,11))
        assertFalse(allowed(link,11,130))
        link.observeBond(SonySecurityDiagnostics.captureBond(140,11,12))
        assertFalse(allowed(link,12,150))
        link.observeEncryption(encrypted(160))
        assertTrue(allowed(link,12,170))
    }

    private fun encrypted(time: Long = 110) = SonySecurityDiagnostics.captureEncryption(time,2,0,true,16,2)
    private fun allowed(link: SonyLinkSecurity, bond: Int = 12, time: Long = 120) =
        link.acceptWrite(true,true,bond,time)

    @Test fun savedAddressAndActiveConnectionAloneNeverAuthorizeUnbondedOrBondingWrites() {
        val link=SonyLinkSecurity();link.connect(100,0,10)
        assertFalse(allowed(link,10));assertFalse(allowed(link,11))
        assertFalse(link.acceptWrite(false,true,12,120))
        assertFalse(link.acceptWrite(true,false,12,120))
    }
    @Test fun rememberedBondNeverSubstitutesForCurrentLinkEncryption() {
        val link=SonyLinkSecurity();link.connect(100,0,12)
        assertFalse(allowed(link))
        assertTrue(link.acceptWrite(true,true,12,120,120,encryptedAttWrite=true))
        link.observeBond(SonySecurityDiagnostics.captureBond(110,12,11))
        assertTrue(link.bondLostDuringSession)
        assertFalse(allowed(link,12))
        link.observeBond(SonySecurityDiagnostics.captureBond(120,11,12))
        assertFalse(allowed(link,12,130))
    }
    @Test fun confirmedLiveEncryptionSurvivesSpuriousRebondingAndBondNoneUntilDisconnect() {
        val link=SonyLinkSecurity();link.connect(100,0,12);link.observeEncryption(encrypted())
        link.observeBond(SonySecurityDiagnostics.captureBond(115,12,11))
        assertTrue(allowed(link,11))
        link.observeBond(SonySecurityDiagnostics.captureBond(121,11,10))
        assertTrue(allowed(link,10,125))
        link.disconnect()
        assertFalse(link.sessionEncrypted);assertFalse(allowed(link,12,130))
        link.connect(140,0,10)
        assertFalse(allowed(link,10,150))
    }
    @Test fun explicitCandidateNeedsEncryptedInputAndCannotGrantAnotherPeer() {
        val gate=SonyPairingGate();gate.open(100)
        val admitted=gate.accept(false,101,false,true,true)
        val link=SonyLinkSecurity();link.connect(101,admitted.pairingCandidateUntil,10)
        assertFalse(allowed(link,10))
        link.observeBond(SonySecurityDiagnostics.captureBond(110,10,11))
        assertFalse(allowed(link,11))
        assertTrue(link.acceptWrite(true,true,11,120,120,encryptedAttWrite=true))
        assertFalse(link.acceptWrite(false,true,11,120))
        assertFalse(link.acceptWrite(true,false,11,120))
        assertFalse(allowed(link,11,60100))
        link.observeBond(SonySecurityDiagnostics.captureBond(60101,11,12))
        assertFalse(allowed(link,12,60102))
        assertTrue(link.acceptWrite(true,true,12,60102,60102,encryptedAttWrite=true))
    }
    @Test fun encryptionMustBeSuccessfulLeAes128AndBelongToThisConnection() {
        val events=listOf(
            SonySecurityDiagnostics.captureEncryption(110,2,5,true,16,2),
            SonySecurityDiagnostics.captureEncryption(110,2,0,false,16,2),
            SonySecurityDiagnostics.captureEncryption(110,2,0,true,7,2),
            SonySecurityDiagnostics.captureEncryption(110,1,0,true,16,2),
            SonySecurityDiagnostics.captureEncryption(110,2,0,true,16,1),
            SonySecurityDiagnostics.captureEncryption(110,null,0,true,16,2),
            SonySecurityDiagnostics.captureEncryption(110,2,null,true,16,2),
            encrypted(99),
        )
        for(event in events) {
            val link=SonyLinkSecurity();link.connect(100,0,10);link.observeEncryption(event)
            assertFalse(event.toString(),link.sessionEncrypted)
            assertFalse(allowed(link,10))
        }
    }
    @Test fun aLaterEncryptionEventNeverReplaysAnEarlierRejectedWrite() {
        val link=SonyLinkSecurity();link.connect(100,0,10)
        var commands=0
        fun write(receipt: Long, handled: Long) {
            if(link.acceptWrite(true,true,10,handled,receipt)) commands++
        }
        write(105,105)
        link.observeEncryption(encrypted(110))
        write(106,120) // Handler delay cannot turn pre-encryption input into a command.
        assertEquals(0,commands)
        write(120,120)
        assertEquals(1,commands)
        link.disconnect();link.connect(130,0,10)
        write(140,140)
        assertEquals(1,commands)
    }
    @Test fun laterBondingObservationCannotRetroactivelyApproveAnUnbondedFirstPress() {
        val link=SonyLinkSecurity();link.connect(100,60100,10)
        link.observeBond(SonySecurityDiagnostics.captureBond(110,10,11))
        assertFalse(link.acceptWrite(true,true,10,120,105))
        assertFalse(link.acceptWrite(true,true,11,120,115))
    }
    @Test fun explicitEncryptionLossRevokesBothLatchAndBondedFallback() {
        val link=SonyLinkSecurity();link.connect(100,0,12);link.observeEncryption(encrypted())
        assertTrue(allowed(link))
        link.observeEncryption(SonySecurityDiagnostics.captureEncryption(130,2,0,false,0,2))
        assertFalse(link.sessionEncrypted);assertFalse(allowed(link,12,140))
    }
    @Test fun successfulButInsufficientEncryptionRevokesPreviousTrust() {
        for (event in listOf(
            SonySecurityDiagnostics.captureEncryption(130,2,0,true,7,2),
            SonySecurityDiagnostics.captureEncryption(130,2,0,true,16,1),
            SonySecurityDiagnostics.captureEncryption(130,2,0,true,null,2),
        )) {
            val link=SonyLinkSecurity();link.connect(100,0,12);link.observeEncryption(encrypted())
            link.observeEncryption(event)
            assertFalse(link.sessionEncrypted);assertFalse(allowed(link,12,140))
        }
    }
    @Test fun delayedOlderEventsCannotReauthorizeAfterARecentFailure() {
        val link=SonyLinkSecurity();link.connect(100,0,12);link.observeEncryption(encrypted())
        link.observeEncryption(SonySecurityDiagnostics.captureEncryption(140,2,5,false,0,2))
        link.observeEncryption(encrypted(130))
        assertFalse(link.sessionEncrypted);assertFalse(allowed(link,12,150))
        link.observeBond(SonySecurityDiagnostics.captureBond(160,12,10))
        link.observeBond(SonySecurityDiagnostics.captureBond(155,11,12))
        assertFalse(allowed(link,12,170))
    }
    @Test fun redundantValidEncryptionDoesNotInvalidateEarlierSecureWrites() {
        val link=SonyLinkSecurity();link.connect(100,0,12);link.observeEncryption(encrypted())
        link.observeBond(SonySecurityDiagnostics.captureBond(115,12,11))
        link.observeEncryption(encrypted(130))
        assertTrue(link.acceptWrite(true,true,11,140,120))
    }
    @Test fun staleEventsAndAclDisconnectCannotAffectANewerConnection() {
        val link=SonyLinkSecurity();link.connect(100,0,12);link.observeEncryption(encrypted())
        assertTrue(link.disconnectIfCurrent(120))
        link.connect(200,0,12)
        link.observeEncryption(encrypted(150))
        link.observeBond(SonySecurityDiagnostics.captureBond(160,12,10))
        assertFalse(link.disconnectIfCurrent(170))
        assertFalse(link.sessionEncrypted)
        assertFalse(allowed(link,12,210))
    }
    @Test fun encryptedAttWritesStillNeedTheApprovedCurrentConnectionAndCannotBypassRevocation() {
        val link=SonyLinkSecurity();link.connect(100,0,12)
        assertTrue(link.acceptWrite(true,true,12,120,120,true))
        assertFalse(link.acceptWrite(false,true,12,120,120,true))
        assertFalse(link.acceptWrite(true,false,12,120,120,true))
        assertFalse(link.acceptWrite(true,true,12,120,99,true))
        assertFalse(link.acceptWrite(true,true,12,120,121,true))
        link.observeEncryption(SonySecurityDiagnostics.captureEncryption(130,2,0,false,0,2))
        assertFalse(link.acceptWrite(true,true,12,140,140,true))
        link.observeEncryption(encrypted(150))
        assertFalse(link.acceptWrite(true,true,12,160,140,true))
        assertTrue(link.acceptWrite(true,true,12,160,160,true))
        link.disconnect();assertFalse(link.acceptWrite(true,true,12,170,170,true))
    }
}
