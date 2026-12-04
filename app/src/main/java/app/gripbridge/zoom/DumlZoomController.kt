package app.gripbridge.zoom

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.gripbridge.BridgeService
import app.gripbridge.core.DjiSession
import app.gripbridge.gallery.CameraSessionOwnership
import app.gripbridge.gallery.ble.GalleryBleClient
import app.gripbridge.gallery.ble.GalleryBleRelease
import app.gripbridge.gallery.protocol.*

/** Explicit, short-lived, BLE-only zoom experiment. The bridge is restored on exit;
 * record/mode/sleep never switch transports and no remote input is replayed. */
class DumlZoomController(private val service: BridgeService) {
    data class State(val active: Boolean=false,val closing: Boolean=false,val ready: Boolean=false,
        val zoomHundredths: Int?=null,val message: String="Experimental zoom has not been tested on this camera")
    private val main=Handler(Looper.getMainLooper())
    private class Attempt(val device: BluetoothDevice,val model: Int,val lease: CameraSessionOwnership.Lease) {
        var session: DumlZoomSession?=null
        var release: GalleryBleRelease?=null
        var handoffPending=true
        var closing=false
        var message="Releasing the camera connection for the zoom test"
    }
    private var current: Attempt?=null
    private var lastMessage="Experimental zoom has not been tested on this camera"
    val state: State get() {
        val a=current ?: return State(message=lastMessage)
        val s=a.session
        return State(true,a.closing,!a.closing && s?.canZoom==true,s?.zoomHundredths,
            if(a.closing || s==null) a.message else s.result)
    }
    private fun serial()=check(Looper.myLooper()==Looper.getMainLooper())
    private fun owns()=current?.let { !it.closing && service.cameraOwnership.isCurrent(it.lease) &&
        service.cameraOwnership.owner in setOf(CameraSessionOwnership.Owner.ZOOM_TRANSITION,CameraSessionOwnership.Owner.ZOOM) }==true
    private val ble=GalleryBleClient(service,::owns,object: GalleryBleClient.Listener {
        override fun setupChanged(setup: GalleryBleClient.Setup) {
            current?.message="Connecting for the zoom test; camera approval may be required"
            service.log("Zoom BLE setup=${setup.name}")
        }
        override fun protocolChanged(phase: GalleryBleHandshake.Phase) = Unit
        override fun credentialsReady(credentials: CameraWifiCredentials,identity: GalleryIdentity) {
            // A zoom connection must never run the gallery/Wi-Fi protocol.
            finish("Zoom connection stopped; return to camera controls")
        }
        override fun failed(failure: GalleryBleClient.Failure,protocol: GalleryBleHandshake.Failure?) {
            service.log("Zoom BLE failed=${failure.name}; no zoom replay")
            finish("Camera connection lost; zoom outcome unknown")
        }
    }, { identity,send ->
        val a=checkNotNull(current)
        val session=DumlZoomSession(a.model,identity,SystemClock::elapsedRealtime,send) {
            if(current===a && a.session?.phase==DumlZoomSession.Phase.FAILED) {
                main.post { if(current===a && !a.closing) finish(a.session?.result ?: "Zoom test failed") }
            }
        }
        a.session=session
        check(service.cameraOwnership.connected(a.lease))
        object: DumlBleProtocol {
            override fun start()=session.start(true)
            override fun tick()=session.tick()
            override fun accept(frame: DumlFrame)=session.accept(frame)
            override fun close()=session.close()
        }
    })
    fun start() {
        serial();check(current==null) { "Close the current zoom test first" }
        check(service.active && service.bluetoothEnabled && service.hasPermissions()) { "Start the bridge and allow Bluetooth access first" }
        val session=service.dji.session
        check(session.auth==DjiSession.Auth.AUTHORIZED && session.profile?.id==0xFF55 &&
            session.hasFreshStatus && session.camera?.mode==1 && !session.busy && !session.firmwareBusy && !service.dji.waking) {
            "Connect an Action 6 in idle video mode before starting the zoom test"
        }
        val saved=checkNotNull(service.dji.savedCamera) { "Choose and authorize a camera first" }
        val device=service.getSystemService(BluetoothManager::class.java).adapter.getRemoteDevice(saved.address)
        val release=GalleryBleRelease(service,device) { service.log(it.replace("Gallery BLE","Zoom BLE")) }
        release.watch()
        val lease=try { service.acquireZoom() } catch(e: Exception) { release.close();throw e }
        val a=Attempt(device,0xFF55,lease);current=a;a.release=release
        release.await({
            if(current===a) {
                release.close();a.release=null;a.handoffPending=false
                if(a.closing) restoredConnection(a) else ble.connect(device)
            }
        }, {
            if(current===a) {
                release.close();a.release=null;a.handoffPending=false
                a.closing=true;a.message="Camera handoff timed out; returning to controls";restoredConnection(a)
            }
        })
    }
    fun step(delta: Int) {
        serial();require(delta in setOf(-10,10))
        val a=current ?: return
        if(!owns()) return
        val session=a.session ?: return
        val zoom=session.zoomHundredths ?: return
        session.setZoomHundredths((zoom+delta).coerceIn(100,200))
    }
    fun resetZoom() {
        serial();if(owns()) current?.session?.setZoomHundredths(100)
    }
    fun finish(message: String?=null) {
        serial();val a=current ?: return
        if(a.closing) return
        a.message=message ?: a.session?.result ?: "Zoom test cancelled"
        a.closing=true;a.session?.close()
        // Cancellation during the R-SDK release still waits on that original barrier.
        if(a.handoffPending) return
        if(!ble.active) { restoredConnection(a);return }
        val release=GalleryBleRelease(service,a.device) { service.log(it.replace("Gallery BLE","Zoom BLE")) }
        a.release=release
        try {
            release.watch();ble.close()
            release.await({ if(current===a) restoredConnection(a) },{ if(current===a) restoredConnection(a) })
        } catch(_: RuntimeException) {
            release.close();ble.close();restoredConnection(a)
        }
    }
    private fun restoredConnection(a: Attempt) {
        if(current!==a) return
        a.session?.close();a.release?.close();a.release=null
        ble.close();lastMessage=a.message;current=null
        service.releaseZoom(a.lease)
    }
    /** Explicit bridge stop invalidates callbacks and never reconnects. */
    fun stop() {
        serial();val a=current;current=null
        a?.session?.close();a?.release?.close();ble.close()
        lastMessage="Zoom test stopped"
    }
}
