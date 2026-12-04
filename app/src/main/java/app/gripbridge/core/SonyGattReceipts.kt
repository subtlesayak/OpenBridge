package app.gripbridge.core

/** Recovered from installed 0.7.10. Tokens have identity, never address-only equality. */
class SonyGattReceipts(private val admissionTtlMs: Long = 1500, private val maxPendingEvents: Int = 16) {
    class Token(val serverGeneration: Int, internal val peer: String, val connectedAtMs: Long)
    sealed interface SecurityEvent {
        val receiptElapsedMs: Long
        data class Encryption(val observation: SonySecurityDiagnostics.EncryptionObservation,
            override val receiptElapsedMs: Long) : SecurityEvent
        data class Bond(val observation: SonySecurityDiagnostics.BondObservation,
            override val receiptElapsedMs: Long) : SecurityEvent
        data class LeKeyMissing(override val receiptElapsedMs: Long) : SecurityEvent
    }
    data class Admission(val events: List<SecurityEvent>, val expired: Boolean, val overflowed: Boolean)
    private class Entry(val token: Token) {
        var active = true
        var admitted = false
        var overflowed = false
        val pending = ArrayDeque<SecurityEvent>()
    }
    private var generation: Int? = null
    private val peers = linkedMapOf<String,Entry>()
    @Synchronized fun start(serverGeneration: Int) { generation = serverGeneration; peers.clear() }
    @Synchronized fun stop() { generation = null; peers.clear() }
    @Synchronized fun connected(serverGeneration: Int, peer: String, receiptElapsedMs: Long): Token? {
        if (generation != serverGeneration || receiptElapsedMs < 0) return null
        val prior = peers[peer]
        if (prior?.active == true) return prior.token.takeIf { receiptElapsedMs >= it.connectedAtMs }
        if (prior == null && peers.size >= 8) return null
        return Token(serverGeneration,peer,receiptElapsedMs).also { peers[peer] = Entry(it) }
    }
    @Synchronized fun current(serverGeneration: Int, peer: String, receiptElapsedMs: Long): Token? =
        entry(serverGeneration,peer,receiptElapsedMs)?.token
    @Synchronized fun isCurrent(token: Token): Boolean = generation == token.serverGeneration &&
        peers[token.peer]?.let { it.active && it.token === token } == true
    @Synchronized fun isAdmitted(token: Token): Boolean =
        isCurrent(token) && peers[token.peer]?.admitted == true

    @Synchronized fun canResumeAdvertising(serverGeneration: Int): Boolean =
        generation == serverGeneration && peers.values.none { it.active }

    @Synchronized fun disconnected(serverGeneration: Int, peer: String, receiptElapsedMs: Long,
        awaitGattCallback: Boolean = false): Token? {
        if (generation != serverGeneration) return null
        val entry = peers[peer] ?: return null
        if (receiptElapsedMs < entry.token.connectedAtMs) return null
        entry.active = false; entry.pending.clear()
        if (!awaitGattCallback) peers.remove(peer)
        return entry.token
    }
    @Synchronized fun retireDisconnected(token: Token): Boolean {
        if (generation != token.serverGeneration) return false
        val entry = peers[token.peer] ?: return false
        if (entry.token !== token || entry.active) return false
        peers.remove(token.peer)
        return true
    }
    @Synchronized fun reject(token: Token) {
        if (generation != token.serverGeneration) return
        peers[token.peer]?.takeIf { it.token === token }?.let { it.active = false; it.pending.clear() }
    }
    @Synchronized fun encryption(serverGeneration: Int, peer: String,
        event: SonySecurityDiagnostics.EncryptionObservation): Token? {
        val time = event.receiptElapsedMs ?: return null
        val entry = entry(serverGeneration,peer,time) ?: return null
        if (event.transport != 2) return null
        record(entry,SecurityEvent.Encryption(event,time)); return entry.token
    }
    @Synchronized fun bond(serverGeneration: Int, peer: String,
        event: SonySecurityDiagnostics.BondObservation): Token? {
        val time = event.receiptElapsedMs ?: return null
        val entry = entry(serverGeneration,peer,time) ?: return null
        record(entry,SecurityEvent.Bond(event,time)); return entry.token
    }
    @Synchronized fun leKeyMissing(serverGeneration: Int, peer: String, receiptElapsedMs: Long): Token? {
        val entry = entry(serverGeneration, peer, receiptElapsedMs) ?: return null
        record(entry, SecurityEvent.LeKeyMissing(receiptElapsedMs))
        return entry.token
    }
    @Synchronized fun admit(token: Token, nowMs: Long): Admission? {
        if (!isCurrent(token)) return null
        val entry = peers[token.peer] ?: return null
        val expired = nowMs - token.connectedAtMs !in 0..admissionTtlMs
        val events = if (expired || entry.overflowed) emptyList() else entry.pending.sortedBy { it.receiptElapsedMs }
        entry.pending.clear(); entry.admitted = true
        return Admission(events,expired,entry.overflowed)
    }
    private fun entry(serverGeneration: Int, peer: String, receiptElapsedMs: Long): Entry? {
        if (generation != serverGeneration) return null
        return peers[peer]?.takeIf { it.active && receiptElapsedMs >= it.token.connectedAtMs }
    }
    private fun record(entry: Entry, event: SecurityEvent) {
        if (entry.admitted || entry.overflowed) return
        if (entry.pending.size < maxPendingEvents) entry.pending.addLast(event)
        else { entry.pending.clear(); entry.overflowed = true }
    }
}
