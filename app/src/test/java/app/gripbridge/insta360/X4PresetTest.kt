package app.gripbridge.insta360

import app.gripbridge.core.ShootingMode
import app.gripbridge.remote.PortableRemoteProfile
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class X4PresetTest {
    @Test fun videoResolutionUsesReportedFormatTuples() {
        val format = """{"type":"mp4","width":5760,"height":2880,"frameRate":60}"""
        val unreportedFormat = """{"type":"mp4","width":7680,"height":3840,"frameRate":60}"""
        val options = JsonParser.parseString("""{"fileFormat":$format,"fileFormatSupport":[$format]}""").asJsonObject
        val choices = X4Option.FORMAT.choices(options)
        assertEquals(1, choices.size)
        assertTrue(X4Option.FORMAT.read(JsonParser.parseString(format)) in choices)
        assertFalse(X4Option.FORMAT.read(JsonParser.parseString(unreportedFormat)) in choices)
        options.remove("fileFormat")
        assertTrue(X4Option.FORMAT.choices(options).isEmpty())
    }

    @Test fun malformedAndInconsistentOptionsAreRejected() {
        assertNull(X4Preset.decode("""{"mode":"PHOTO","settings":{"FORMAT":"4K"}}"""))
        assertNull(X4Preset.decode("""{"mode":"VIDEO","settings":{"TIMELAPSE_INTERVAL":2}}"""))
        assertNull(X4Preset.decode("""{"mode":"PHOTO","settings":{"captureMode":"video"}}"""))
        assertNull(X4Preset.decode("""{"mode":"PHOTO","settings":{"ISO":"400"}}"""))
    }

    @Test fun presetTransfersWithoutCameraIdentityAndNeitherBecomesACapture() {
        val id = "01234567-89ab-cdef-0123-456789abcdef"
        val prefix = "take_$id"
        val preset = X4Preset(ShootingMode.PHOTO, mapOf(X4Option.DELAY to JsonPrimitive(5))).encode()
        val settings = mapOf("take_custom_ids" to id, "${prefix}_name" to "Delayed photo setup",
            "${prefix}_camera_enabled" to true, "${prefix}_camera_photo" to true,
            "${prefix}_camera_target" to "insta360-x4:fixture", "${prefix}_x4_preset" to preset)
        val encoded = PortableRemoteProfile.encode("X4 presets", settings)
        assertTrue(encoded.decodeToString().contains("format=opengrip-profile-17"))
        assertFalse(encoded.decodeToString().contains("insta360-x4:fixture"))
        val decoded = PortableRemoteProfile.decode(encoded.inputStream()).settings
        assertEquals(preset, decoded["${prefix}_x4_preset"])
        assertEquals("reassign", decoded["${prefix}_camera_target"])
        assertFalse("${prefix}_camera_photo" in decoded)
        val invalid = PortableRemoteProfile.encode("Invalid X4 preset", settings + ("${prefix}_x4_preset" to "{}"))
        assertEquals(false, PortableRemoteProfile.decode(invalid.inputStream()).settings["${prefix}_camera_enabled"])
    }
}
