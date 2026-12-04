package app.gripbridge.core

/** Let pairing input settle, including when the grip drops the link after bonding. */
internal class SonyPairingCompletion {
    var bondConfirmed = false
        private set
    private var quietSince: Long? = null

    fun begin() {
        bondConfirmed = false
        resetQuietPeriod()
    }

    fun confirmBond() { bondConfirmed = true }

    fun resetQuietPeriod() { quietSince = null }

    fun ready(linkReady: Boolean, disconnectedWithSavedBond: Boolean, nowMs: Long): Boolean {
        if (!linkReady && !(bondConfirmed && disconnectedWithSavedBond)) {
            resetQuietPeriod()
            return false
        }
        val since = quietSince ?: nowMs.also { quietSince = it }
        return nowMs - since >= 1_000
    }
}
