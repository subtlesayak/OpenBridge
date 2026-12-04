package app.gripbridge.insta360

import app.gripbridge.core.ShootingMode
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

internal enum class X4Option(val key: String, val label: String, val mode: ShootingMode? = null) {
    VIDEO_TYPE("_videoType", "Video submode", ShootingMode.VIDEO),
    FORMAT("fileFormat", "Resolution and frame rate", ShootingMode.VIDEO),
    TIMELAPSE_RESOLUTION("_timelapseResolution", "Timelapse resolution", ShootingMode.VIDEO),
    TIMELAPSE_INTERVAL("_timelapseInterval", "Timelapse interval", ShootingMode.VIDEO),
    HDR("hdr", "Photo HDR", ShootingMode.PHOTO),
    PHOTO_STITCHING("photoStitching", "Photo stitching", ShootingMode.PHOTO),
    DELAY("exposureDelay", "Capture delay", ShootingMode.PHOTO),
    WHITE_BALANCE("whiteBalance", "White balance"),
    ISO("iso", "ISO"),
    SHUTTER("shutterSpeed", "Shutter speed");

    val supportKey get() = key + "Support"

    fun read(value: JsonElement?): JsonElement? {
        if (this == FORMAT) {
            val format = value?.takeIf(JsonElement::isJsonObject)?.asJsonObject ?: return null
            val type = format.get("type")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            if (type !in setOf("mp4", "insv")) return null
            val width = format.get("width")?.integerIn(1..16_384) ?: return null
            val height = format.get("height")?.integerIn(1..16_384) ?: return null
            val frameRate = format.get("frameRate").numberIn(1.0..300.0) ?: return null
            return JsonObject().apply {
                addProperty("type", type)
                addProperty("width", width)
                addProperty("height", height)
                addProperty("frameRate", frameRate)
            }
        }
        if (value == null || !value.isJsonPrimitive) return null
        val valid = when (this) {
            VIDEO_TYPE -> value.asString in setOf("normal", "timelapse")
            PHOTO_STITCHING -> value.asString in setOf("none", "ondevice")
            ISO -> value.integerIn(0..204_800) != null
            DELAY -> value.numberIn(0.0..120.0) != null
            SHUTTER -> value.numberIn(0.0..120.0) != null
            TIMELAPSE_INTERVAL -> value.numberIn(0.0..86_400_000.0)?.let { it > 0.0 } == true
            TIMELAPSE_RESOLUTION, HDR, WHITE_BALANCE ->
                value.asJsonPrimitive.isString && value.asString.matches(Regex("[A-Za-z0-9_-]{1,32}"))
            FORMAT -> false
        }
        return value.takeIf { valid }?.deepCopy()
    }

    fun choices(options: JsonObject): List<JsonElement> {
        if (read(options.get(key)) == null) return emptyList()
        return ((options.get(supportKey) as? JsonArray)?.mapNotNull(::read) ?: emptyList()).distinct().take(120)
    }

    fun describe(value: JsonElement?): String {
        if (value == null) return "Leave unchanged"
        return when (this) {
            FORMAT -> value.asJsonObject.let {
                "${it.get("width").asInt} × ${it.get("height").asInt} · ${it.get("frameRate").asNumber} fps · ${it.get("type").asString.uppercase()}"
            }
            DELAY, SHUTTER -> "${value.asString} s"
            ISO -> if (value.asInt == 0) "Auto" else value.asString
            PHOTO_STITCHING -> if (value.asString == "ondevice") "On camera" else "Off"
            else -> value.asString.replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
    }

    private fun JsonElement?.numberIn(range: ClosedFloatingPointRange<Double>): Double? =
        this?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble?.takeIf { it in range }

    private fun JsonElement.integerIn(range: IntRange): Int? =
        numberIn(range.first.toDouble()..range.last.toDouble())?.takeIf { it == it.toInt().toDouble() }?.toInt()
}

internal data class X4Preset(val mode: ShootingMode, val values: Map<X4Option, JsonElement>) {
    fun encode() = JsonObject().apply {
        addProperty("mode", mode.name)
        add("settings", JsonObject().apply { values.forEach { (option, value) -> add(option.name, value) } })
    }.toString()

    companion object {
        fun decode(raw: String?): X4Preset? {
            if (raw == null || raw.length > 2048) return null
            return runCatching {
                val json = JsonParser.parseString(raw).asJsonObject
                val mode = ShootingMode.valueOf(json.get("mode").asString)
                val values = json.getAsJsonObject("settings").entrySet().associate { (name, value) ->
                    val option = X4Option.valueOf(name)
                    require(option.mode == null || option.mode == mode)
                    option to requireNotNull(option.read(value))
                }
                require(values.isNotEmpty())
                require(mode == ShootingMode.VIDEO || X4Option.VIDEO_TYPE !in values)
                require(values.keys.none { it in setOf(X4Option.TIMELAPSE_INTERVAL, X4Option.TIMELAPSE_RESOLUTION) } ||
                    values[X4Option.VIDEO_TYPE]?.asString == "timelapse")
                require(X4Option.TIMELAPSE_RESOLUTION !in values || X4Option.FORMAT !in values)
                X4Preset(mode, values)
            }.getOrNull()
        }
    }
}

internal data class X4PresetChoices(
    val mode: ShootingMode,
    val values: Map<X4Option, List<JsonElement>>,
)
