package app.gripbridge.interop

import android.content.SharedPreferences

/** Verified camera bookmarks store labels and hashed device references, never Wi-Fi credentials. */
internal class WifiCameraBookmarks(private val preferences: SharedPreferences) {
    fun remember(kind: WifiCameraKind, key: String, label: String, operations: Set<CameraOperation>) {
        val prefix = "${kind.name}:${kind.ref(key).localId}"
        val controlIds = operations.mapTo(mutableSetOf(), CameraOperation::name)
        if (preferences.getString("$prefix.label", null) == label &&
            preferences.getStringSet("$prefix.actions", emptySet()) == controlIds) return
        preferences.edit().putString("$prefix.label", label).putStringSet("$prefix.actions", controlIds).apply()
    }

    fun forget(kind: WifiCameraKind) {
        val edit = preferences.edit()
        preferences.all.keys.filter { it.startsWith("${kind.name}:") }.forEach(edit::remove)
        edit.apply()
    }

    fun snapshot(): List<DeviceRegistration> {
        val values = preferences.all
        return values.mapNotNull { (key, value) ->
            val label = value as? String ?: return@mapNotNull null
            if (!key.endsWith(".label")) return@mapNotNull null
            val kind = WifiCameraKind.entries.firstOrNull { key.startsWith("${it.name}:") } ?: return@mapNotNull null
            val ref = DeviceRef(kind.adapter, key.substringAfter(':').removeSuffix(".label"))
            val ids = values[key.removeSuffix(".label") + ".actions"] as? Set<*> ?: emptySet<Any>()
            val capabilities = CameraOperation.entries.filter { it.name in ids }.map { ActionCapability(it.action, it.label, requiresConfiguration = it == CameraOperation.PRESET) }
            DeviceRegistration(ref, label, DeviceCapabilities(actions = capabilities))
        }.sortedBy { it.ref.localId }
    }
}
