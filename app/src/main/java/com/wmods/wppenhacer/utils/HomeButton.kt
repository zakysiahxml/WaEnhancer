package com.wmods.wppenhacer.utils

import android.content.SharedPreferences
import com.wmods.wppenhacer.R

enum class HomeButton(
    val id: String,
    val title: Int,
    val icon: Int,
    private val toolbarByDefault: Boolean = true,
    val isEnabled: (SharedPreferences) -> Boolean
) {
    RESTART("restart", R.string.restart_whatsapp, R.drawable.refresh,
        isEnabled = { it.getBoolean("restartbutton", true) }),
    DND("dnd", R.string.dnd_mode_title, R.drawable.airplane_disabled,
        isEnabled = { it.getBoolean("show_dndmode", false) }),
    GHOST("ghost", R.string.ghost_mode, R.drawable.ghost_disabled,
        isEnabled = { it.getBoolean("ghostmode", true) }),
    FREEZE_LAST_SEEN("freeze_last_seen", R.string.freezelastseen_title, R.drawable.eye_enabled,
        isEnabled = { it.getBoolean("show_freezeLastSeen", true) }),
    NEW_CHAT("new_chat", R.string.new_chat, R.drawable.ic_new_chat,
        isEnabled = { it.getBoolean("newchat", true) }),
    DELETED_MESSAGES("deleted_messages", R.string.deleted_message_notification_channel, R.drawable.ic_delete,
        isEnabled = { it.getBoolean("deleted_message_capture", false) }),
    CUSTOM_PRIVACY("custom_privacy", R.string.custom_privacy, R.drawable.ic_privacy, false,
        isEnabled = { it.getString("custom_privacy_type", "0") != "0" }),
    GOOGLE_TRANSLATE("google_translate", R.string.google_translate_name, R.drawable.ic_translate, false,
        isEnabled = { it.getBoolean("google_translate", false) }),
    OPEN_WAE("open_wae", R.string.app_name, R.drawable.ic_round_settings_24, false,
        isEnabled = { it.getBoolean("open_wae", true) });

    data class Placement(val button: HomeButton, val onToolbar: Boolean)

    companion object {
        const val PREF_LAYOUT = "home_buttons_layout"

        fun readLayout(prefs: SharedPreferences): List<Placement> {
            val saved = prefs.getString(PREF_LAYOUT, null).orEmpty().split(",").mapNotNull { entry ->
                val button = entries.find { it.id == entry.substringBefore(":") }
                button?.let { Placement(it, entry.substringAfter(":") == "toolbar") }
            }.distinctBy { it.button }
            val showIcons = prefs.getBoolean("buttonaction", true)
            val missing = entries.filter { button -> saved.none { it.button == button } }
                .map { Placement(it, it.toolbarByDefault && showIcons) }
            return saved + missing
        }

        fun serialize(layout: List<Placement>): String =
            layout.joinToString(",") { "${it.button.id}:${if (it.onToolbar) "toolbar" else "menu"}" }
    }
}
