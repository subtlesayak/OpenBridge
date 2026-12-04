package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test
import java.util.ArrayDeque

class SonySecurityDiagnosticsTest {
    @Test fun queuedBondObservationsPreserveBothTransitionsAfterLiveValueAdvances() {
        val extras = mutableMapOf<String, Any?>("previous" to 12, "current" to 11)
        val queue = ArrayDeque<() -> Unit>()
        val lines = mutableListOf<String>()
        fun receive(time: Long) {
            val event = SonySecurityDiagnostics.captureBond(time, extras["previous"], extras["current"])
            queue.add { SonySecurityDiagnostics.bondLine(event, true, true)?.let(lines::add) }
        }
        receive(100)
        extras["previous"] = 11; extras["current"] = 12
        receive(110)
        extras.clear() // Neither queued event may re-read this now-missing live data.
        while (queue.isNotEmpty()) queue.removeFirst().invoke()
        assertEquals(listOf(
            "Sony bond state=11 previous=12 receipt_elapsed_ms=100 source=broadcast",
            "Sony bond state=12 previous=11 receipt_elapsed_ms=110 source=broadcast",
        ), lines)
    }

    @Test fun allDocumentedBondStatesSurviveWhileInvalidAndMissingStatesStayUnknown() {
        for (value in 10..12) {
            val event = SonySecurityDiagnostics.captureBond(0, value, value)
            assertEquals(value, event.previous)
            assertEquals(value, event.current)
        }
        for (value in listOf(null, 0, 9, 13, Int.MIN_VALUE, Int.MAX_VALUE, "12", 12L, true)) {
            val event = SonySecurityDiagnostics.captureBond(10, value, value)
            assertNull(event.previous)
            assertNull(event.current)
            assertEquals("Sony bond state=unknown previous=unknown receipt_elapsed_ms=10 source=broadcast",
                SonySecurityDiagnostics.bondLine(event, true, true))
        }
    }

    @Test fun queuedUnknownOrInvalidObservationClearsPriorReportedBondConfirmation() {
        val events = listOf(
            SonySecurityDiagnostics.captureBond(10, 11, 12),
            SonySecurityDiagnostics.captureBond(20, 12, null),
            SonySecurityDiagnostics.captureBond(30, 12, 99),
            SonySecurityDiagnostics.captureBond(40, 12, 11),
        )
        assertEquals(listOf(true, false, false, false), events.map { it.reportsBonded })
        assertNull(events[1].current)
        assertNull(events[2].current)
        assertTrue(SonySecurityDiagnostics.bondLine(events[1], true, true)!!.contains("state=unknown"))
    }

    @Test fun missingEncryptionIsNotReportedAsSuccessOrDisabled() {
        val missing = SonySecurityDiagnostics.captureEncryption(20, null, null, null, null, null)
        assertEquals("Sony encryption status=unknown enabled=unknown key_size=unknown transport=unknown algorithm=unknown receipt_elapsed_ms=20 source=broadcast",
            SonySecurityDiagnostics.encryptionLine(missing, true, true))
        val disabled = SonySecurityDiagnostics.captureEncryption(21, 2, 0, false, 0, 0)
        assertEquals(0, disabled.status)
        assertEquals(false, disabled.enabled)
        assertEquals(0, disabled.keySize)
        assertEquals("Sony encryption status=0 enabled=false key_size=0 transport=2 algorithm=0 receipt_elapsed_ms=21 source=broadcast",
            SonySecurityDiagnostics.encryptionLine(disabled, true, true))
    }

    @Test fun encryptionSuccessRetainsReportedScalarsWithoutClaimingAuthentication() {
        val event = SonySecurityDiagnostics.captureEncryption(30, 2, 0, true, 16, 2)
        val line = SonySecurityDiagnostics.encryptionLine(event, true, true)!!
        assertEquals("Sony encryption status=0 enabled=true key_size=16 transport=2 algorithm=2 receipt_elapsed_ms=30 source=broadcast", line)
        for (claim in listOf("MITM", "authenticated", "bonded", "confirmed", "PASS", "AuthReq")) {
            assertFalse(claim, line.contains(claim))
        }
    }

    @Test fun scalarSnapshotsDoNotCollapseFailureStatusOrFalseValues() {
        val event = SonySecurityDiagnostics.captureEncryption(40, 1, 5, false, 0, 0)
        assertEquals(1, event.transport)
        assertEquals(5, event.status)
        assertEquals(false, event.enabled)
        assertTrue(SonySecurityDiagnostics.encryptionLine(event, true, true)!!.contains("status=5 enabled=false"))
    }

    @Test fun neitherUnapprovedNorNoncurrentPeersProduceDiagnosticOutput() {
        val bond = SonySecurityDiagnostics.captureBond(50, 12, 11)
        val encryption = SonySecurityDiagnostics.captureEncryption(51, 2, 0, true, 16, 2)
        for ((approved, current) in listOf(false to false, false to true, true to false)) {
            assertNull(SonySecurityDiagnostics.bondLine(bond, approved, current))
            assertNull(SonySecurityDiagnostics.encryptionLine(encryption, approved, current))
        }
        assertNotNull(SonySecurityDiagnostics.bondLine(bond, true, true))
        assertNotNull(SonySecurityDiagnostics.encryptionLine(encryption, true, true))
    }

