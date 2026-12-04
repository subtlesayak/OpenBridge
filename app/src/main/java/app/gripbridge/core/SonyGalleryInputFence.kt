package app.gripbridge.core

/** A gallery handoff drops actions, not just pending commands. Keys observed down
 * before/during the pause must be released before they can act after restoration. */
class SonyGalleryInputFence {
    private val decoder=SonyCommandDecoder(debounceMs=0)
    private val releaseRequired=mutableSetOf<SonyKey>()
    private var paused=false
    private var resumedAtNanos = Long.MIN_VALUE
    fun beginPause(heldKeys: Set<SonyKey>) {
        releaseRequired.addAll(heldKeys);decoder.reset();paused=true
    }
    fun observePaused(packet: ByteArray,now: Long) {
        if(!paused) return
        val event=decoder.decode(packet,now) ?: return
        observeDiscarded(event)
    }
    fun finishPause() { decoder.reset();paused=false }
    fun cutOver(heldKeys: Set<SonyKey>, nowNanos: Long) {
        releaseRequired.addAll(heldKeys)
        resumedAtNanos = nowNanos
    }
    private fun observeDiscarded(event: SonyEvent) {
        if (event.edge == Edge.RELEASE) releaseRequired.remove(event.key) else releaseRequired.add(event.key)
    }
    fun allow(event: SonyEvent, receivedAtNanos: Long = Long.MAX_VALUE): Boolean {
        if(paused) return false
        if (receivedAtNanos <= resumedAtNanos) {
            observeDiscarded(event)
            return false
        }
        if(event.key !in releaseRequired) return true
        if(event.edge==Edge.RELEASE) releaseRequired.remove(event.key)
        return false
    }
    fun reset() { decoder.reset();releaseRequired.clear();paused=false;resumedAtNanos=Long.MIN_VALUE }
}
