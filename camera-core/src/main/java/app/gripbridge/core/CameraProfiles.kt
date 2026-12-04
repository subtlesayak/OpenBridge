package app.gripbridge.core

/** Model identity is the authorization ID, never the legacy product/version text. */
data class CameraProfile(val id: Int, val name: String, val controlsEnabled: Boolean, val videoMode: Int, val photoMode: Int, val modeAckAliases: Set<Int> = emptySet(), val supportsWifiGallery: Boolean = false)
object CameraProfiles {
    val all: List<CameraProfile> = listOf(
        CameraProfile(0xFF33,"Osmo Action 4",true,1,5,setOf(3)),
        CameraProfile(0xFF44,"Osmo Action 5 Pro",true,1,5),
        CameraProfile(0xFF55,"Osmo Action 6",true,1,5,setOf(3),supportsWifiGallery=true),
        CameraProfile(0xFF66,"Osmo 360",true,0x38,0x3F),
    )
    fun find(deviceId: Long): CameraProfile? {
        // DJI's Action 4 Mode Switch example carries the model in the upper word.
        val model = if (deviceId == 0xFF330000L) 0xFF33 else deviceId.toInt() and 0xFFFF
        return all.firstOrNull { it.id == model }
    }
}
