package app.gripbridge.core

/** Command eligibility for one approved LE connection. No packet or button is retained here. */
class SonyLinkSecurity {
    private var connectedAt: Long? = null
    private var encryptionConfirmedAt: Long? = null
    private var encryptionObservedAt: Long? = null
    private var bondWasConfirmed = false
    private var bondObservedAt: Long? = null
    var sessionEncrypted = false; private set
    var bondLostDuringSession = false; private set
    val connected get() = connectedAt != null

    fun connect(receiptElapsedMs: Long, @Suppress("UNUSED_PARAMETER") pairingCandidateUntil: Long, initialBondState: Int) {
        disconnect()
        connectedAt = receiptElapsedMs
        bondWasConfirmed = initialBondState == 12
    }

    fun disconnect() {
        connectedAt = null
        encryptionConfirmedAt = null
        encryptionObservedAt = null
        bondWasConfirmed = false
        bondObservedAt = null
        sessionEncrypted = false
        bondLostDuringSession = false
    }

    fun disconnectIfCurrent(receiptElapsedMs: Long): Boolean {
        if (!belongsToSession(receiptElapsedMs)) return false
        disconnect()
        return true
    }

    fun observeBond(event: SonySecurityDiagnostics.BondObservation) {
        if (!belongsToSession(event.receiptElapsedMs)) return
        if ((event.receiptElapsedMs ?: return) < (bondObservedAt ?: Long.MIN_VALUE)) return
        bondObservedAt = event.receiptElapsedMs
        if ((bondWasConfirmed || event.previous == 12) && (event.current == 10 || event.current == 11)) bondLostDuringSession = true
        if (event.current == 12) bondWasConfirmed = true
    }

    fun observeEncryption(event: SonySecurityDiagnostics.EncryptionObservation) {
        if (!belongsToSession(event.receiptElapsedMs) || event.transport != 2) return
        if ((event.receiptElapsedMs ?: return) < (encryptionObservedAt ?: Long.MIN_VALUE)) return
        encryptionObservedAt = event.receiptElapsedMs
        if (confirmsStrongLeEncryption(event)) {
            // LE AES-128 proves encryption for this live link, not MITM protection.
            if (!sessionEncrypted) encryptionConfirmedAt = event.receiptElapsedMs
            sessionEncrypted = true
        } else if (event.enabled == false || (event.status != null && event.status != 0) ||
            (event.status == 0 && event.enabled == true)) {
            // Explicit encryption loss revokes all writes until confirmed recovery.
            revokeEncryption()
        }
    }

    fun observeLeKeyMissing(receiptElapsedMs: Long) {
        if (!belongsToSession(receiptElapsedMs) || receiptElapsedMs < (encryptionObservedAt ?: Long.MIN_VALUE)) return
        encryptionObservedAt = receiptElapsedMs
        revokeEncryption()
    }

    private fun revokeEncryption() {
        sessionEncrypted = false
        encryptionConfirmedAt = null
        bondLostDuringSession = true
    }

    /** encryptedAttWrite may be supplied only for a write to an ENCRYPTED ATT attribute.
     * Android enforces that per write, including on API31–35 without encryption broadcasts.
     * A remembered bond or a pairing window alone never proves this connection secure. */
    fun acceptWrite(knownPeer: Boolean, currentPeer: Boolean, liveBondState: Int, now: Long, receiptElapsedMs: Long = now, encryptedAttWrite: Boolean = false): Boolean {
        if (!knownPeer || !currentPeer || liveBondState !in 10..12 || receiptElapsedMs>now || !belongsToSession(receiptElapsedMs)) return false
        if (sessionEncrypted) return receiptElapsedMs >= (encryptionConfirmedAt ?: Long.MAX_VALUE)
        return encryptedAttWrite && !bondLostDuringSession
    }

    private fun belongsToSession(receiptElapsedMs: Long?): Boolean {
        val start = connectedAt ?: return false
        return receiptElapsedMs != null && receiptElapsedMs >= start
    }
    companion object {
        fun confirmsStrongLeEncryption(event: SonySecurityDiagnostics.EncryptionObservation) =
            event.transport == 2 && event.status == 0 && event.enabled == true && event.keySize == 16 && event.algorithm == 2
    }

}