    @Test fun invalidScalarsAreUnknownWithoutInventingAValidState() {
        val event = SonySecurityDiagnostics.captureEncryption(-1, 0, 256, "false", 17, -1)
        assertEquals(SonySecurityDiagnostics.EncryptionObservation(null, null, null, null, null, null), event)
        assertTrue(SonySecurityDiagnostics.encryptionLine(event, true, true)!!.contains("receipt_elapsed_ms=unknown"))
        val wrongTypes = SonySecurityDiagnostics.captureEncryption(0, "2", false, 0, 16L, "2")
        assertEquals(SonySecurityDiagnostics.EncryptionObservation(0, null, null, null, null, null), wrongTypes)
    }

    @Test fun unknownFutureAlgorithmRemainsAnUninterpretedScalar() {
        val event = SonySecurityDiagnostics.captureEncryption(60, 2, 0, true, 16, 3)
        assertEquals(3, event.algorithm)
        assertTrue(SonySecurityDiagnostics.encryptionLine(event, true, true)!!.contains("algorithm=3"))
    }

    @Test fun arbitraryExtrasAreNeverRetainedOrStringified() {
        val secret = "SYNTHETIC-IDENTITY-DO-NOT-LOG"
        val hostile = object {
            override fun toString(): String = error("Diagnostic formatter stringified an arbitrary extra")
        }
        for (value in listOf(secret, byteArrayOf(1, 2, 3, 4), mapOf("secret" to secret), hostile)) {
            val bond = SonySecurityDiagnostics.captureBond(70, value, value)
            val encryption = SonySecurityDiagnostics.captureEncryption(71, value, value, value, value, value)
            val lines = listOf(SonySecurityDiagnostics.bondLine(bond, true, true)!!,
                SonySecurityDiagnostics.encryptionLine(encryption, true, true)!!)
            assertNull(bond.previous); assertNull(bond.current)
            assertNull(encryption.transport); assertNull(encryption.status); assertNull(encryption.enabled)
            assertNull(encryption.keySize); assertNull(encryption.algorithm)
            for (line in lines) assertFalse(line.contains(secret))
        }
    }

    @Test fun outputContainsOnlyTheFixedMetadataGrammar() {
        val event = SonySecurityDiagnostics.captureEncryption(80, 2, 255, false, 7, 255)
        val line = SonySecurityDiagnostics.encryptionLine(event, true, true)!!
        assertTrue(Regex("Sony encryption status=(?:unknown|[0-9]+) enabled=(?:unknown|true|false) key_size=(?:unknown|[0-9]+) transport=(?:unknown|[0-9]+) algorithm=(?:unknown|[0-9]+) receipt_elapsed_ms=(?:unknown|[0-9]+) source=broadcast").matches(line))
        assertFalse(line.contains(":"))
        assertFalse(line.contains("["))
    }

    @Test fun keyMissingReasonDistinguishesIncomingPairingAndFailedEncryption() {
        assertEquals("Sony key missing reason=le_incoming_pairing receipt_elapsed_ms=90 source=broadcast",
            SonySecurityDiagnostics.keyMissingLine(90, 4, true))
        assertEquals("Sony key missing reason=le_encrypt_failure receipt_elapsed_ms=91 source=broadcast",
            SonySecurityDiagnostics.keyMissingLine(91, 3, true))
        assertEquals("Sony key missing reason=unknown receipt_elapsed_ms=unknown source=broadcast",
            SonySecurityDiagnostics.keyMissingLine(-1, "4", true))
        assertNull(SonySecurityDiagnostics.keyMissingLine(92, 4, false))
    }

    @Test fun pairingContextIsScalarOnlyAndDoesNotImplyBondOrConsent() {
        for (context in 0..2) {
            val event=SonySecurityDiagnostics.capturePairing(100,3,context)
            assertEquals(context,event.pairingContext)
            assertEquals("Sony pairing request variant=3 pairing_context=$context receipt_elapsed_ms=100 source=broadcast",
                SonySecurityDiagnostics.pairingLine(event,true))
            assertNull(SonySecurityDiagnostics.pairingLine(event,false))
        }
    }

    @Test fun missingInvalidOrHostilePairingExtrasRemainUnknownWithoutStringification() {
        val hostile=object { override fun toString(): String=error("Must not stringify pairing extra") }
        for (value in listOf(null,-1,256,"2",2L,hostile)) {
            val event=SonySecurityDiagnostics.capturePairing(-1,value,value)
            assertNull(event.receiptElapsedMs);assertNull(event.variant);assertNull(event.pairingContext)
            assertEquals("Sony pairing request variant=unknown pairing_context=unknown receipt_elapsed_ms=unknown source=broadcast",
                SonySecurityDiagnostics.pairingLine(event,true))
        }
    }
}
