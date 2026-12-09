package app.gripbridge.remote

import app.gripbridge.interop.RoutineStepPolicy
import app.gripbridge.interop.RoutineRunner
import app.gripbridge.interop.toActionReceipt
import app.gripbridge.core.DjiProtocol
import app.gripbridge.core.DjiSession
import app.gripbridge.core.TargetDelivery
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class ObsOutputTest {
    @Test fun cameraFirstRoutineStartsObsOnlyAfterMatchingAckAndFreshRecordingStatus() {
        val frames = mutableListOf<DjiProtocol.Frame>()
        val camera = DjiSession(1, ByteArray(6), { 100L }, { bytes, done ->
            frames += checkNotNull(DjiProtocol.decode(bytes))
            done(true)
        }, {}, {})
        fun status(recording: Boolean) {
            val payload = ByteArray(38)
            payload[0] = 1
            payload[1] = if (recording) 3 else 1
            camera.receive(DjiProtocol.Frame(0, 78, 0x1D, 2, payload))
        }
        camera.begin(true, 1234)
        camera.receive(DjiProtocol.Frame(2, 77, 0, 0x19, DjiProtocol.connection(0xFF55, ByteArray(6), 2, 0)))
        status(false)
        val record = camera.prepareRoutineRecording(true)
        val runner = RoutineRunner({ 100L }) {}
        val requests = mutableListOf<String>()
        var obsStarts = 0
        val cameraStep = RoutineRunner.Step("Camera", RoutineStepPolicy(6)) { _, finish ->
            record { finish(it.toActionReceipt(observedCompletion = true)) }
        }
        val obsStep = RoutineRunner.Step("OBS", RoutineStepPolicy(4)) { _, finish ->
            obsStarts++
            finish(exchange(ObsAction.Recording(true)) { socket, request ->
                val type = request["requestType"].asString
                requests += type
                reply(socket, request, JsonObject().apply {
                    if (type == "GetRecordStatus") addProperty("outputActive", requests.size >= 3)
                })
            }.toActionReceipt(observedCompletion = true))
        }

        assertTrue(runner.start("Camera and OBS", listOf(cameraStep, obsStep)))
        val recordFrame = frames.last()
        assertEquals(0x1D, recordFrame.set)
        assertEquals(3, recordFrame.id)
        camera.receive(DjiProtocol.Frame(0x20, (recordFrame.sequence + 1) and 65535, 0x1D, 3, byteArrayOf(0)))
        runner.tick()
        assertEquals(0, obsStarts)

        camera.receive(DjiProtocol.Frame(0x20, recordFrame.sequence, 0x1D, 3, byteArrayOf(0)))
        status(false)
        runner.tick()
        assertEquals(0, obsStarts)

        status(true)
        repeat(3) { runner.tick() }
        assertEquals(1, obsStarts)
        assertEquals(listOf("GetRecordStatus", "StartRecord", "GetRecordStatus"), requests)
        assertTrue(runner.summary.contains("Camera · Confirmed"))
        assertTrue(runner.summary.contains("OBS · Confirmed"))
    }

    @Test fun onlyPrivateIpv4CanBeSelected() {
        for (input in listOf("8.8.8.8", "172.32.1.1", "127.0.0.1", "10.1.2.03", "192.168.1.2:4455", "169.254.0.1")) {
            assertNull(input, ObsAddress.parse(input, 4455))
        }
        assertArrayEquals(byteArrayOf(10, 1, 2, 3), ObsAddress.parse("10.1.2.3", 4455)!!.resolve().address)
        assertNotNull(ObsAddress.parse("172.16.1.10", 4455))
        assertNotNull(ObsAddress.parse("192.168.1.10", 4455))
    }

    @Test fun recordingIgnoresUnsolicitedEventsAndWaitsForMatchingReadback() {
        val requests = mutableListOf<String>()
        val result = exchange(ObsAction.Recording(true)) { socket, request ->
            val type = request["requestType"].asString
            requests += type
            if (type == "StartRecord") {
                socket.send(packet(5, JsonObject().apply {
                    addProperty("eventType", "RecordStateChanged")
                    add("eventData", JsonObject().apply { addProperty("outputActive", true) })
                }))
            }
            if (requests.size == 3) {
                val stale = request.deepCopy().apply { addProperty("requestId", "1") }
                reply(socket, stale, JsonObject().apply { addProperty("outputActive", true) })
            }
            val data = JsonObject().apply {
                if (type == "GetRecordStatus") addProperty("outputActive", requests.size >= 4)
            }
            reply(socket, request, data)
        }
        assertEquals(result.detail, TargetDelivery.State.ACKNOWLEDGED, result.state)
        assertEquals(listOf("GetRecordStatus", "StartRecord", "GetRecordStatus", "GetRecordStatus"), requests)
    }

    @Test fun cancelHandleClosesOnlyItsOwnOperation() {
        val sockets = mutableListOf<PendingSocket>()
        val output = ObsOutput(now = { 0L }, post = { it() }, schedule = { _, _ -> {} }, open = { _, _ ->
            PendingSocket().also { sockets.add(it) }
        })
        val credentials = ObsCredentials(checkNotNull(ObsAddress.parse("10.0.0.1", 4455)), "fixture-password")
        fun start() = output.execute(credentials, ObsAction.Recording(true), 3000) {
            fail("A canceled request must not receive a receipt.")
        }

        val first = checkNotNull(start())
        assertNull(start())
        first()
        assertTrue(sockets.single().canceled)

        val second = checkNotNull(start())
        first()
        assertFalse(sockets.last().canceled)
        assertNull(start())
        second()
        assertTrue(sockets.last().canceled)
    }

    @Test fun authenticatedRecordingLossAfterCommandIsUnconfirmedAndNeverRetried() {
        val requests = mutableListOf<String>()
        val result = exchange(ObsAction.Recording(false)) { socket, request ->
            val type = request["requestType"].asString
            requests += type
            if (type == "StopRecord") socket.close(1000, "Closed after accepting command")
            else reply(socket, request, JsonObject().apply { addProperty("outputActive", true) })
        }
        assertEquals(result.detail, TargetDelivery.State.UNKNOWN, result.state)
        assertEquals(listOf("GetRecordStatus", "StopRecord"), requests)
    }

    @Test fun lateReadbackRespectsDeadlineBeforeTheScheduledTimeoutRuns() {
        for (lateRequest in listOf(1, 3)) {
            val clock = AtomicLong(0)
            val requests = mutableListOf<String>()
            val result = exchange(ObsAction.Recording(true), now = clock::get) { socket, request ->
                val type = request["requestType"].asString
                requests += type
                if (requests.size == lateRequest) clock.set(3000)
                reply(socket, request, JsonObject().apply {
                    if (type == "GetRecordStatus") addProperty("outputActive", requests.size > 1)
                })
            }
            assertTrue(result.detail, result.detail.contains("timed out"))
            if (lateRequest == 1) {
                assertEquals(TargetDelivery.State.FAILED, result.state)
                assertEquals(listOf("GetRecordStatus"), requests)
            } else {
                assertEquals(TargetDelivery.State.UNKNOWN, result.state)
                assertEquals(listOf("GetRecordStatus", "StartRecord", "GetRecordStatus"), requests)
            }
        }
    }

    @Test fun refusesServerWithAuthenticationDisabled() {
        val result = exchange(ObsAction.Status, requireAuth = false) { _, _ -> error("Unexpected request") }
        assertEquals(TargetDelivery.State.FAILED, result.state)
        assertTrue(result.detail.contains("authentication"))
    }

    @Test fun programSceneAndAudioInputUseExplicitCommandsAndReadback() {
        val scene = exchange(ObsAction.Scene("Studio")) { socket, request ->
            val type = request["requestType"].asString
            if (type == "SetCurrentProgramScene") {
                assertEquals("Studio", request.getAsJsonObject("requestData")["sceneName"].asString)
            }
            reply(socket, request, JsonObject().apply {
                if (type == "GetCurrentProgramScene") {
                    addProperty("currentProgramSceneName", if (request["requestId"].asString == "1") "Desk" else "Studio")
                }
            })
        }
        assertEquals(scene.detail, TargetDelivery.State.ACKNOWLEDGED, scene.state)

        val mute = exchange(ObsAction.Mute("Microphone", true)) { socket, request ->
            val data = request.getAsJsonObject("requestData")
            assertEquals("Microphone", data["inputName"].asString)
            if (request["requestType"].asString == "SetInputMute") assertTrue(data["inputMuted"].asBoolean)
            reply(socket, request, JsonObject().apply {
                addProperty("inputMuted", request["requestId"].asString != "1")
            })
        }
        assertEquals(mute.detail, TargetDelivery.State.ACKNOWLEDGED, mute.state)
    }

    private fun exchange(
        action: ObsAction,
        requireAuth: Boolean = true,
        now: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
        handleRequest: (WebSocket, JsonObject) -> Unit,
    ): TargetDelivery {
        val executor = Executors.newSingleThreadScheduledExecutor()
        val http = OkHttpClient()
        try {
            return MockWebServer().use { server ->
                server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(packet(0, JsonObject().apply {
                            addProperty("rpcVersion", 1)
                            if (requireAuth) add("authentication", JsonObject().apply {
                                addProperty("salt", "lM1GncleQOaCu9lT1yeUZhFYnqhsLLP1G5lAGo3ixaI=")
                                addProperty("challenge", "+IxH4CnCiqpX1rM9scsNynZzbOe4KhDeYcTNS3PDaeY=")
                            })
                        }))
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val packet = JsonParser.parseString(text).asJsonObject
                        val data = packet.getAsJsonObject("d")
                        when (packet["op"].asInt) {
                            1 -> {
                                assertEquals(0, data["eventSubscriptions"].asInt)
                                if (data["authentication"].asString != "1Ct943GAT+6YQUUX47Ia/ncufilbe6+oD6lY+5kaCu4=") {
                                    webSocket.close(4009, "Invalid challenge response")
                                    return
                                }
                                webSocket.send(packet(2, JsonObject().apply { addProperty("negotiatedRpcVersion", 1) }))
                            }
                            6 -> handleRequest(webSocket, data)
                        }
                    }
                }))
                val result = CompletableFuture<TargetDelivery>()
                val output = ObsOutput(
                    now = now,
                    post = { executor.execute(it) },
                    schedule = { delay, task ->
                        val scheduled = executor.schedule(task, delay, TimeUnit.MILLISECONDS)
                        val cancel = { scheduled.cancel(false); Unit }
                        cancel
                    },
                    open = { _, listener ->
                        http.newWebSocket(Request.Builder().url(server.url("/")).build(), listener)
                    },
                )
                executor.execute {
                    output.execute(ObsCredentials(ObsAddress.parse("10.0.0.1", 4455)!!, "supersecretpassword"),
                        action, now() + 3000) { result.complete(it) }
                }
                result.get(5, TimeUnit.SECONDS)
            }
        } finally {
            executor.shutdownNow()
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    private fun reply(socket: WebSocket, request: JsonObject, response: JsonObject) {
        socket.send(packet(7, JsonObject().apply {
            add("requestId", request["requestId"])
            add("requestType", request["requestType"])
            add("requestStatus", JsonObject().apply { addProperty("result", true); addProperty("code", 100) })
            add("responseData", response)
        }))
    }

    private fun packet(op: Int, data: JsonObject) = JsonObject().apply {
        addProperty("op", op)
        add("d", data)
    }.toString()

    private class PendingSocket : WebSocket {
        var canceled = false
            private set

        override fun request(): Request = error("No request is expected before authentication.")
        override fun queueSize() = 0L
        override fun send(text: String): Boolean = error("No message is expected before authentication.")
        override fun send(bytes: ByteString): Boolean = error("No binary message is expected.")
        override fun close(code: Int, reason: String?): Boolean = error("Use the operation's cancellation handle.")
        override fun cancel() { canceled = true }
    }
}
