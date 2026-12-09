package app.gripbridge.sony

import app.gripbridge.core.TargetDelivery
import app.gripbridge.core.PadAction
import app.gripbridge.core.TakeMacroSettings
import app.gripbridge.interop.CameraOperation
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Older profiles used the DJI mode-aware action name for Sony's photo-only command. */
internal fun PadAction.withSonyPhotoMapping(target: String?): PadAction =
    if (this == PadAction.SHUTTER && target?.startsWith(SONY_CAMERA_PREFIX) == true) PadAction.TAKE_PHOTO else this

internal enum class SonyCapture(val method: String, val label: String, val operation: CameraOperation) {
    PHOTO("actTakePicture", "Photo shutter", CameraOperation.PHOTO),
    START("startMovieRec", "Start recording", CameraOperation.START),
    STOP("stopMovieRec", "Stop recording", CameraOperation.STOP),
}

internal fun TakeMacroSettings.sonyCapture(): SonyCapture? = when {
    !cameraEnabled || shootingMode != null || x4Preset != null -> null
    cameraPhoto -> SonyCapture.PHOTO
    recording -> SonyCapture.START
    else -> SonyCapture.STOP
}

internal object SonyRemoteApi {
    const val ADDRESS = "192.168.122.1"
    private const val ENDPOINT = "http://$ADDRESS:10000/sony/camera"
    private const val MAX_REPLY = 32_768L

    fun capabilities(): Request = request("getAvailableApiList")

    fun enterShootingMode(methods: Set<String>): Request? =
        if ("startRecMode" in methods && SonyCapture.entries.none { it.method in methods }) request("startRecMode") else null

    fun capture(action: SonyCapture): Request = request(action.method)

    fun cameraFunction(methods: Set<String>): Request? = when {
        "getCameraFunction" in methods -> request("getCameraFunction")
        "getEvent" in methods -> request("getEvent", "[false]")
        else -> null
    }

    fun cameraFunction(response: Response): String? =
        readReply(response)?.let(::sonyCameraFunction)

    private fun request(method: String, parameters: String = "[]"): Request {
        val json = """{"method":"$method","params":$parameters,"id":1,"version":"1.0"}"""
        return Request.Builder().url(ENDPOINT).post(json.toRequestBody("application/json".toMediaType())).build()
    }

    fun methods(response: Response): Set<String> =
        readReply(response)?.let(::sonyControlMethods).orEmpty()

    fun delivery(response: Response): TargetDelivery {
        val reply = readReply(response)?.let(::sonyResponse)
        return when {
            reply?.has("error") == true -> TargetDelivery.failed("Sony rejected the command in the current camera state.")
            reply?.get("result")?.isJsonArray == true ->
                TargetDelivery(TargetDelivery.State.ACKNOWLEDGED, "Sony accepted the command. Check the camera for the result.")
            else -> TargetDelivery(TargetDelivery.State.UNKNOWN, "Sony returned no usable command response.")
        }
    }

    private fun readReply(response: Response): String? = runCatching {
        if (!response.isSuccessful) return null
        val body = response.peekBody(MAX_REPLY + 1)
        if (body.contentLength() <= MAX_REPLY) body.string() else null
    }.getOrNull()
}

private fun sonyResponse(raw: String): JsonObject? = runCatching {
    JsonParser.parseString(raw).asJsonObject.takeIf { it.get("id")?.asInt == 1 }
}.getOrNull()

internal fun sonyControlMethods(raw: String): Set<String> = runCatching {
    val reply = sonyResponse(raw)?.takeUnless { it.has("error") } ?: return emptySet()
    reply.getAsJsonArray("result")[0].asJsonArray.mapNotNull { value ->
        value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    }.toSet()
}.getOrDefault(emptySet())

internal fun sonyCameraFunction(raw: String): String? = runCatching {
    val reply = sonyResponse(raw)?.takeUnless { it.has("error") } ?: return null
    val result = reply.getAsJsonArray("result")
    val function = if (result.size() == 1 && result[0].isJsonPrimitive) {
        result[0].asString
    } else {
        result.firstOrNull {
            it.isJsonObject && it.asJsonObject.get("type")?.let { type ->
                type.isJsonPrimitive && type.asString == "cameraFunction"
            } == true
        }?.asJsonObject?.get("currentCameraFunction")?.asString
    }
    function?.takeIf { it == "Remote Shooting" || it == "Contents Transfer" }
}.getOrNull()
