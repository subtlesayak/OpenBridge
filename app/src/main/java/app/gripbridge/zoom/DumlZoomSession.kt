package app.gripbridge.zoom

import app.gripbridge.gallery.protocol.DumlFrame
import app.gripbridge.gallery.protocol.GalleryCommands
import app.gripbridge.gallery.protocol.GalleryIdentity

/** Experimental Action 6 live-control session. No Wi-Fi, playback, capture or automatic zoom.
 * Native Mimo generic 02/34 builder; 02/81 DigitalZoomFactor readback at LE16 offset 0x59.
 * Model/range allowlisting is a conservative experiment limit, not advertised hardware support. */
class DumlZoomSession(
    private val modelId: Int,
    private val identity: GalleryIdentity,
    private val now: () -> Long,
    private val send: (DumlFrame, (Boolean) -> Unit) -> Boolean,
    private val changed: () -> Unit = {},
) : DumlBleProtocol {
    enum class Phase { NEW, PAIRING, CAMERA_APPROVAL, WAITING_STATUS, READY, WRITING, CONFIRMING, FAILED, CLOSED }
    var phase = Phase.NEW; private set
    var result = "Start a zoom test while the camera is awake and idle"; private set
    private var sequence = 0x6000
    private var due = 0L
    private var deadline = 0L
    private var attempts = 0
    private var authorized = false
    private var nextPing = Long.MAX_VALUE
    private var pairing = false
    private val pairs = mutableSetOf<Int>()
    private val writtenPairs = mutableSetOf<Int>()
    private var pendingApproval: Int? = null
    private var revision = 0L
    private var stateAt: Long? = null
    private var captureAt: Long? = null
    private var idleVideo = false
    private var zoom: Int? = null
    private data class Pending(val seq: Int, val target: Int, val deadline: Long,
        var written: Boolean = false, var ack: Boolean = false, var observed: Boolean = false,
        var barrier: Long = Long.MAX_VALUE)
    private var pending: Pending? = null
    private fun fresh(at: Long?) = at != null && now() - at in 0..3000
    private val live get() = phase !in setOf(Phase.NEW, Phase.FAILED, Phase.CLOSED)
    val telemetryFresh get() = fresh(stateAt) && fresh(captureAt)
    val zoomHundredths get() = zoom.takeIf { authorized && telemetryFresh }
    val busy get() = pending != null
    val canZoom get() = authorized && live && telemetryFresh && idleVideo && zoom in 100..200 && !busy
    private fun next() = sequence.also { sequence = (sequence + 1) and 65535 }
    private fun update() { changed() }
    private fun fail(message: String) {
        if(phase in setOf(Phase.CLOSED, Phase.FAILED)) return
        authorized = false; pending = null; pairs.clear(); writtenPairs.clear(); pendingApproval = null
        zoom = null; stateAt = null; captureAt = null; nextPing = Long.MAX_VALUE
        phase = Phase.FAILED; result = message; update()
    }
    private fun write(frame: DumlFrame, complete: (Boolean) -> Unit = {}): Boolean {
        if(!live) return false
        val accepted = send(frame) { ok ->
            if(live) {
                if(!ok) fail("Camera write failed; close the test and reconnect") else complete(true)
            }
        }
        if(!accepted && live) fail("Camera write failed; close the test and reconnect")
        return accepted
    }
    override fun start() = start(false)
    /** Opt-in is required per session and is never restored from saved authorization. */
    fun start(experimentalEnabled: Boolean) {
        check(phase == Phase.NEW)
        if(!experimentalEnabled || modelId != 0xFF55) {
            fail("Zoom test requires explicit opt-in and an authorized Action 6"); return
        }
        phase = Phase.PAIRING; result = "Connecting for the zoom test"; deadline = now() + 8000
        due = Long.MAX_VALUE
        write(DumlFrame(2,0xF0,next(),0x40,0,0x2B,byteArrayOf(4,0))) {
            due = now() + 120
        }
        update()
    }
    private fun pair() {
        attempts++; pairing = true; due = now() + 2500
        val seq = next(); pairs.add(seq)
        val frame = GalleryCommands.pairing(identity,seq)
        write(frame) {
            writtenPairs.add(seq)
            if(pendingApproval == seq) authorize()
        }
    }
    private fun authorize() {
        if(!live || authorized) return
        if(now() >= deadline) { fail("Camera approval timed out; close the test and try again"); return }
        authorized = true; pairs.clear(); writtenPairs.clear(); pendingApproval = null
        // Evidence from before DUML authorization cannot enable a command.
        stateAt = null; captureAt = null; zoom = null; idleVideo = false
        phase = Phase.WAITING_STATUS; result = "Waiting for camera mode and zoom status"
        deadline = now() + 10000; nextPing = now() + 1000; update()
    }
    override fun tick() {
        if(!live) return
        val t = now()
        if(!authorized) {
            if(t >= deadline) { fail("Camera approval timed out; close the test and try again"); return }
            if(phase == Phase.PAIRING && t >= due && attempts < 3) pair()
            return
        }
        if(t >= nextPing) {
            nextPing = t + 1000
            write(DumlFrame(2,0xF0,next(),0x40,0,0x2B,byteArrayOf(1,1)))
            if(!live) return
        }
        val p = pending
        if(p != null && (t >= p.deadline || !telemetryFresh || !idleVideo)) {
            fail("Zoom outcome unknown; fresh idle video status was not confirmed"); return
        }
        if(phase == Phase.WAITING_STATUS && t >= deadline) {
            fail("Camera did not provide fresh mode and zoom status; return to camera controls"); return
        }
        if(p == null) {
            val ready = canZoom
            if(ready && phase != Phase.READY) {
                phase = Phase.READY; result = "Zoom test ready · video idle only · 1.0–2.0×"; update()
            } else if(!ready && phase == Phase.READY) {
                phase = Phase.WAITING_STATUS; deadline = t + 10000
                result = "Waiting for fresh idle video and zoom status"; update()
            }
        }
    }
    fun setZoomHundredths(target: Int): Boolean {
        if(!canZoom || target !in 100..200) return false
        if(target == zoom) { result = "Camera already reports %.2f×".format(target/100.0); update(); return false }
        val p = Pending(next(),target,now()+6000); pending = p
        phase = Phase.WRITING; result = "Sending zoom request; waiting for camera confirmation"; update()
        val accepted = write(DumlFrame(2,1,p.seq,0x40,2,0x34,payload(target))) {
            if(pending === p) {
                p.written = true; p.barrier = revision; p.observed = false
                phase = Phase.CONFIRMING; result = "Waiting for zoom response and new camera status"; update()
            }
        }
        return accepted
    }
    override fun accept(frame: DumlFrame) {
        if(!live || frame.receiver != 2) return
        if(!authorized && now() >= deadline) { fail("Camera approval timed out; close the test and try again"); return }
        val bytes = frame.payload
        if(frame.sender == 7 && frame.commandSet == 7 && frame.commandId == 0x45 &&
            frame.flags == 0xC0 && frame.sequence in pairs && !authorized) {
            if(bytes.size != 2 || bytes[0] != 0.toByte() || bytes[1].toInt() !in 1..2) {
                fail("Camera rejected zoom authorization"); return
            }
            if(bytes[1] == 1.toByte()) {
                if(frame.sequence in writtenPairs) authorize() else pendingApproval = frame.sequence
            } else {
                phase = Phase.CAMERA_APPROVAL; deadline = now()+60000
                result = "Approve the connection on the camera"; update()
            }
            return
        }
        if(frame.flags == 0x40 && frame.commandSet == 0 && frame.commandId == 0x81) {
            write(DumlFrame(2,frame.sender,frame.sequence,0xC0,0,0x81,GalleryCommands.deviceInfo())); return
        }
        if(frame.flags == 0x40 && frame.sender == 7 && frame.commandSet == 7 && frame.commandId == 0x46 &&
            (authorized || pairing && writtenPairs.isNotEmpty())) {
            if(!bytes.contentEquals(byteArrayOf(1))) { fail("Camera rejected zoom authorization"); return }
            write(DumlFrame(2,7,frame.sequence,0xC0,7,0x46,byteArrayOf(0))) { if(!authorized) authorize() }; return
        }
        if(!authorized || frame.sender != 1 || frame.commandSet != 2) return
        val p = pending
        if(p != null && now() >= p.deadline) { fail("Zoom outcome unknown; camera confirmation timed out"); return }
        if(frame.commandId == 0x34 && frame.flags == 0xC0 && p != null && frame.sequence == p.seq) {
            if(bytes.size != 1 || bytes[0] != 0.toByte()) { fail("Camera rejected zoom; return to camera controls"); return }
            p.ack = true; confirm(p); return
        }
        // Only plain, unsolicited camera pushes. Command ACKs and encrypted frames are not telemetry.
        if(frame.flags !in setOf(0,0x40)) return
        when(frame.commandId) {
            0x80 -> {
                if(bytes.size < 13) return
                val flags = (0..3).fold(0L) { v,i -> v or ((bytes[i].toLong() and 255) shl (i*8)) }
                idleVideo = (bytes[4].toInt() and 255) == 1 && flags and 0x40000000L == 0L && (flags ushr 6) and 3L == 0L
                stateAt = now()
                if(!idleVideo && pending != null) { fail("Camera left idle video mode; zoom outcome unknown"); return }
            }
            0x81 -> {
                if(bytes.size < 0x5B) return
                val value = (bytes[0x59].toInt() and 255) or ((bytes[0x5A].toInt() and 255) shl 8)
                // Zero, sentinels and unexpected model encodings fail closed.
                if(value !in 100..200) {
                    zoom = null; captureAt = null
                    if(pending != null) fail("Camera zoom status is outside this test's range; outcome unknown")
                    else {
                        // Start recovery once; repeated unsupported pushes cannot extend it.
                        if(phase != Phase.WAITING_STATUS) deadline = now() + 10000
                        phase = Phase.WAITING_STATUS; result = "Waiting for supported zoom status (1.0–2.0×)"; update()
                    }
                    return
                }
                zoom = value; captureAt = now(); revision++
                if(p != null && p.written && revision > p.barrier && value == p.target) p.observed = true
            }
            else -> return
        }
        if(frame.flags == 0x40) write(DumlFrame(2,1,frame.sequence,0xC0,2,frame.commandId,byteArrayOf(0)))
        if(!live) return
        if(p != null) confirm(p) else tick()
        update()
    }
    private fun confirm(p: Pending) {
        if(pending !== p || !p.written || !p.ack || !p.observed || zoom != p.target || !telemetryFresh || !idleVideo) return
        pending = null; phase = Phase.READY
        result = "Camera confirmed %.2f×".format(p.target/100.0); update()
    }
    override fun close() {
        authorized = false; pending = null; zoom = null; stateAt = null; captureAt = null
        pairs.clear(); writtenPairs.clear(); pendingApproval = null; nextPing = Long.MAX_VALUE
        phase = Phase.CLOSED
    }
    companion object {
        fun payload(hundredths: Int): ByteArray {
            require(hundredths in 100..200)
            return byteArrayOf(9,0,0,hundredths.toByte(),(hundredths ushr 8).toByte())
        }
    }
}
