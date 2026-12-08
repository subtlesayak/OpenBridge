package app.gripbridge.remote

import app.gripbridge.core.TargetDelivery
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

internal class ObsAddress private constructor(val ip: String, val port: Int) {
    fun resolve(): InetAddress = InetAddress.getByAddress(ip.split('.').map { it.toInt().toByte() }.toByteArray())

    companion object {
        fun parse(input: String, port: Int): ObsAddress? {
            val ip = input.trim()
            val parts = ip.split('.')
            if (port !in 1..65535 || parts.size != 4) return null
            val bytes = parts.map { part ->
                val value = part.toIntOrNull() ?: return null
                if (value !in 0..255 || part != value.toString()) return null
                value
            }
            if (bytes[0] != 10 && !(bytes[0] == 172 && bytes[1] in 16..31) &&
                !(bytes[0] == 192 && bytes[1] == 168)) return null
            return ObsAddress(ip, port)
        }
    }
}

internal class ObsCredentials(val address: ObsAddress, val password: String)

internal sealed interface ObsAction {
    data object Status : ObsAction
    data object Readiness : ObsAction
    data class Recording(val active: Boolean) : ObsAction
    data class Scene(val name: String) : ObsAction
    data class Mute(val input: String, val muted: Boolean) : ObsAction
}

