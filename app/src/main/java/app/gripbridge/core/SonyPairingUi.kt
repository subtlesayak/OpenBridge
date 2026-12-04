package app.gripbridge.core

/** Pure presentation of the service's window. Rendering cannot extend or consume admission. */
object SonyPairingUi {
    data class State(val status: String, val guidance: String, val countdown: String)

    fun render(active: Boolean, connected: Boolean, bondState: Int, actionsArmed: Boolean,
               window: SonyPairingGate.WindowState, remainingSeconds: Int,
               connectionDetail: String = "Remote disconnected", savedPeerMissingBond: Boolean = false,
               inputReceived: Boolean = false): State {
        val needsPairing = active && !connected && bondState == 10 && savedPeerMissingBond
        val open = active && window == SonyPairingGate.WindowState.OPEN
        val timing = if(remainingSeconds in 1..30) "Remote pairing window closes in 30 seconds or less" else "Remote pairing window open for 60 seconds"
        val actions = if(actionsArmed) "Remote actions enabled." else "Remote actions paused."
        val guidance = when {
            !active -> "Start the bridge before pairing."
            connected && inputReceived && actionsArmed -> "OpenBridge received input on this connection."
            connected && bondState == 12 && actionsArmed -> "Android reports paired. In Settings, use Test a button to check that presses reach OpenBridge."
            connected && bondState != 12 -> "Remote connected · bond unconfirmed. $actions\nConfirm Android's Pair prompt if shown."
            open -> "$timing. $actions\nWith LOCK off, use the pairing buttons for your model. RMT-VP2 owners can hold MOVIE + C1 for 3 seconds. Confirm Android's Pair prompt if shown."
            connected -> "Android reports paired. Release both buttons. OpenBridge is enabling remote actions."
            bondState == 12 && !actionsArmed -> "Android reports paired. OpenBridge is enabling remote actions."
            bondState == 12 -> "Android reports paired. Take the grip out of LOCK. Press a button on the remote to reconnect. $actions\nIf the press is missed, select Refresh grip connection, wait for advertising, and press once."
            window == SonyPairingGate.WindowState.EXPIRED -> "Pairing window expired. $actions\nSelect Pair remote to try again."
            needsPairing -> "Android no longer has the saved grip pairing. Select Pair remote to use the grip with this phone. Pairing here may replace its pairing with a Sony camera."
            actionsArmed -> "Use Pair remote for setup. Use a single button press for ordinary reconnect."
            else -> "Pairing window closed · remote actions paused.\nSelect Pair remote to try again."
        }
        val status = when {
            !active -> "Bridge stopped"
            connected && inputReceived -> "Connected · grip input received"
            connected && bondState == 12 -> "Connected · waiting for grip input"
            connected -> "Connected · bond unconfirmed"
            needsPairing && !open -> "Saved pairing unavailable"
            else -> connectionDetail
        }
        return State(status,guidance,if(open) "${remainingSeconds.coerceIn(1,60)} seconds remaining" else "")
    }
}
