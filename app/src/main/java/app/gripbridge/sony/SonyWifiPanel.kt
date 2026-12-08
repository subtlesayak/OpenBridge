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
import app.gripbridge.interop.WifiCameraKind
import app.gripbridge.ui.UiKit
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

internal class SonyWifiPanel(
    private val activity: AppCompatActivity,
    private val service: () -> BridgeService?,
    private val acceptCamera: (String) -> Boolean,
) {
    private lateinit var status: TextView
    private lateinit var diagnostics: TextView
    private lateinit var connect: Button
    private lateinit var refresh: Button
    private lateinit var forget: Button
    private var pendingCredentials: SonyWifiQr? = null
    private val permission = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val credentials = pendingCredentials
        pendingCredentials = null
        val missing = CameraWifiAccess.missing(activity)
        if (credentials != null && missing.isEmpty()) join(credentials)
        else if (missing.isNotEmpty()) CameraWifiAccess.showDenied(activity, missing)
    }
    private val scanner = activity.registerForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@registerForActivityResult
        val credentials = SonyWifiQr.parse(raw)
        if (credentials == null) {
            show("This QR code isn’t a supported Sony camera connection.")
        } else {
            val missing = CameraWifiAccess.missing(activity)
            if (missing.isEmpty()) join(credentials)
            else {
                pendingCredentials = credentials
                val request = if (Manifest.permission.ACCESS_FINE_LOCATION in missing)
                    listOf(Manifest.permission.ACCESS_COARSE_LOCATION) + missing else missing
                permission.launch(request.toTypedArray())
            }
        }
    }

    fun build(ui: UiKit, parent: LinearLayout) {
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
            link.refreshControls()
            render(link)
        }.apply { visibility = View.GONE }
        ui.add(card, refresh, 8)
        forget = ui.action("Forget saved Sony cameras") {
            val current = service() ?: return@action
            current.forgetSonyWifiCameras()
            render(current.sonyWifi, saved = false)
        }.apply { visibility = View.GONE }
        ui.add(card, forget, 8)
    }

    fun close() {
        pendingCredentials = null
    }

    fun scanCameraQr() {
        val link = service()?.sonyWifi ?: return
        if (link.active) return
        scanner.launch(ScanOptions().setCaptureActivity(SonyQrCaptureActivity::class.java)
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt("Scan Sony camera Connection QR")
            .setBeepEnabled(false).setBarcodeImageEnabled(false).setOrientationLocked(false))
    }

    private fun join(credentials: SonyWifiQr) {
        try {
            val link = service()?.sonyWifi ?: return
            link.connect(credentials, acceptCamera)
            render(link)
        } catch (_: IllegalArgumentException) {
            show("The camera QR has an invalid Wi-Fi name or password.")
        }
    }

    private fun show(message: String) {
        service()?.sonyWifi?.setPanelMessage(message)
    }

    fun render(link: SonyRemoteConnection, saved: Boolean = service()?.registeredDevices()?.hasAdapter(WifiCameraKind.SONY.adapter) == true) {
        if (status.text.toString() != link.status) status.text = link.status
        if (diagnostics.text.toString() != link.diagnostics) diagnostics.text = link.diagnostics
        diagnostics.visibility = if (link.diagnostics.isEmpty()) View.GONE else View.VISIBLE
        val label = if (link.active) "Disconnect Sony camera" else "Scan Sony camera QR"
        if (connect.text.toString() != label) connect.text = label
        refresh.visibility = if (link.canRefresh) View.VISIBLE else View.GONE
        forget.visibility = if (saved && !link.active) View.VISIBLE else View.GONE
    }
}
