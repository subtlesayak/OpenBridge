package app.gripbridge.sony

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiNetworkSpecifier
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.gripbridge.core.TargetDelivery
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/** User-selected Sony Wi-Fi link. Each request is bound to the current camera network. */
internal class SonyRemoteConnection(
    private val manager: ConnectivityManager,
    private val changed: () -> Unit,
) : AutoCloseable {
    private data class Selection(val key: String, val name: String)
    private data class CaptureRequest(val call: Call, val gamepad: Boolean, val owner: Any, val finish: (TargetDelivery) -> Unit)

    private val main = Handler(Looper.getMainLooper())
    private var observer: ConnectivityManager.NetworkCallback? = null
    private var client: OkHttpClient? = null
    private var selection: Selection? = null
    private var query: Call? = null
    private var command: CaptureRequest? = null
    private var methods = emptySet<String>()
    private var setupResult: String? = null
    var cameraKey: String? = null
        private set
    var cameraName: String = "Sony Wi-Fi camera"
        private set
    var status = "Open Ctrl w/ Smartphone → Connection on the camera."
        private set
    var diagnostics = ""
        private set
    var controlsReadyAtNanos = 0L
        private set
    val active get() = observer != null
    val connectionToken: Any? get() = observer
    val requestPending get() = query != null || busy
    val requestedCameraKey get() = selection?.key
    val busy get() = command != null
    val canRefresh get() = client != null && query == null && !busy

    fun supports(action: SonyCapture) = action.method in methods

    fun connect(credentials: SonyWifiQr, acceptCamera: (String) -> Boolean) {
        val selected = Selection(SONY_CAMERA_PREFIX + credentials.ssid, credentials.cameraName ?: "Sony Wi-Fi camera")
        if (!acceptCamera(selected.key)) {
            setPanelMessage("Scan the saved camera’s QR code, or use Add devices for this camera.")
            return
        }
        val specifier = WifiNetworkSpecifier.Builder()
            .setSsid(credentials.ssid).setWpa2Passphrase(credentials.password).build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier).build()
        close()
        selection = selected
        setStatus("Requesting Sony camera Wi-Fi…")
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                if (observer !== this) return
                val camera = InetAddress.getByName(SonyRemoteApi.ADDRESS)
                if (properties.routes.none { !it.hasGateway() && it.destination.contains(camera) }) {
                    if (client != null) end("Sony camera network route was lost.")
                    return
                }
                if (client != null) return
                val boundClient = OkHttpClient.Builder().socketFactory(network.socketFactory)
                    .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
                    .retryOnConnectionFailure(false).callTimeout(8, TimeUnit.SECONDS).build()
                client = boundClient
                setStatus("Camera Wi-Fi connected. Checking remote controls…")
                checkCapabilities(boundClient, selected, allowSetup = true)
            }

            override fun onLost(network: Network) {
                if (observer === this) end("Camera Wi-Fi disconnected.")
            }

            override fun onUnavailable() {
                if (observer === this) end("Couldn’t join camera Wi-Fi. Keep the Sony Connection screen open and try again.")
            }
        }
        observer = callback
        try {
            manager.requestNetwork(request, callback, main, 45_000)
        } catch (_: RuntimeException) {
            end("Couldn’t request camera Wi-Fi. Check Wi-Fi and Nearby devices access.")
        }
    }

    fun refreshControls() {
        if (!canRefresh) return
        val boundClient = client ?: return
        val selected = selection ?: return
        methods = emptySet()
        diagnostics = ""
        setStatus("Checking Sony remote controls…")
        changed()
        checkCapabilities(boundClient, selected, allowSetup = false)
    }

    private fun checkCapabilities(boundClient: OkHttpClient, selected: Selection, allowSetup: Boolean) {
        query = enqueue(boundClient, SonyRemoteApi.capabilities(), emptySet(), SonyRemoteApi::methods) { call, available ->
            if (query !== call) return@enqueue
            val setup = if (allowSetup) SonyRemoteApi.enterShootingMode(available) else null
            if (setup != null) {
                setStatus("Preparing Sony remote shooting…")
                query = enqueue(boundClient, setup, TargetDelivery.State.UNKNOWN, { SonyRemoteApi.delivery(it).state }) { setupCall, state ->
                    if (query !== setupCall) return@enqueue
                    setupResult = when (state) {
                        TargetDelivery.State.ACKNOWLEDGED -> "Shooting setup accepted"
                        TargetDelivery.State.FAILED -> "Shooting setup rejected"
                        else -> "Shooting setup unconfirmed"
                    }
                    checkCapabilities(boundClient, selected, allowSetup = false)
                }
                return@enqueue
            }
            val function = SonyRemoteApi.cameraFunction(available)
            if (function == null) {
                publishControls(selected, available, null)
            } else {
                query = enqueue(boundClient, function, null, SonyRemoteApi::cameraFunction) { functionCall, mode ->
                    if (query === functionCall) publishControls(selected, available, mode)
                }
            }
        }
    }

    private fun publishControls(selected: Selection, available: Set<String>, mode: String?) {
        query = null
        methods = available
        cameraKey = selected.key.takeIf { available.isNotEmpty() }
        controlsReadyAtNanos = if (cameraKey != null) SystemClock.elapsedRealtimeNanos() else 0L
        cameraName = selected.name
        val controls = SonyCapture.entries.filter(::supports).map { it.label }
        diagnostics = if (available.isEmpty()) "" else listOf(
            mode ?: "Camera function unavailable",
            setupResult ?: if ("startRecMode" in available) "Shooting setup available" else "Shooting setup unavailable",
        ).joinToString(" · ")
        setStatus(when {
            available.isEmpty() -> "Sony Wi-Fi connected. No remote-control response. Use Ctrl w/ Smartphone on the camera."
            controls.isEmpty() -> "$cameraName connected. The camera currently reports no capture controls."
            else -> "$cameraName connected · ${controls.joinToString(", ")}."
        })
        changed()
    }

    fun captureOwned(key: String, action: SonyCapture, gamepad: Boolean, owner: Any, deadlineMs: Long,
                     completed: (TargetDelivery) -> Unit) {
        val remainingMs = deadlineMs - SystemClock.elapsedRealtime()
        if (remainingMs <= 0) {
            completed(TargetDelivery.failed("The Sony camera action expired before sending."))
            return
        }
        val boundClient = client
        if (cameraKey != key || boundClient == null || !supports(action)) {
            completed(TargetDelivery.failed("Connect the assigned Sony camera and check its available controls."))
            return
        }
        if (busy) {
            completed(TargetDelivery.failed("Wait for the current Sony camera command."))
            return
        }
        val request = enqueue(boundClient, SonyRemoteApi.capture(action),
            TargetDelivery(TargetDelivery.State.UNKNOWN, "Sony connection ended or timed out."), SonyRemoteApi::delivery,
            timeoutMs = remainingMs.coerceAtMost(8_000L),
        ) { call, delivery ->
            if (command?.call !== call) return@enqueue
            command = null
            completed(delivery)
        }
        command = CaptureRequest(request, gamepad, owner, completed)
    }

    private fun <T> enqueue(
        client: OkHttpClient, request: Request, unavailable: T,
        read: (Response) -> T, timeoutMs: Long? = null, complete: (Call, T) -> Unit,
    ): Call = client.newCall(request).also { call ->
        if (timeoutMs != null) call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                main.post { complete(call, unavailable) }
            }

            override fun onResponse(call: Call, response: Response) = response.use {
                val result = read(it)
                main.post { complete(call, result) }
                Unit
            }
        })
    }

    fun cancelCapture(gamepadOnly: Boolean = false, owner: Any? = null) {
        val current = command ?: return
        if (gamepadOnly && !current.gamepad || owner != null && current.owner !== owner) return
        command = null
        current.call.cancel()
        current.finish(TargetDelivery(TargetDelivery.State.UNKNOWN, "Sony camera command ended before acknowledgment."))
    }

    fun setPanelMessage(message: String) { if (!active) setStatus(message) }

    private fun setStatus(message: String) { status = message }

    private fun end(message: String) {
        close()
        setStatus(message)
    }

    fun releaseNetwork(): Boolean {
        val previous = observer ?: return true
        try {
            manager.unregisterNetworkCallback(previous)
        } catch (_: RuntimeException) {
            return false
        }
        clearConnection()
        return true
    }

    override fun close() {
        if (observer == null || !releaseNetwork()) clearConnection()
    }

    private fun clearConnection() {
        val wasActive = observer != null
        observer = null
        selection = null
        cameraKey = null
        controlsReadyAtNanos = 0L
        methods = emptySet()
        setupResult = null
        diagnostics = ""
        query?.cancel()
        query = null
        cancelCapture()
        client?.connectionPool?.evictAll()
        client = null
        if (wasActive) changed()
        setStatus("Sony camera Wi-Fi disconnected.")
    }
}

internal const val SONY_CAMERA_PREFIX = "sony-wifi:"
