package app.gripbridge.sony

import app.gripbridge.core.ShootingMode
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.core.TargetDelivery
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SonyRemoteApiTest {
    @Test fun routineMapsOnlyPhotoAndRecordingToSonyCommands() {
        val camera = TakeMacroSettings()
        val actions = listOf(
            camera.copy(cameraPhoto = true) to "actTakePicture",
            camera.copy(recording = true) to "startMovieRec",
            camera.copy(recording = false) to "stopMovieRec",
        )
        for ((settings, expectedMethod) in actions) {
            val body = okio.Buffer()
            checkNotNull(SonyRemoteApi.capture(checkNotNull(settings.sonyCapture())).body).writeTo(body)
            assertEquals(expectedMethod, JsonParser.parseString(body.readUtf8()).asJsonObject.get("method").asString)
        }
        assertNull(camera.copy(shootingMode = ShootingMode.PHOTO).sonyCapture())
        assertNull(camera.copy(shootingMode = ShootingMode.VIDEO).sonyCapture())
        assertNull(camera.copy(cameraEnabled = false).sonyCapture())
    }

    @Test fun cameraFunctionReadsOnlyDocumentedValuesFromEitherReply() {
        assertEquals("Remote Shooting", sonyCameraFunction("""{"id":1,"result":["Remote Shooting"]}"""))
        assertEquals("Contents Transfer", sonyCameraFunction(
            """{"id":1,"result":[null,{"type":"cameraFunction","currentCameraFunction":"Contents Transfer"}]}"""
        ))
        assertNull(sonyCameraFunction("""{"id":1,"result":["camera-private-value"]}"""))
        assertNull(sonyCameraFunction("""{"id":1,"error":[1],"result":["Remote Shooting"]}"""))
        assertNull(sonyCameraFunction("""{"id":2,"result":["Remote Shooting"]}"""))
    }

    @Test fun eventFallbackUsesAnImmediateReadWhenAdvertised() {
        assertNull(SonyRemoteApi.cameraFunction(emptySet()))
        val request = checkNotNull(SonyRemoteApi.cameraFunction(setOf("getEvent")))
        val body = okio.Buffer()
        checkNotNull(request.body).writeTo(body)
        val rpc = JsonParser.parseString(body.readUtf8()).asJsonObject
        assertEquals("getEvent", rpc.get("method").asString)
        assertEquals("[false]", rpc.get("params").toString())
    }

    @Test fun shutterSendsOneRequestAndDoesNotExposeThePreviewUrl() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(
                """{"id":1,"result":[["http://camera/private-preview.jpg"]]}"""
            ))
            val request = SonyRemoteApi.capture(SonyCapture.PHOTO).newBuilder()
                .url(server.url("/sony/camera"))
                .build()

            val delivery = OkHttpClient().newCall(request).execute().use(SonyRemoteApi::delivery)
            assertEquals(TargetDelivery.State.ACKNOWLEDGED, delivery.state)
            assertEquals("Sony accepted the command. Check the camera for the result.", delivery.detail)
            assertEquals(1, server.requestCount)
            val received = server.takeRequest()
            assertEquals("POST", received.method)
            assertEquals("/sony/camera", received.path)
            assertEquals("actTakePicture", JsonParser.parseString(received.body.readUtf8()).asJsonObject.get("method").asString)
        }
    }

    @Test fun requestsRemoteShootingSetupOnlyWhenAdvertisedAndNeeded() {
        assertNull(SonyRemoteApi.enterShootingMode(setOf("getAvailableApiList")))
        assertNull(SonyRemoteApi.enterShootingMode(setOf("startRecMode", "actTakePicture")))
        val setup = checkNotNull(SonyRemoteApi.enterShootingMode(setOf("startRecMode", "getAvailableApiList")))
        val body = okio.Buffer()
        checkNotNull(setup.body).writeTo(body)
        assertEquals("startRecMode", JsonParser.parseString(body.readUtf8()).asJsonObject.get("method").asString)
    }

    @Test fun rejectionAndUncertainDeliveryAreReportedSeparately() {
        MockWebServer().use { server ->
            val transport = OkHttpClient()
            val request = SonyRemoteApi.capture(SonyCapture.START).newBuilder()
                .url(server.url("/sony/camera"))
                .build()
            server.enqueue(MockResponse().setBody("""{"id":1,"error":[40400,"Not available"]}"""))
            server.enqueue(MockResponse().setBody("""{"id":2,"result":[0]}"""))
            assertEquals(TargetDelivery.State.FAILED, transport.newCall(request).execute().use(SonyRemoteApi::delivery).state)
            assertEquals(TargetDelivery.State.UNKNOWN, transport.newCall(request).execute().use(SonyRemoteApi::delivery).state)
            assertEquals(2, server.requestCount)
        }
    }
}
