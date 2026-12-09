package app.gripbridge.core

/** Values that can be supplied to Android app-launch actions. */
internal enum class PhoneShortcut(val missingValue: String) {
    APP("Choose an installed app."),
    TIMER("Enter a duration from 1 to 86,400 seconds."),
    ALARM("Enter a time in 24-hour HH:MM format."),
    WEBSITE("Enter a valid website address."),
    DIAL("Enter a valid phone number.");

    val preferenceSuffix get() = if (this == APP) APP_SETTING else VALUE_SETTING

    fun normalize(value: String): String? = when (this) {
        APP -> value.trim().takeIf { it.matches(Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")) }
        TIMER -> value.trim().toIntOrNull()?.takeIf { it in 1..86_400 }?.toString()
        ALARM -> value.trim().toIntOrNull()?.takeIf { it in 0..1439 }?.toString()
        WEBSITE -> {
            val input = value.trim()
            val url = if ("://" in input) input else "https://$input"
            val uri = runCatching { java.net.URI(url) }.getOrNull()
            url.takeIf { it.length <= 512 && uri?.scheme in setOf("https", "http") &&
                !uri?.host.isNullOrBlank() && uri?.userInfo == null }
        }
        DIAL -> value.trim().replace(Regex("[ ().-]"), "")
            .takeIf { it.matches(Regex("[+]?[0-9]{3,15}")) }
    }

    companion object {
        const val APP_SETTING = "shortcut_app"
        const val VALUE_SETTING = "phone_shortcut_value"

        fun alarmTime(value: String): String? {
            val parts = value.trim().split(':', limit = 3)
            val hour = parts.firstOrNull()?.toIntOrNull()?.takeIf { it in 0..23 }
            val minute = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..59 }
            return if (parts.size == 2 && hour != null && minute != null) (hour * 60 + minute).toString() else null
        }
    }
}
