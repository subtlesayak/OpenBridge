package app.gripbridge.core

/** One user-opened admission window; bonding recovery can never run on ordinary reconnects. */
class SonyPairingGate {
    enum class WindowState { CLOSED, OPEN, EXPIRED, CONSUMED }
    data class Decision(val admitted: Boolean, val requestTypedBond: Boolean, val pairingCandidateUntil: Long = 0L)
    private var until = 0L
    private var lastWindowState = WindowState.CLOSED
    private var candidate: SonyGattReceipts.Token? = null
    fun open(now: Long) { until = now+60000; lastWindowState = WindowState.OPEN }
    fun close() { until = 0; lastWindowState = WindowState.CLOSED; candidate = null }
    fun isOpen(now: Long) = until != 0L && now < until
    fun remainingSeconds(now: Long): Int = if (isOpen(now)) ((until-now+999)/1000).toInt().coerceIn(1,60) else 0
    /** Read-only setup status, not a bond or on-air advertising assertion. */
    fun windowState(now: Long) = if (until != 0L && !isOpen(now)) WindowState.EXPIRED else lastWindowState
    fun accept(known: Boolean, now: Long, recoveryEnabled: Boolean, typedApiSupported: Boolean,
        bondMissing: Boolean, sessionEncrypted: Boolean = false, receipt: SonyGattReceipts.Token? = null): Decision {
        val approvedWindow = isOpen(now)
        if ((!known || (bondMissing && !sessionEncrypted)) && !approvedWindow) return Decision(false,false)
        val pairingCandidateUntil = if (approvedWindow) until else 0L
        // One accepted peer consumes the window, including a previously approved remote.
        until = 0
        candidate = receipt.takeUnless { known }
        if (lastWindowState != WindowState.CLOSED) lastWindowState = WindowState.CONSUMED
        return Decision(true,approvedWindow && recoveryEnabled && typedApiSupported && bondMissing,pairingCandidateUntil)
    }

    internal fun discardCandidate(receipt: SonyGattReceipts.Token) {
        if (candidate === receipt) candidate = null
    }

    internal fun confirmCandidate(receipt: SonyGattReceipts.Token, bonded: () -> Boolean, save: (String) -> Unit): Boolean {
        if (candidate !== receipt || !bonded()) return false
        save(receipt.peer)
        candidate = null
        return true
    }
}
