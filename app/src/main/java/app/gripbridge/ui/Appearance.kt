package app.gripbridge.ui

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.dialog.MaterialAlertDialogBuilder

internal enum class Appearance(val label: String, val nightMode: Int) {
    SYSTEM("System", AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM),
    LIGHT("Light", AppCompatDelegate.MODE_NIGHT_NO),
    DARK("Dark", AppCompatDelegate.MODE_NIGHT_YES);

    companion object {
        private const val PREFERENCE = "appearance"
        private fun preferences(context: Context) = context.getSharedPreferences("interface", Context.MODE_PRIVATE)

        fun current(context: Context): Appearance =
            entries.firstOrNull { it.name == preferences(context).getString(PREFERENCE, null) } ?: SYSTEM

        fun choose(activity: OpenGripActivity, onChanged: (Appearance) -> Unit) {
            MaterialAlertDialogBuilder(activity).setTitle("Appearance")
                .setSingleChoiceItems(entries.map { it.label }.toTypedArray(), current(activity).ordinal) { dialog, index ->
                    val appearance = entries[index]
                    preferences(activity).edit().putString(PREFERENCE, appearance.name).apply()
                    dialog.dismiss()
                    onChanged(appearance)
                    AppCompatDelegate.setDefaultNightMode(appearance.nightMode)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }
}
