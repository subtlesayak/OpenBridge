package app.gripbridge.insta360

import android.os.SystemClock
import app.gripbridge.core.MacroStepPolicy
import app.gripbridge.core.ShootingMode
import app.gripbridge.core.TakeMacroRunner
import app.gripbridge.core.TargetDelivery
import com.google.gson.JsonPrimitive
import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Test

class X4OperationProbe {
    @Test fun wrongIdentityBlocksCommands() {
        val fixture = Fixture("info" to """{"model":"X4","serialNumber":"another-camera"}""")
        val result = fixture.operation().deliver(key, "Confirmed") { it.capture("camera.takePicture") }

        check(result.state == TargetDelivery.State.FAILED)
        check(fixture.requests == listOf("info"))
    }

    @Test fun lostCaptureStatusFollowsTheStepFailurePolicyWithoutRetakingThePhoto() {
        for (continueOnFailure in listOf(false, true)) {
            val fixture = Fixture(
                "info" to identity,
                "camera.takePicture" to """{"name":"camera.takePicture","id":"fixture-job","state":"inProgress"}""",
                "commands/status" to null,
            )
            var downstream = 0
            var success = false
            val runner = TakeMacroRunner(SystemClock::elapsedRealtime) {}
            val camera = TakeMacroRunner.Step("Insta360 X4", MacroStepPolicy(5, continueOnFailure)) { deadline, finish ->
                finish(fixture.operation(deadline).deliver(key, "Confirmed") { it.capture("camera.takePicture") })
            }
            val speaker = TakeMacroRunner.Step("Computer media", MacroStepPolicy(5)) { _, finish ->
                downstream++
                finish(TargetDelivery.sent("Play requested."))
            }

            check(runner.start("Photo and music", listOf(camera, speaker), onSuccess = { success = true }))
            runner.tick()

            check(runner.summary.contains("Unconfirmed"))
            check(runner.summary.contains("Check the camera"))
            check(downstream == if (continueOnFailure) 1 else 0)
            check(!success)
            check(fixture.requests == listOf("info", "camera.takePicture", "commands/status"))
        }
    }

    @Test fun optionRejectionAfterChangingModeLeavesPresetUnconfirmed() {
        val fixture = Fixture(
            "info" to identity,
            "state" to """{"state":{}}""",
            "camera.getOptions" to """{"results":{"options":{"captureMode":"image"}}}""",
            "camera.setOptions" to """{"name":"camera.setOptions","state":"done"}""",
            "camera.getOptions" to """{"results":{"options":{"captureMode":"video"}}}""",
            "camera.getOptions" to """{"results":{"options":{"_videoType":"normal","_videoTypeSupport":["normal","timelapse"]}}}""",
            "camera.setOptions" to """{"name":"camera.setOptions","state":"error","error":{"code":"invalidParameterValue"}}""",
        )
        val preset = X4Preset(ShootingMode.VIDEO, mapOf(X4Option.VIDEO_TYPE to JsonPrimitive("timelapse")))
        val result = fixture.operation().deliver(key, "Confirmed") { it.applyPreset(preset) }

        check(result.state == TargetDelivery.State.UNKNOWN)
        check(result.detail.contains("invalidParameterValue"))
        check(fixture.requests.size == 7)
    }

    @Test fun cameraRejectionOfFirstWriteIsReportedAsFailure() {
        val fixture = Fixture(
            "info" to identity,
            "camera.takePicture" to """{"name":"camera.takePicture","state":"error","error":{"code":"disabledCommand"}}""",
        )
        val result = fixture.operation().deliver(key, "Confirmed") { it.capture("camera.takePicture") }

        check(result.state == TargetDelivery.State.FAILED)
        check(result.detail.contains("disabledCommand"))
        check(fixture.requests == listOf("info", "camera.takePicture"))
    }

    private class Fixture(vararg responses: Pair<String, String?>) {
        private val pending = ArrayDeque(responses.toList())
        val requests = mutableListOf<String>()
        private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath.removePrefix("/osc/")
            val name = if (path == "commands/execute") {
                val payload = Buffer().apply { checkNotNull(request.body).writeTo(this) }.readUtf8()
                JSONObject(payload).getString("name")
            } else path
            requests += name
            val (expected, body) = pending.removeFirst()
            check(name == expected) { "Expected $expected, received $name." }
            if (body == null) throw IOException("Fixture lost its response.")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()

        fun operation(deadline: Long = SystemClock.elapsedRealtime() + 5_000) =
            Insta360Camera.Operation(client, deadline)
    }

    private companion object {
        const val identity = """{"model":"Insta360 X4","serialNumber":"fixture-x4"}"""
        const val key = Insta360Camera.PREFIX + "5241161c8eb1593cb45e55853a3ac7a412cb9d6b2173361320ea91bd9440a200"
    }
}
