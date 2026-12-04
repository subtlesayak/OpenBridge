package app.gripbridge.core

/** Coordinates explicit foreground-Activity requests and separately delivered service starts. */
object BridgeStartup {
    const val EXTRA_ACTIVATION_ORIGIN = "app.gripbridge.extra.ACTIVATION_ORIGIN"
    enum class ActivityEvent { USER_ACTIVATION, FOREGROUND, VIEW_STATE_RESTORED, NEW_INTENT, SETTING_CHANGE, PERMISSION_RESULT, BLUETOOTH_RESULT }
    enum class ClaimedOrigin { UI_USER_ACTIVATION, NOTIFICATION_ACTION, QUICK_SETTINGS_TILE, UNKNOWN }
    enum class CommandAction { START, STOP, NONE, OTHER }
    data class ServiceReceipt(val action: CommandAction, val claimedOrigin: ClaimedOrigin,
        val startId: Int, val flags: Int, val redelivery: Boolean, val retry: Boolean, val activeBefore: Boolean) {
        fun line() = "Bridge service command action=$action claimed_origin=$claimedOrigin sender=unverified start_id=$startId flags=$flags redelivery=$redelivery retry=$retry active_before=$activeBefore"
    }
    fun commandAction(action: String?) = when(action) { "START" -> CommandAction.START; "STOP" -> CommandAction.STOP; null -> CommandAction.NONE; else -> CommandAction.OTHER }
    fun captureServiceReceipt(action: String?, claimedOrigin: Any?, startId: Int, flags: Int, active: Boolean) =
        ServiceReceipt(commandAction(action),when(claimedOrigin as? String) {
            "UI_USER_ACTIVATION" -> ClaimedOrigin.UI_USER_ACTIVATION
            "NOTIFICATION_ACTION" -> ClaimedOrigin.NOTIFICATION_ACTION
            "QUICK_SETTINGS_TILE" -> ClaimedOrigin.QUICK_SETTINGS_TILE
            else -> ClaimedOrigin.UNKNOWN
        },startId,flags,flags and 1 != 0,flags and 2 != 0,active)

    /**
     * [startService] must request an ordinary service from the visible Activity.
     * Permission/radio prompts finish this request; their results never replay it.
     */
    fun requestFromActivity(
        hasPermissions: () -> Boolean,
        bluetoothEnabled: () -> Boolean,
        requestPermissions: () -> Unit,
        requestBluetooth: () -> Unit,
        startService: () -> Unit,
        failed: (Exception) -> Unit,
        event: ActivityEvent = ActivityEvent.USER_ACTIVATION,
        activityResumed: Boolean = true,
    ) {
        if (event != ActivityEvent.USER_ACTIVATION || !activityResumed) return
        try {
            if (!hasPermissions()) {
                requestPermissions()
                return
            }
            if (!bluetoothEnabled()) {
                requestBluetooth()
                return
            }
            startService()
        } catch (error: Exception) {
            failed(error)
        }
    }

    /** Recheck at delivery time; promote a valid start before any Bluetooth startup work. */
    fun startService(
        active: Boolean,
        hasPermissions: () -> Boolean,
        bluetoothEnabled: () -> Boolean,
        promoteForeground: () -> Unit,
        startBluetooth: () -> Unit,
        failed: (Exception) -> Unit,
    ) {
        if (active) return
        try {
            check(hasPermissions()) { "Grant all Nearby devices permissions" }
            check(bluetoothEnabled()) { "Enable Bluetooth, then Start Bridge" }
            promoteForeground()
            startBluetooth()
        } catch (error: Exception) {
            failed(error)
        }
    }
}
