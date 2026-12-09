package app.gripbridge.remote

import android.content.SharedPreferences
import app.gripbridge.interop.ProfileCatalogState
import app.gripbridge.interop.ProfileCatalogStore

/** Reads and writes the installed profile index without touching adapter settings. */
internal class ProfileCatalogPreferences(private val preferences: SharedPreferences) : ProfileCatalogStore {
    override fun read(): ProfileCatalogState {
        val values = preferences.all
        val names = buildMap {
            (values[DEFAULT_NAME] as? String)?.let { put("", it) }
            for ((key, value) in values) {
                if (key.startsWith(NAME_PREFIX) && key.length > NAME_PREFIX.length && value is String) {
                    put(key.removePrefix(NAME_PREFIX), value)
                }
            }
        }
        return ProfileCatalogState(names, values[ACTIVE] as? String)
    }

    override fun write(previous: ProfileCatalogState, next: ProfileCatalogState): Boolean {
        val before = fields(previous)
        val after = fields(next)
        val changed = (before.keys + after.keys).filter { before[it] != after[it] }
        fun edit(values: Map<String, String>) = preferences.edit().apply {
            for (key in changed) putString(key, values[key])
        }
        if (edit(after).commit()) return true

        // Android updates the process's preferences before it knows whether the disk write succeeded.
        edit(before).apply()
        return false
    }

    private fun fields(state: ProfileCatalogState) = buildMap {
        state.activeId?.let { put(ACTIVE, it) }
        for ((id, name) in state.names) put(if (id.isEmpty()) DEFAULT_NAME else NAME_PREFIX + id, name)
    }

    private companion object {
        const val NAME_PREFIX = "profile_name_"
        const val ACTIVE = "active_profile"
        const val DEFAULT_NAME = "default_profile_name"
    }
}
