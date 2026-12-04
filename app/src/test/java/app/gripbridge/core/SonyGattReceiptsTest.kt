package app.gripbridge.core

import org.junit.Assert.*
import org.junit.Test

class SonyGattReceiptsTest {
    @Test fun keyLossCanOnlyFollowTheReceiptOfItsOwnConnection() {
        val receipts = SonyGattReceipts()
        receipts.start(1)
        assertNull(receipts.leKeyMissing(1, "grip", 99))
        val first = checkNotNull(receipts.connected(1, "grip", 100))
        receipts.encryption(1, "grip", encrypted(105))
        assertSame(first, receipts.leKeyMissing(1, "grip", 110))
        assertNull(receipts.leKeyMissing(1, "other", 111))
        assertEquals(listOf(105L, 110L), receipts.admit(first, 115)?.events?.map { it.receiptElapsedMs })

        receipts.disconnected(1, "grip", 116)
        val replacement = checkNotNull(receipts.connected(1, "grip", 120))
        assertNull(receipts.leKeyMissing(1, "grip", 110))
        assertTrue(checkNotNull(receipts.admit(replacement, 125)).events.isEmpty())
    }

    private fun encrypted(time: Long) = SonySecurityDiagnostics.captureEncryption(time,2,0,true,16,2)
    @Test fun preAdmissionMetadataBelongsOnlyToTheCurrentConnection() {
        val r=SonyGattReceipts();r.start(1)
        val token=r.connected(1,"peer",100)!!
        assertSame(token,r.encryption(1,"peer",encrypted(110)))
        val admission=r.admit(token,120)!!
        assertFalse(admission.expired);assertEquals(1,admission.events.size)
        r.disconnected(1,"peer",130)
        val next=r.connected(1,"peer",140)!!
        assertFalse(r.isCurrent(token));assertTrue(r.admit(next,150)!!.events.isEmpty())
    }
    @Test fun oldGenerationAndBeforeConnectionEventsCannotBeAdmitted() {
        val r=SonyGattReceipts();r.start(1);val token=r.connected(1,"peer",100)!!
        assertNull(r.encryption(1,"peer",encrypted(99)))
        r.start(2)
        assertNull(r.admit(token,110));assertNull(r.connected(1,"peer",120))
        assertNull(r.encryption(2,"peer",encrypted(130)))
    }
    @Test fun expiryAndOverflowDiscardPendingEvidence() {
        for(expire in listOf(false,true)) {
            val r=SonyGattReceipts(10,1);r.start(1);val token=r.connected(1,"peer",100)!!
            r.encryption(1,"peer",encrypted(101))
            if(!expire) r.encryption(1,"peer",encrypted(102))
            val result=r.admit(token,if(expire)111 else 103)!!
            assertTrue(result.events.isEmpty())
            assertEquals(expire,result.expired);assertEquals(!expire,result.overflowed)
        }
    }
    @Test fun disconnectRetainedForGattCallbackCannotAuthorizeWrites() {
        val r=SonyGattReceipts();r.start(1);val token=r.connected(1,"peer",100)!!
        assertSame(token,r.disconnected(1,"peer",110,true))
        assertFalse(r.isCurrent(token));assertNull(r.current(1,"peer",120))
        assertNull(r.encryption(1,"peer",encrypted(120)))
        assertSame(token,r.disconnected(1,"peer",130))
        assertNull(r.disconnected(1,"peer",140))
    }

    @Test fun queuedSubscriptionFromTheSamePeerCannotCrossReconnect() {
        val receipts = SonyGattReceipts()
        receipts.start(1)
        val first = checkNotNull(receipts.connected(1, "peer", 100))
        receipts.admit(first, 101)
        val queuedSubscription = checkNotNull(receipts.current(1, "peer", 105))
        assertTrue(receipts.isAdmitted(queuedSubscription))

        receipts.disconnected(1, "peer", 110)
        val replacement = checkNotNull(receipts.connected(1, "peer", 120))
        assertFalse(receipts.isAdmitted(queuedSubscription))
        assertFalse(receipts.isAdmitted(replacement))
        receipts.admit(replacement, 121)
        assertFalse(receipts.isAdmitted(queuedSubscription))
        assertTrue(receipts.isAdmitted(replacement))
    }

    @Test fun aclDisconnectWithoutGattCallbackCanBeRetired() {
        val receipts = SonyGattReceipts()
        receipts.start(1)
        val old = checkNotNull(receipts.connected(1, "grip", 100))
        assertFalse(receipts.retireDisconnected(old))
        assertSame(old, receipts.disconnected(1, "grip", 110, awaitGattCallback = true))
        assertTrue(receipts.retireDisconnected(old))
        assertTrue(receipts.canResumeAdvertising(1))
        assertNull(receipts.disconnected(1, "grip", 130))
    }

    @Test fun retiringOldAclDisconnectDoesNotRemoveAReplacementConnection() {
        val receipts = SonyGattReceipts()
        receipts.start(1)
        val old = checkNotNull(receipts.connected(1, "grip", 100))
        receipts.disconnected(1, "grip", 110, awaitGattCallback = true)
        val replacement = checkNotNull(receipts.connected(1, "grip", 120))
        assertFalse(receipts.retireDisconnected(old))
        assertFalse(receipts.canResumeAdvertising(1))
        assertSame(replacement, receipts.current(1, "grip", 130))
    }

    @Test fun rejectedDisconnectMakesAdvertisingEligibleUnlessAReplacementIsPending() {
        val receipts = SonyGattReceipts()
        receipts.start(1)
        val rejected = checkNotNull(receipts.connected(1, "unapproved", 100))
        assertFalse(receipts.canResumeAdvertising(1))
        receipts.reject(rejected)
        assertFalse(receipts.isAdmitted(rejected))
        assertSame(rejected, receipts.disconnected(1, "unapproved", 110))
        assertTrue(receipts.canResumeAdvertising(1))

        val pending = checkNotNull(receipts.connected(1, "grip", 120))
        assertFalse(receipts.canResumeAdvertising(1))
        receipts.admit(pending, 125)
        assertFalse(receipts.canResumeAdvertising(1))
        receipts.disconnected(1, "grip", 130)
        assertTrue(receipts.canResumeAdvertising(1))

        receipts.start(2)
        assertFalse(receipts.canResumeAdvertising(1))
        receipts.stop()
        assertFalse(receipts.canResumeAdvertising(2))
    }
}
