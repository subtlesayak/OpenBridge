package app.gripbridge.core

/** Immutable, scalar-only broadcast observations. These do not request Bluetooth security. */
object SonySecurityDiagnostics {
    data class BondObservation(
        val receiptElapsedMs: Long?,
        val previous: Int?,
        val current: Int?,
    ) {
        /** Display confirmation from this event only; unknown does not mean BOND_NONE. */
        val reportsBonded get() = current == 12
    }

    data class EncryptionObservation(
        val receiptElapsedMs: Long?,
        val transport: Int?,
        val status: Int?,
        val enabled: Boolean?,
        val keySize: Int?,
        val algorithm: Int?,
    )

    data class PairingObservation(
        val receiptElapsedMs: Long?,
        val variant: Int?,
        val pairingContext: Int?,
    )

    fun capturePairing(receiptElapsedMs: Long, variant: Any?, pairingContext: Any?) = PairingObservation(
        receiptElapsedMs.takeIf { it >= 0 }, integer(variant, 0..255), integer(pairingContext, 0..2),
    )

    fun isLeKeyMissing(reason: Any?): Boolean = integer(reason, 3..4) != null

    fun keyMissingLine(receiptElapsedMs: Long, reason: Any?, approvedPeer: Boolean): String? {
        if (!approvedPeer) return null
        val name = when (integer(reason, 0..4)) {
            1 -> "bredr_auth_failure"
            2 -> "bredr_incoming_pairing"
            3 -> "le_encrypt_failure"
            4 -> "le_incoming_pairing"
            else -> "unknown"
        }
        return "Sony key missing reason=$name receipt_elapsed_ms=${receiptElapsedMs.takeIf { it >= 0 }.known()} source=broadcast"
    }

    // Accept primitive extras only. Never retain or stringify an arbitrary extra object.
    fun captureBond(receiptElapsedMs: Long, previous: Any?, current: Any?) = BondObservation(
        receiptElapsedMs.takeIf { it >= 0 }, integer(previous, 10..12), integer(current, 10..12),
    )

    fun captureEncryption(
        receiptElapsedMs: Long,
        transport: Any?,
        status: Any?,
        enabled: Any?,
        keySize: Any?,
        algorithm: Any?,
    ) = EncryptionObservation(
        receiptElapsedMs.takeIf { it >= 0 }, integer(transport, 1..2), integer(status, 0..255),
        enabled as? Boolean, integer(keySize, 0..16), integer(algorithm, 0..255),
    )

    fun bondLine(observation: BondObservation, approvedPeer: Boolean, currentPeer: Boolean): String? {
        if (!approvedPeer || !currentPeer) return null
        return "Sony bond state=${observation.current.known()} previous=${observation.previous.known()} " +
            "receipt_elapsed_ms=${observation.receiptElapsedMs.known()} source=broadcast"
    }

    fun encryptionLine(observation: EncryptionObservation, approvedPeer: Boolean, currentPeer: Boolean): String? {
        if (!approvedPeer || !currentPeer) return null
        return "Sony encryption status=${observation.status.known()} enabled=${observation.enabled.known()} " +
            "key_size=${observation.keySize.known()} transport=${observation.transport.known()} " +
            "algorithm=${observation.algorithm.known()} receipt_elapsed_ms=${observation.receiptElapsedMs.known()} source=broadcast"
    }

    fun pairingLine(observation: PairingObservation, approvedPeer: Boolean): String? {
        if (!approvedPeer) return null
        return "Sony pairing request variant=${observation.variant.known()} pairing_context=${observation.pairingContext.known()} " +
            "receipt_elapsed_ms=${observation.receiptElapsedMs.known()} source=broadcast"
    }

    private fun integer(value: Any?, range: IntRange) = (value as? Int)?.takeIf { it in range }
    private fun Int?.known() = this?.toString() ?: "unknown"
    private fun Long?.known() = this?.toString() ?: "unknown"
    private fun Boolean?.known() = this?.toString() ?: "unknown"
}
