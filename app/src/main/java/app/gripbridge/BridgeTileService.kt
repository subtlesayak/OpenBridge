package app.gripbridge

import android.annotation.SuppressLint
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import app.gripbridge.core.BridgeStartup

/** Android binds this service only after the user adds the OpenGrip tile. */
class BridgeTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        BridgeControls.startListening(this)
    }

    override fun onStopListening() {
        BridgeControls.stopListening(this)
        super.onStopListening()
    }

    override fun onDestroy() {
        BridgeControls.stopListening(this)
        super.onDestroy()
    }

    internal fun renderState() {
        val tile = qsTile ?: return
        val (state, subtitle) = when (BridgeControls.state) {
            BridgeControls.State.ON -> Tile.STATE_ACTIVE to R.string.bridge_on
            BridgeControls.State.OFF -> Tile.STATE_INACTIVE to R.string.bridge_off
            BridgeControls.State.GALLERY_ONLY -> Tile.STATE_UNAVAILABLE to R.string.bridge_gallery_active
        }
        tile.state = state
        tile.subtitle = getString(subtitle)
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { toggleBridge() }
        else toggleBridge()
    }

    private fun toggleBridge() {
        when (BridgeControls.state) {
            BridgeControls.State.GALLERY_ONLY -> return
            BridgeControls.State.OFF -> {
                if (!BridgeControls.canStart(this) || !dispatch(BridgeControls.ACTION_START)) openSetup()
            }
            BridgeControls.State.ON -> {
                if (!dispatch(BridgeControls.ACTION_STOP)) openSetup()
            }
        }
    }

    private fun dispatch(action: String): Boolean = try {
        startService(BridgeControls.command(this, action, BridgeStartup.ClaimedOrigin.QUICK_SETTINGS_TILE)) != null
    } catch (_: IllegalStateException) {
        false
    } catch (_: SecurityException) {
        false
    }

    // The PendingIntent overload is only available starting with Android 14.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openSetup() {
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(BridgeControls.setupIntent(this))
        else startActivityAndCollapse(BridgeControls.setupActivityIntent(this))
    }
}
