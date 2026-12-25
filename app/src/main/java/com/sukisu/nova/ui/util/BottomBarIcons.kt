package com.sukisu.nova.ui.util

/**
 * The four tabs that can carry a custom bottom bar icon image.
 *
 * [key] is the stable identifier used by the settings store and by theme packages
 * (`bottom_bar_icon_<key>` entries), so it must not be renamed.
 */
enum class BottomBarIconSlot(val key: String) {
    Home("home"),
    SuperUser("superuser"),
    Module("module"),
    Setting("setting"),
    ;

    companion object {
        /**
         * `shell` / `status` are accepted as legacy aliases used by older theme packages
         * and by the previous Miuix destination keys; everything is stored canonically
         * under [key] so Material, Miuix and theme exports all read the same slot.
         */
        fun fromKey(key: String): BottomBarIconSlot? = when (key) {
            "home" -> Home
            "superuser", "shell" -> SuperUser
            "module", "status" -> Module
            "setting" -> Setting
            else -> null
        }
    }
}