internal class ObsOutput(
    private val now: () -> Long,
    private val post: (() -> Unit) -> Unit,
    private val schedule: (Long, () -> Unit) -> (() -> Unit),
    private val open: (ObsAddress, WebSocketListener) -> WebSocket = ::openObs,
) {
    private var current: Operation? = null

    /** Run on the owner thread. The returned handle cancels only this authenticated request. */
    fun execute(
        credentials: ObsCredentials, action: ObsAction, deadlineMs: Long, complete: (TargetDelivery) -> Unit,
    ): (() -> Unit)? {
        if (current != null) return null
        val run = Operation(credentials, action, deadlineMs, complete)
        current = run
        run.start()
        return { if (current === run) cancel() }
    }

    fun cancel() {
        val run = current
        current = null
        run?.close()
    }

    private enum class Phase { HELLO, IDENTIFIED, REQUESTS }
    private class RequestReceipt(val type: String, val complete: (JsonObject) -> Unit)

    private inner class Operation(
        private val credentials: ObsCredentials,
        private val action: ObsAction,
        private val deadlineMs: Long,
        private val complete: (TargetDelivery) -> Unit,
    ) : WebSocketListener() {
        private var socket: WebSocket? = null
        private var deadline: (() -> Unit)? = null
        private var poll: (() -> Unit)? = null
        private var phase = Phase.HELLO
        private var requestId = 0
        private var pending: RequestReceipt? = null
        private var mutationSent = false

        fun start() {
            if (!withinDeadline()) return
            deadline = schedule((deadlineMs - now()).coerceAtLeast(0)) { timedOut() }
            try {
                socket = open(credentials.address, this)
            } catch (_: RuntimeException) {
                uncertain("Couldn’t open the OBS connection.")
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) = post {
            if (!withinDeadline()) return@post
            try {
                check(text.length <= 65_536)
                val message = JsonParser.parseString(text).asJsonObject
                when (message["op"].asInt) {
                    0 -> identify(message["d"].asJsonObject)
                    2 -> {
                        check(phase == Phase.IDENTIFIED && message["d"].asJsonObject["negotiatedRpcVersion"].asInt == 1)
                        phase = Phase.REQUESTS
                        readback()
                    }
                    7 -> response(message["d"].asJsonObject)
                    else -> Unit
                }
            } catch (_: RuntimeException) {
                uncertain("OBS returned an invalid response.")
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = post {
            if (current !== this) return@post
            if (code == 4009 && action == ObsAction.Readiness) finish(TargetDelivery.failed("OBS authentication failed."))
            else uncertain(if (code == 4009) "OBS authentication failed." else "OBS closed the connection.")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = post {
            if (current === this) uncertain("OBS connection failed. Check the address, port and Wi-Fi.")
        }

        private fun identify(data: JsonObject) {
            check(phase == Phase.HELLO && data["rpcVersion"].asInt >= 1)
            val auth = data.getAsJsonObject("authentication")
            if (auth == null) {
                finish(TargetDelivery.failed("Enable password authentication in OBS WebSocket settings."))
                return
            }
            val salt = auth["salt"].asString
            val challenge = auth["challenge"].asString
            check(salt.length in 1..128 && challenge.length in 1..128)
            phase = Phase.IDENTIFIED
            send(1, JsonObject().apply {
                addProperty("rpcVersion", 1)
                addProperty("eventSubscriptions", 0)
                addProperty("authentication", authentication(credentials.password, salt, challenge))
            })
        }

        private fun readback() {
            when (val desired = action) {
                ObsAction.Status, ObsAction.Readiness -> request("GetRecordStatus") {
                    confirmed(if (it.boolean("outputActive")) "OBS is recording." else "OBS is idle.")
                }
                is ObsAction.Recording -> request("GetRecordStatus") {
                    val status = it.boolean("outputActive")
                    verify(status == desired.active, if (desired.active) "OBS is recording." else "OBS recording stopped.",
                        if (desired.active) "StartRecord" else "StopRecord")
                }
                is ObsAction.Scene -> request("GetCurrentProgramScene") {
                    val selected = it["currentProgramSceneName"].asString
                    verify(selected == desired.name, "OBS confirmed the program scene.", "SetCurrentProgramScene",
                        JsonObject().apply { addProperty("sceneName", desired.name) })
                }
                is ObsAction.Mute -> {
                    val input = JsonObject().apply { addProperty("inputName", desired.input) }
                    request("GetInputMute", input) {
                        val muted = it.boolean("inputMuted")
                        verify(muted == desired.muted, if (desired.muted) "OBS input muted." else "OBS input unmuted.",
                            "SetInputMute", input.deepCopy().apply { addProperty("inputMuted", desired.muted) })
                    }
                }
            }
        }

        private fun verify(matched: Boolean, detail: String, write: String, data: JsonObject? = null) {
            if (matched) confirmed(detail)
            else if (mutationSent) {
                poll = schedule(250) { if (withinDeadline()) readback() }
            } else {
                request(write, data, mutating = true) { readback() }
            }
        }

        private fun request(
            type: String, data: JsonObject? = null, mutating: Boolean = false, complete: (JsonObject) -> Unit,
        ) {
            check(pending == null && phase == Phase.REQUESTS)
            pending = RequestReceipt(type, complete)
            send(6, JsonObject().apply {
                addProperty("requestType", type)
                addProperty("requestId", (++requestId).toString())
                if (data != null) add("requestData", data)
            }, mutating)
        }

        private fun response(data: JsonObject) {
            val expected = pending ?: return
            if (data["requestId"]?.asString != requestId.toString() || data["requestType"]?.asString != expected.type) return
            pending = null
            val status = data.getAsJsonObject("requestStatus")
            if (!status.boolean("result")) {
                // OBS status codes are numeric. Server-provided text and paths stay out of logs.
                val detail = "OBS rejected ${expected.type} (${status["code"].asInt})."
                if (expected.type.startsWith("Get")) uncertain(detail) else finish(TargetDelivery.failed(detail))
                return
            }
            expected.complete(data.getAsJsonObject("responseData") ?: JsonObject())
        }

        private fun JsonObject.boolean(name: String): Boolean = getAsJsonPrimitive(name).let {
            check(it.isBoolean)
            it.asBoolean
        }

        private fun send(op: Int, data: JsonObject, mutating: Boolean = false) {
            val packet = JsonObject().apply { addProperty("op", op); add("d", data) }.toString()
            if (!withinDeadline()) return
            if (socket?.send(packet) == true) {
                if (mutating) mutationSent = true
            } else {
                uncertain("OBS could not send the request.")
            }
        }

        private fun withinDeadline(): Boolean {
            if (current !== this) return false
            if (now() < deadlineMs) return true
            timedOut()
            return false
        }

        private fun timedOut() = uncertain("OBS verification timed out.")

        private fun confirmed(detail: String) = finish(TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, detail))

        private fun uncertain(detail: String) {
            finish(if (action == ObsAction.Readiness) TargetDelivery(TargetDelivery.State.UNKNOWN, detail)
                else if (mutationSent) TargetDelivery(TargetDelivery.State.UNKNOWN, "$detail Outcome unconfirmed.")
                else TargetDelivery.failed(detail))
        }

        private fun finish(delivery: TargetDelivery) {
            if (current !== this) return
            cancel()
            complete(delivery)
        }

        fun close() {
            deadline?.invoke()
            poll?.invoke()
            socket?.cancel()
        }
    }

    companion object {
        internal const val LOCAL_HOST = "obs.open-grip.invalid"

        internal fun authentication(password: String, salt: String, challenge: String): String {
            fun hash(input: String) = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8)))
            return hash(hash(password + salt) + challenge)
        }

        private val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .connectTimeout(4, TimeUnit.SECONDS).build()

        private fun openObs(address: ObsAddress, listener: WebSocketListener): WebSocket {
            val client = http.newBuilder().dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (hostname != LOCAL_HOST) throw UnknownHostException()
                    return listOf(address.resolve())
                }
            }).build()
            val request = Request.Builder().url("ws://$LOCAL_HOST:${address.port}/")
                .header("Sec-WebSocket-Protocol", "obswebsocket.json").build()
            return client.newWebSocket(request, listener)
        }
    }
}
