package app.gripbridge

import android.provider.Settings

internal const val MAPPING_SOUND_ENABLED = "mapping_sound_enabled"
internal const val MAPPING_SOUND_URI = "mapping_sound_uri"
internal const val MAPPING_SOUND_TITLE = "mapping_sound_title"
internal const val MAPPING_SOUND_FROM_FILE = "mapping_sound_from_file"
internal const val DEFAULT_MAPPING_SOUND_LABEL = "Phone’s default notification sound"
internal val DEFAULT_MAPPING_SOUND_URI get() = Settings.System.DEFAULT_NOTIFICATION_URI
