package app.gripbridge.core

import app.gripbridge.interop.RoutineConnectionId
import app.gripbridge.interop.RoutineRunner
import app.gripbridge.interop.RoutineStartSignal

internal enum class RoutineCameraLink(val connection: RoutineConnectionId) {
    PRIMARY(RoutineConnectionId("dji.primary")),
    SECONDARY(RoutineConnectionId("dji.secondary")),
    SONY_WIFI(RoutineConnectionId("sony.wifi")),
    X4_WIFI(RoutineConnectionId("insta360.wifi")),
}

/** Translates confirmed recording status into a scheduled routine's start signal. */
internal class RecordingRoutineStart(
    val link: RoutineCameraLink,
    private val target: Recording,
    private var previous: Recording,
) : RoutineStartSignal {
    init { require(target != Recording.UNKNOWN && previous != Recording.UNKNOWN) }

    override var readyAtMs: Long? = null
        private set
    override var missedReason: String? = null
        private set
    override val timeoutMessage = "No matching camera change within 15 minutes."
    override val lateMessage = "The phone was unavailable when recording changed."

    fun observe(state: Recording, now: Long): Boolean {
        if (missedReason != null) return false
        val waiting = readyAtMs == null
        if (state == Recording.UNKNOWN) {
            missedReason = "The camera stopped reporting a confirmed recording state."
        } else if (!waiting && state != target) {
            missedReason = "The camera changed recording state again."
        } else if (waiting && state != previous && state == target) {
            readyAtMs = now
        }
        previous = state
        return waiting && readyAtMs != null
    }
}

internal fun RoutineRunner.observeRecording(link: RoutineCameraLink, read: () -> Recording): Boolean {
    val signal = armedSignal as? RecordingRoutineStart ?: return false
    if (signal.link != link) return false
    return observeSignal(signal) { now -> signal.observe(read(), now) }
}
