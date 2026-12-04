package app.gripbridge.gallery

import app.gripbridge.core.*
import org.junit.Assert.*
import org.junit.Test

class CameraSessionOwnershipTest {
    private fun idle() = CameraSessionOwnership.Evidence(true,true,0,1,false)
    @Test fun companionHandoffAdmitsOnlyFreshIdleLinkedCameraOrNoLink() {
        val owner = CameraSessionOwnership()
        fun blocked(evidence: CameraSessionOwnership.Evidence = idle(), linked: Boolean = true,
            waking: Boolean = false, routine: Boolean = false, sonyWifiActive: Boolean = false) =
            owner.companionHandoffBlock(linked, evidence, waking, routine, sonyWifiActive)
        assertNull(blocked())
        assertNull(blocked(idle().copy(authorized = false), linked = false))
        assertNotNull(blocked(waking = true, linked = false))
        for (linked in listOf(false, true)) {
            assertTrue(blocked(linked = linked, sonyWifiActive = true)!!.contains("Disconnect Sony camera"))
        }
        assertNotNull(blocked(idle().copy(fresh = false)))
        assertNotNull(blocked(idle().copy(authorized = false)))
        assertNotNull(blocked(idle().copy(commandPending = true)))
        assertNotNull(blocked(routine = true))
        assertTrue(blocked(idle().copy(cameraState = 3))!!.contains("Stop recording"))
        assertNotNull(blocked(idle().copy(cameraState = 5)))
        owner.enter(true, idle())
        assertNotNull(blocked(linked = false))
    }

    @Test fun entryNeedsFreshAuthorizedAwakeIdleAndNoOutstandingCommand() {
        val invalid=listOf(idle().copy(authorized=false),idle().copy(fresh=false),idle().copy(power=3),
            idle().copy(cameraState=null),idle().copy(cameraState=3),idle().copy(cameraState=5),idle().copy(commandPending=true))
        for(evidence in invalid) {
            val o=CameraSessionOwnership()
            try { o.enter(true,evidence);fail("Unsafe entry admitted") } catch(_:IllegalStateException) {}
            assertTrue(o.bridgeActionsAllowed)
        }
    }
    @Test fun transitionAndGallerySuspendActionsUntilFreshRestoration() {
        val o=CameraSessionOwnership();val lease=o.enter(true,idle())
        assertEquals(CameraSessionOwnership.Owner.GALLERY_TRANSITION,o.owner);assertFalse(o.bridgeActionsAllowed)
        assertTrue(o.connected(lease));assertFalse(o.bridgeActionsAllowed)
        assertTrue(o.exit(lease));assertEquals(CameraSessionOwnership.Owner.RESTORING_BRIDGE,o.owner)
        assertFalse(o.restored(lease,idle().copy(fresh=false)))
        assertFalse(o.restored(lease,idle().copy(authorized=false)))
        assertTrue(o.restored(lease,idle()));assertTrue(o.bridgeActionsAllowed)
    }
    @Test fun repeatedExitCannotRestartRestorationOrClearItsFailure() {
        val o=CameraSessionOwnership();val lease=o.enter(true,idle());assertTrue(o.exit(lease))
        o.restorationFailed(lease,"Reconnect camera")
        assertFalse(o.exit(lease));assertEquals("Reconnect camera",o.failure)
        assertEquals(CameraSessionOwnership.Owner.RESTORING_BRIDGE,o.owner)
    }
    @Test fun previouslyStoppedBridgeIsNeverAutomaticallyStartedOnExit() {
        val o=CameraSessionOwnership();val lease=o.enter(false,idle());assertFalse(o.exit(lease))
        assertTrue(o.bridgeActionsAllowed);assertFalse(o.isCurrent(lease))
    }
    @Test fun explicitStopInvalidatesConnectionAndRestorationCallbacks() {
        for(restore in listOf(false,true)) {
            val o=CameraSessionOwnership();val lease=o.enter(true,idle())
            if(restore)o.exit(lease)
            o.stop();assertFalse(o.connected(lease));assertFalse(o.exit(lease));assertFalse(o.restored(lease,idle()))
            assertFalse(o.isCurrent(lease));assertTrue(o.bridgeActionsAllowed)
        }
    }
    @Test fun oldLeaseCannotMutateNewGalleryAttempt() {
        val o=CameraSessionOwnership();val old=o.enter(false,idle());o.exit(old)
        val current=o.enter(true,idle());assertFalse(o.connected(old));assertFalse(o.exit(old))
        assertTrue(o.isCurrent(current));assertEquals(CameraSessionOwnership.Owner.GALLERY_TRANSITION,o.owner)
    }
    @Test fun restoreFailureKeepsActionsBlockedUntilAnExplicitSuccessfulReconnect() {
        val o=CameraSessionOwnership();val lease=o.enter(true,idle());o.exit(lease)
        assertTrue(o.restorationFailed(lease,"Reconnect camera"));assertFalse(o.bridgeActionsAllowed)
        assertEquals("Reconnect camera",o.failure)
        assertTrue(o.restored(lease,idle().copy(cameraState=3)));assertNull(o.failure)
    }
    @Test fun playbackOrPrerecordStateCannotPrematurelyRestoreBridgeActions() {
        val o=CameraSessionOwnership();val lease=o.enter(true,idle());o.exit(lease)
        for(state in listOf(2,5)) {
            assertFalse(o.restored(lease,idle().copy(cameraState=state)));assertFalse(o.bridgeActionsAllowed)
        }
        assertTrue(o.restored(lease,idle().copy(cameraState=1)))
    }
    @Test fun doubleEntryIsRejectedWithoutChangingOwnership() {
        val o=CameraSessionOwnership();val first=o.enter(true,idle())
        try{o.enter(false,idle());fail("Double entry") } catch(_:IllegalStateException) {}
        assertTrue(o.isCurrent(first))
    }
    @Test fun actualCoordinatorDropsInputsDuringGalleryWithoutReplayingThemOnExit() {
        var time=100L;val sent=mutableListOf<DjiProtocol.Frame>()
        val session=DjiSession(1,ByteArray(6),{time},{bytes,done->sent+=DjiProtocol.decode(bytes)!!;done(true)},{},{})
        session.begin(true,1234);session.receive(DjiProtocol.Frame(2,7,0,0x19,DjiProtocol.connection(0xFF55,ByteArray(6),2,0)))
        val status=ByteArray(38);status[0]=1;status[1]=1
        session.receive(DjiProtocol.Frame(0,8,0x1D,2,status))
        val o=CameraSessionOwnership();val coordinator=BridgeCoordinator(session,{}) {o.bridgeActionsAllowed}
        coordinator.extendedControls=true
        val lease=o.enter(true,idle());val count=sent.size
        coordinator.accept(SonyEvent(SonyKey.MOVIE,Edge.PRESS))
        coordinator.accept(SonyEvent(SonyKey.C1,Edge.PRESS))
        coordinator.accept(SonyEvent(SonyKey.SHUTTER_FULL,Edge.PRESS))
        assertEquals(count,sent.size)
        o.exit(lease);assertTrue(o.restored(lease,idle()))
        coordinator.accept(SonyEvent(SonyKey.MOVIE,Edge.RELEASE));assertEquals(count,sent.size)
        coordinator.accept(SonyEvent(SonyKey.MOVIE,Edge.PRESS));assertEquals(count+1,sent.size)
    }
}
