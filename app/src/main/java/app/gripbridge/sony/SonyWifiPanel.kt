package app.gripbridge.sony

import android.Manifest
import app.gripbridge.BridgeService
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import app.gripbridge.gallery.net.CameraWifiAccess
import app.gripbridge.interop.WifiCameraSetupRequest
import app.gripbridge.net.LocalNetworkAccess
import app.gripbridge.ui.UiKit
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

internal class SonyWifiPanel(
    private val activity: AppCompatActivity,
    private val service: () -> BridgeService?,
    private val prepareSetup: () -> WifiCameraSetupRequest?,
) {
    private class PendingJoin(val credentials: SonyWifiQr, val request: WifiCameraSetupRequest)

    private lateinit var status: TextView
    private lateinit var diagnostics: TextView
    private lateinit var connect: Button
    private lateinit var refresh: Button
    private var pendingScan: WifiCameraSetupRequest? = null
    private var pendingJoin: PendingJoin? = null
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val join = pendingJoin.also { pendingJoin = null } ?: return@registerForActivityResult
        if (!join.request.isCurrent) return@registerForActivityResult
        val missing = CameraWifiAccess.missing(activity)
        if (missing.isEmpty()) joinCamera(join)
        else CameraWifiAccess.showDenied(activity, missing)
    }
    private val scanner = activity.registerForActivityResult(ScanContract()) { result ->
        val request = pendingScan.also { pendingScan = null } ?: return@registerForActivityResult
        if (!request.isCurrent) return@registerForActivityResult
        val raw = result.contents ?: return@registerForActivityResult
        val credentials = SonyWifiQr.parse(raw)
        if (credentials == null) {
            show("This QR code isn’t a supported Sony camera connection.")
        } else {
            val missing = CameraWifiAccess.missing(activity)
            val join = PendingJoin(credentials, request)
            if (missing.isEmpty()) joinCamera(join)
            else {
                pendingJoin = join
                val permissions = if (Manifest.permission.ACCESS_FINE_LOCATION in missing)
                    listOf(Manifest.permission.ACCESS_COARSE_LOCATION) + missing else missing
                permission.launch(permissions.toTypedArray())
            }
        }
    }

    fun build(ui: UiKit, parent: LinearLayout): LinearLayout {
        val card = ui.card(parent, "Sony Wi-Fi camera")
        status = ui.text("Open Ctrl w/ Smartphone → Connection on the camera.", secondary = true)
        ui.add(card, status)
        diagnostics = ui.text("", secondary = true).apply { visibility = View.GONE }
        ui.add(card, diagnostics)
        connect = ui.action("Scan Sony camera QR") {
            val link = service()?.sonyWifi ?: return@action
            if (link.active) {
                link.close()
                render(link)
            } else {
                scanCameraQr()
            }
        }
        ui.add(card, connect, 8)
        refresh = ui.action("Refresh Sony controls") {
            val link = service()?.sonyWifi ?: return@action
            if (LocalNetworkAccess.isMissing(activity)) {
                LocalNetworkAccess.showDenied(activity)
                return@action
            }
            link.refreshControls()
            render(link)
        }.apply { visibility = View.GONE }
        ui.add(card, refresh, 8)
        return card
    }

    fun close() {
        pendingScan = null
        pendingJoin = null
    }

    fun scanCameraQr() {
        val link = service()?.sonyWifi ?: return
        if (link.active || pendingScan != null || pendingJoin != null) return
        pendingScan = prepareSetup() ?: return
        scanner.launch(ScanOptions().setCaptureActivity(SonyQrCaptureActivity::class.java)
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Scan Sony camera Connection QR")
            .setBeepEnabled(false).setBarcodeImageEnabled(false).setOrientationLocked(false))
    }

    private fun joinCamera(join: PendingJoin) {
        if (!join.request.isCurrent) return
        try {
            val link = service()?.sonyWifi ?: return
            if (link.active) return
            link.connect(join.credentials, join.request::accepts)
            render(link)
        } catch (_: IllegalArgumentException) {
            show("The camera QR has an invalid Wi-Fi name or password.")
        }
    }

    private fun show(message: String) {
        service()?.sonyWifi?.setPanelMessage(message)
    }

    fun render(link: SonyRemoteConnection) {
        if (status.text.toString() != link.status) status.text = link.status
        if (diagnostics.text.toString() != link.diagnostics) diagnostics.text = link.diagnostics
        diagnostics.visibility = if (link.diagnostics.isEmpty()) View.GONE else View.VISIBLE
        val label = if (link.active) "Disconnect Sony camera" else "Scan Sony camera QR"
        if (connect.text.toString() != label) connect.text = label
        refresh.visibility = if (link.canRefresh) View.VISIBLE else View.GONE
    }
}
