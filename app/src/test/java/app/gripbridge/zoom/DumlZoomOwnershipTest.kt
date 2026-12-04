package app.gripbridge.zoom

import app.gripbridge.gallery.CameraSessionOwnership
import org.junit.Assert.*
import org.junit.Test

class DumlZoomOwnershipTest {
    private val idle=CameraSessionOwnership.Evidence(true,true,0,1,false)
    @Test fun zoomRequiresSameEntryEvidenceAndOwnsExclusiveLeaseUntilFreshBridgeRestore() {
        for(e in listOf(idle.copy(authorized=false),idle.copy(fresh=false),idle.copy(power=3),
            idle.copy(cameraState=3),idle.copy(commandPending=true))) {
            val o=CameraSessionOwnership()
            try { o.enterZoom(true,e);fail() } catch(_: IllegalStateException) {}
            assertTrue(o.bridgeActionsAllowed)
        }
        val o=CameraSessionOwnership();val lease=o.enterZoom(true,idle)
        assertEquals(CameraSessionOwnership.Owner.ZOOM_TRANSITION,o.owner);assertFalse(o.bridgeActionsAllowed)
        assertTrue(o.connected(lease));assertEquals(CameraSessionOwnership.Owner.ZOOM,o.owner)
        try { o.enter(true,idle);fail() } catch(_: IllegalStateException) {}
        assertTrue(o.exit(lease));assertFalse(o.bridgeActionsAllowed)
        assertFalse(o.restored(lease,idle.copy(fresh=false)))
        assertTrue(o.restored(lease,idle));assertTrue(o.bridgeActionsAllowed)
    }
    @Test fun galleryAndRestoreRejectZoomTakeoverAndOldCallbacksCannotRestoreNewLease() {
        val o=CameraSessionOwnership();val gallery=o.enter(true,idle)
        try { o.enterZoom(true,idle);fail() } catch(_: IllegalStateException) {}
        o.exit(gallery)
        try { o.enterZoom(true,idle);fail() } catch(_: IllegalStateException) {}
        o.stop();val zoom=o.enterZoom(true,idle)
        assertFalse(o.restored(gallery,idle));assertFalse(o.exit(gallery));assertTrue(o.isCurrent(zoom))
        o.stop();assertFalse(o.connected(zoom));assertFalse(o.exit(zoom));assertTrue(o.bridgeActionsAllowed)
    }
}
