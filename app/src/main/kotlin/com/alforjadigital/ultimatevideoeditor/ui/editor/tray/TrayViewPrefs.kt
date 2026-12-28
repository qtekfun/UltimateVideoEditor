package com.alforjadigital.ultimatevideoeditor.ui.editor.tray

import android.content.SharedPreferences

/** The tray's view (grid or list, and the tile size) is the person's habit, so it is kept across projects and launches. */
internal class TrayViewPrefs(private val prefs: SharedPreferences) {
    fun restore(state: TrayState): TrayState = state.copy(
        layout = TrayLayout.entries.firstOrNull { it.name == prefs.getString(KEY_LAYOUT, null) } ?: state.layout,
        tileSize = TileSize.parse(prefs.getString(KEY_SIZE, null)),
    )

    fun save(state: TrayState) {
        prefs.edit().putString(KEY_LAYOUT, state.layout.name).putString(KEY_SIZE, state.tileSize.name).apply()
    }

    companion object {
        const val FILE = "uveditor_tray"
        private const val KEY_LAYOUT = "view_layout"
        private const val KEY_SIZE = "view_tile_size"
    }
}
