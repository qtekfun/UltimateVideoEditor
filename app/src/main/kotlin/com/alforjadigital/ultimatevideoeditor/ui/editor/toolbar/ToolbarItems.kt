package com.alforjadigital.ultimatevideoeditor.ui.editor.toolbar

import com.alforjadigital.ultimatevideoeditor.R
import androidx.annotation.StringRes

/**
 * Every item of the editor's main tool row, in the DEFAULT order (the declaration order). [id] is what is saved, so it never
 * changes once released; [label] is the name shown in the toolbar settings. [mandatory] items cannot be hidden.
 * A new button is added here at the place it should have by default; saved orders pick it up (see [ToolbarOrder.parse]).
 */
enum class ToolbarItem(val id: String, @StringRes val labelRes: Int, val mandatory: Boolean = false) {
    IMPORT("import", R.string.ed_2a_tool_import),
    SPLIT("split", R.string.ed_2a_tool_split, mandatory = true),
    DETACH_AUDIO("detach-audio", R.string.ed_2a_tool_detach_audio),
    CLIP_VOLUME("clip-volume", R.string.ed_clipvol_tool),
    VOICE_OVER("voice-over", R.string.ed_2a_tool_voice_over),
    DELETE("delete",R.string.common_delete, mandatory = true),
    MARKER("marker", R.string.ed_2a_tool_marker),
    DUPLICATE("duplicate", R.string.common_duplicate),
    FLAG_LIST("flag-list", R.string.flags_menu_list),
    SELECT_MODE("select-mode", R.string.ed_2a_tool_select_mode),
    CLOSE_GAP("close-gap", R.string.ed_2a_tool_close_gap),
    DROP_MODE("drop-mode", R.string.drop_mode_tool),
    TITLE("title", R.string.ed_2a_tool_title),
    CAPTIONS("captions", R.string.ed_2a_tool_captions),
    STICKERS("stickers", R.string.ed_2a_tool_stickers),
    QUICK_EDITS("quick-edits", R.string.ed_2a_tool_quick_edits),
    LIBRARY("library", R.string.ed_2a_tool_library),
    PROXY("proxy", R.string.ed_2a_tool_proxy),
    MIXER("mixer", R.string.ed_2a_tool_mixer),
    MULTICAM("multicam", R.string.ed_2a_tool_multicam),
    SCOPES("scopes", R.string.ed_2a_tool_scopes),
    TRANSITION("transition", R.string.ed_2a_tool_transition),
    ADJUST("adjust", R.string.ed_2a_tool_adjust),
    TRACK_CONTROLS("track-controls", R.string.ed_2a_tool_track_controls),
    CANVAS("canvas", R.string.ed_2a_tool_canvas),
    SAFE_ZONE("safe-zone", R.string.ed_2a_tool_safe_zone),
    ;

    companion object {
        /** Ids of buttons that were merged into another; a saved order naming one gets the button it became. */
        private val merged = mapOf("templates" to "title")

        fun byId(id: String): ToolbarItem? = (merged[id] ?: id).let { key -> entries.firstOrNull { it.id == key } }
    }
}
