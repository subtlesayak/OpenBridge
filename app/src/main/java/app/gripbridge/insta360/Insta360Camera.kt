package app.gripbridge.insta360

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.gripbridge.core.ShootingMode
import app.gripbridge.core.TargetDelivery
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Insta360 OSC over a user-joined camera hotspot. Every socket stays on that Wi-Fi link. */
internal class Insta360Camera(
    private val connectivity: ConnectivityManager,
    private val onConnectionChanged: () -> Unit,
) : AutoCloseable {
    private class Link(val client: OkHttpClient, val key: String, val networkAvailable: () -> Boolean)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var operation: Operation? = null
    private var link: Link? = null
    var status = "Join the X4’s Wi-Fi in Android Settings, then check the connection."
        get() = if (link != null && key == null) "Camera Wi-Fi disconnected. Rejoin the X4’s Wi-Fi."
            else field
        private set
    val key get() = link?.takeIf { it.networkAvailable() }?.key
    val connectionToken: Any? get() = link
    val busy get() = operation != null
    var readyAtNanos = 0L
        private set

    private fun onCameraNetwork(network: Network) =
        connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            connectivity.getLinkProperties(network)?.routes?.any {
                !it.hasGateway() && it.destination.prefixLength > 0 && it.destination.contains(address)
            } == true

    fun connect(acceptCamera: (String) -> Boolean) {
        if (busy) return
        disconnect()
        status = "Checking Insta360 X4…"
        verifyCamera(acceptCamera) { result ->
            link = result.getOrNull()
            if (link != null) {
                readyAtNanos = SystemClock.elapsedRealtimeNanos()
                onConnectionChanged()
                status = "Insta360 X4 connected"
            } else {
                status = result.exceptionOrNull()?.message ?: "Couldn’t verify the X4 connection."
            }
        }
    }

    /** Read the joined network without adopting its camera or changing an existing link. */
    inner class Discovery internal constructor() : AutoCloseable {
        var cameraKey: String? = null
            private set
        var message: String? = null
            private set
        private val task = when {
            busy -> {
                message = "Wait for the current X4 operation to finish."
                null
            }
            key != null -> {
                message = "Select the connected X4 from Available now."
                null
            }
            else -> verifyCamera({ true }) { result ->
                cameraKey = result.getOrNull()?.also { it.client.connectionPool.evictAll() }?.key
                message = result.exceptionOrNull()?.message
            }
        }
        val searching get() = task != null && operation === task

        override fun close() {
            if (searching) cancel()
        }
    }

    fun discover() = Discovery()

    private fun verifyCamera(acceptCamera: (String) -> Boolean, finish: (Result<Link>) -> Unit): Operation? {
        val network = connectivity.allNetworks.singleOrNull(::onCameraNetwork)
        if (network == null) {
            finish(Result.failure(IOException("Join the X4’s Wi-Fi in Android Settings and try again.")))
            return null
        }
        val client = OkHttpClient.Builder().socketFactory(network.socketFactory).proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
        return run(client, SystemClock.elapsedRealtime() + 8_000, { osc ->
            val identity = osc.identity()
            if (!acceptCamera(identity)) throw IOException("Join the saved X4’s Wi-Fi, or use Add devices for this camera.")
            osc.state()
            identity
        }) { result ->
            finish(result.mapCatching { identity ->
                if (!onCameraNetwork(network)) throw IOException("Camera Wi-Fi disconnected.")
                Link(client, identity) { onCameraNetwork(network) }
            }.onFailure {
                client.connectionPool.evictAll()
            })
        }
    }

    fun capture(expectedKey: String, photo: Boolean, recording: Boolean, deadline: Long,
                complete: (TargetDelivery) -> Unit): (() -> Unit)? {
        val method = when {
            photo -> "camera.takePicture"
            recording -> "camera.startCapture"
            else -> "camera.stopCapture"
        }
        val waiting = if (photo) "Taking photo…" else if (recording) "Starting recording…" else "Stopping recording…"
        val confirmed = if (photo) "X4 confirmed the photo." else if (recording) "X4 confirmed recording started."
            else "X4 confirmed recording stopped."
        return control(expectedKey, deadline, waiting, confirmed, complete) { osc ->
            val state = osc.state()
            if (photo || recording) {
                val card = state.optString("_cardState")
                if (card.isNotEmpty() && card != "pass") throw IOException("Check the X4’s memory card.")
                osc.checkMode(photo)
            }
            osc.capture(method)
        }
    }

    fun selectMode(expectedKey: String, mode: ShootingMode, deadline: Long, complete: (TargetDelivery) -> Unit) =
        control(expectedKey, deadline, "Selecting ${mode.label} mode…", "X4 confirmed ${mode.label} mode.", complete) { osc ->
            osc.state()
            osc.selectStandardMode(mode)
        }

    fun readPresetChoices(expectedKey: String, finish: (Result<X4PresetChoices>) -> Unit) {
        val current = link
        if (current == null || expectedKey != key || busy) {
            finish(Result.failure(IOException("Connect the X4 and wait for any camera command to finish.")))
            return
        }
        run(current.client, SystemClock.elapsedRealtime() + 24_000, { osc ->
            if (osc.identity() != expectedKey) throw IOException("Connected to a different Insta360 X4.")
            osc.readPresetChoices()
        }, finish)
    }

    fun applyPreset(expectedKey: String, preset: X4Preset, deadline: Long, complete: (TargetDelivery) -> Unit) =
        control(expectedKey, deadline, "Applying X4 shooting preset…", "X4 confirmed the shooting preset.", complete) {
            it.applyPreset(preset)
        }

    private fun control(expectedKey: String, deadline: Long, waiting: String, confirmed: String,
                        complete: (TargetDelivery) -> Unit, action: (Operation) -> Unit): (() -> Unit)? {
        val current = link
        if (current == null || expectedKey != key) {
            complete(TargetDelivery.failed("Reconnect the assigned Insta360 X4."))
            return null
        }
        if (busy) {
            complete(TargetDelivery.failed("The Insta360 X4 is busy."))
            return null
        }
        status = waiting
        val task = run(current.client, deadline, { it.deliver(expectedKey, confirmed, action) }) { result ->
            val delivery = result.getOrElse { TargetDelivery.failed(it.message ?: "Could not check the X4 connection.") }
            status = delivery.detail
            complete(delivery)
        }
        return {
            if (operation === task) {
                cancel()
                status = "Camera request interrupted. Check the camera to verify the result."
            }
        }
    }

    private fun <T> run(client: OkHttpClient, deadline: Long, work: (Operation) -> T,
                        finish: (Result<T>) -> Unit): Operation {
        val task = Operation(client, deadline)
        operation = task
        worker.execute {
            val result = runCatching { work(task) }
            main.post {
                if (operation === task) {
                    operation = null
                    finish(result)
                }
            }
        }
        return task
    }

    fun cancel() {
        operation?.cancel()
        operation = null
    }

    fun disconnect() {
        cancel()
        val previous = link
        link = null
        status = "Insta360 X4 disconnected."
        if (previous != null) {
            previous.client.connectionPool.evictAll()
            onConnectionChanged()
        }
    }

    override fun close() {
        disconnect()
        worker.shutdownNow()
    }

    internal class Operation(private val client: OkHttpClient, private val deadline: Long) {
        private var call: Call? = null
        private var cancelled = false
        private val outcome = X4CommandOutcome()

        fun deliver(expectedKey: String, confirmation: String, action: (Operation) -> Unit): TargetDelivery =
            outcome.finish(confirmation, runCatching {
                if (identity() != expectedKey) throw IOException("Connected to a different Insta360 X4.")
                action(this)
            })

        @Synchronized fun cancel() {
            cancelled = true
            call?.cancel()
        }

        fun identity(): String {
            val info = request("info")
            val model = info.optString("model").lowercase().filter(Char::isLetterOrDigit)
            val serial = info.optString("serialNumber")
            if (model !in setOf("insta360x4", "x4") || serial.isBlank()) {
                throw IOException("This Wi-Fi link did not identify an Insta360 X4.")
            }
            val hash = MessageDigest.getInstance("SHA-256").digest(serial.toByteArray())
            return PREFIX + hash.joinToString("") { "%02x".format(it) }
        }

        fun state(): JSONObject = request("state", JSONObject()).optJSONObject("state")
            ?: throw IOException("X4 did not report its state.")

        fun readPresetChoices(): X4PresetChoices {
            val mode = when (getOptions(listOf("captureMode")).get("captureMode")?.asString) {
                "image" -> ShootingMode.PHOTO
                "video" -> ShootingMode.VIDEO
                else -> throw IOException("Set the X4 to Photo or Video and read its settings again.")
            }
            val supported = X4Option.entries.filter { it.mode == null || it.mode == mode }
            val choices = supported.mapNotNull { option ->
                val options = try {
                    getOptions(listOf(option.key, option.supportKey))
                } catch (e: RejectedOption) {
                    if (e.code != "invalidParameterName" && e.code != "invalidParameterValue") throw e
                    return@mapNotNull null
                }
                val values = option.choices(options)
                if (values.isEmpty()) null else option to values
            }
            return X4PresetChoices(mode, choices.toMap())
        }

        fun applyPreset(preset: X4Preset) {
            state()
            selectMode(preset.mode)
            val videoType = preset.values[X4Option.VIDEO_TYPE]
            if (videoType != null) applyOptions(mapOf(X4Option.VIDEO_TYPE to videoType))
            applyOptions(preset.values - X4Option.VIDEO_TYPE)
        }

        private fun applyOptions(
            values: Map<X4Option, com.google.gson.JsonElement>,
            reportedOptions: JsonObject? = null,
        ) {
            if (values.isEmpty()) return
            val options = reportedOptions ?: getOptions(values.keys.flatMap { listOf(it.key, it.supportKey) })
            if (values.any { (option, value) -> value !in option.choices(options) }) {
                throw IOException("The X4 no longer offers one of these settings in this mode. Check its screen and edit the preset.")
            }
            val changes = values.filter { (option, value) -> option.read(options.get(option.key)) != value }
            if (changes.isEmpty()) return
            val settings = JSONObject()
            changes.forEach { (option, value) ->
                settings.put(option.key, if (value.isJsonObject) JSONObject(value.toString()) else when {
                    value.asJsonPrimitive.isNumber -> value.asDouble
                    else -> value.asString
                })
            }
            val reply = command("camera.setOptions", JSONObject().put("options", settings), changesCamera = true)
            if (reply.optString("state") != "done") throw IOException("X4 did not acknowledge the preset settings.")
            val actual = getOptions(values.keys.map { it.key })
            if (values.any { (option, value) -> option.read(actual.get(option.key)) != value }) {
                throw IOException("The X4 did not retain every preset setting. Check the camera before recording.")
            }
        }

        private fun getOptions(names: List<String>): JsonObject {
            val reply = command("camera.getOptions", JSONObject().put("optionNames", JSONArray(names)))
            val options = reply.optJSONObject("results")?.optJSONObject("options")
                ?: throw IOException("X4 did not report its current options.")
            return JsonParser.parseString(options.toString()).asJsonObject
        }

        fun selectStandardMode(mode: ShootingMode) {
            selectMode(mode)
            if (mode == ShootingMode.VIDEO) {
                val options = getOptions(listOf(X4Option.VIDEO_TYPE.key, X4Option.VIDEO_TYPE.supportKey))
                val current = options.get(X4Option.VIDEO_TYPE.key)?.takeIf { it.isJsonPrimitive }?.asString
                if (current != null && current != "normal") {
                    applyOptions(mapOf(X4Option.VIDEO_TYPE to com.google.gson.JsonPrimitive("normal")), options)
                }
            }
        }

        private fun selectMode(mode: ShootingMode) {
            val requested = if (mode == ShootingMode.PHOTO) "image" else "video"
            val names = JSONObject().put("optionNames", JSONArray().put("captureMode"))
            fun currentMode() = command("camera.getOptions", names)
                .optJSONObject("results")?.optJSONObject("options")?.optString("captureMode")
            if (currentMode() == requested) return
            val options = JSONObject().put("captureMode", requested)
            val reply = command("camera.setOptions", JSONObject().put("options", options), changesCamera = true)
            if (reply.optString("state") != "done" || currentMode() != requested) {
                throw IOException("X4 did not confirm ${mode.label} mode. Check its shooting screen.")
            }
        }

        fun checkMode(photo: Boolean) {
            val names = JSONArray().put("captureMode")
            if (!photo) names.put("_videoType")
            val reply = command("camera.getOptions", JSONObject().put("optionNames", names))
            val options = reply.optJSONObject("results")?.optJSONObject("options")
            val required = if (photo) "image" else "video"
            if (options?.optString("captureMode") != required ||
                (!photo && options.optString("_videoType", "normal") != "normal")) {
                throw IOException(if (photo) "Set the X4 to Photo mode." else "Set the X4 to normal Video mode.")
            }
        }

        fun capture(method: String) {
            var reply = command(method, changesCamera = true)
            val id = reply.optString("id")
            while (reply.optString("state") == "inProgress" && id.isNotBlank()) {
                if (deadline - SystemClock.elapsedRealtime() <= 1_000) break
                Thread.sleep(1_000)
                reply = request("commands/status", JSONObject().put("id", id))
            }
            if (reply.optString("name") != method || reply.optString("state") != "done") {
                throw IOException("X4 did not confirm the command. Check its screen before trying again.")
            }
        }

        private fun command(name: String, parameters: JSONObject? = null, changesCamera: Boolean = false) =
            request("commands/execute", JSONObject().put("name", name).apply {
                parameters?.let { put("parameters", it) }
            }, writeName = name.takeIf { changesCamera })

        private fun request(path: String, body: JSONObject? = null, writeName: String? = null): JSONObject {
            val request = Request.Builder().url("http://192.168.42.1/osc/$path").apply {
                if (body != null) post(body.toString().toRequestBody("application/json".toMediaType()))
            }.build()
            val pending = synchronized(this) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (cancelled || remaining <= 0) throw IOException("X4 command timed out or was canceled.")
                client.newCall(request).also {
                    it.timeout().timeout(remaining.coerceAtMost(4_000), TimeUnit.MILLISECONDS)
                    call = it
                }
            }
            val hadEarlierWrite = outcome.writeMayHaveApplied
            // The camera can apply a write before the HTTP response reaches the phone.
            if (writeName != null) outcome.writeMayHaveApplied = true
            val result = try {
                pending.execute().use { response ->
                    val json = JSONObject(response.peekBody(65_536).string())
                    val error = json.optJSONObject("error")?.optString("code")
                        ?.takeIf { it.matches(Regex("[A-Za-z0-9_]{1,40}")) }
                    if (error != null) {
                        if (writeName != null && response.isSuccessful &&
                            json.optString("name") == writeName && json.optString("state") == "error") {
                            outcome.writeMayHaveApplied = hadEarlierWrite
                        }
                        throw RejectedOption(error)
                    }
                    if (!response.isSuccessful) throw IOException("X4 returned HTTP ${response.code}.")
                    json
                }
            } catch (error: org.json.JSONException) {
                throw IOException("X4 returned an unreadable response.", error)
            } finally {
                synchronized(this) { if (call === pending) call = null }
            }
            return result
        }
    }

    private class RejectedOption(val code: String) : IOException("X4 declined the request ($code).")

    companion object {
        const val PREFIX = "insta360-x4:"
        private val address = InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 42, 1))
    }
}

internal class X4CommandOutcome {
    var writeMayHaveApplied = false

    fun finish(confirmation: String, result: Result<Unit>): TargetDelivery = result.fold(
        onSuccess = { TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, confirmation) },
        onFailure = {
            val detail = it.message ?: "X4 did not confirm the command."
            if (writeMayHaveApplied) TargetDelivery(TargetDelivery.State.UNKNOWN,
                "X4 outcome unconfirmed. Check the camera before sending another command. $detail")
            else TargetDelivery.failed(detail)
        },
    )
}
