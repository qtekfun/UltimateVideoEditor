package com.alforjadigital.ultimatevideoeditor.ui.editor

import com.alforjadigital.ultimatevideoeditor.ui.text.UiText
import com.alforjadigital.ultimatevideoeditor.R
import androidx.annotation.StringRes
import com.alforjadigital.ultimatevideoeditor.data.interchange.BundleChoice
import com.alforjadigital.ultimatevideoeditor.ui.library.BundleExportDraft
import com.alforjadigital.ultimatevideoeditor.ui.library.LibraryFilter
import com.alforjadigital.ultimatevideoeditor.ui.library.LibraryQuery

/** What the media library sheet is showing; pure data, the files themselves are `EditorState.assets`. */
data class LibraryUiState(
    val open: Boolean = false,
    val query: LibraryQuery = LibraryQuery(),
    /** A file to bring into view and mark (opened from a selected clip, or after "find in library"). */
    val highlightAssetId: String? = null,
    /** The tags and note dialog of one file, or null when closed. */
    val editing: AssetEditDraft? = null,
    /** The "remove the files nothing uses" confirmation, with how many it would remove. */
    val confirmDeleteUnused: Int? = null,
    /** The "remove this file from the project" confirmation, or null when closed. */
    val confirmRemove: AssetRemoval? = null,
    /** An export in progress ("Writing the bundle…"), or null when idle. */
    val busy: UiText? = null,
    /** The dialog that asks what a project bundle should hold (media files, LUTs, fonts), or null when closed. */
    val bundleDraft: BundleExportDraft? = null,
)

/**
 * One file about to be removed from the project, with how many clips on the timeline go with it. [missing] when the file can no
 * longer be read: the dialog then also offers to relink it (a tap on a missing tray tile opens it).
 */
data class AssetRemoval(val assetId: String, val name: String, val clips: Int, val missing: Boolean = false)

/** The tags (comma separated) and the note being typed for one library file. */
data class AssetEditDraft(val assetId: String, val name: String, val tags: String, val note: String)

/** The ways a project can leave the app besides the movie export. */
enum class InterchangeKind(@StringRes val labelRes: Int, @StringRes val busyRes: Int, val mime: String, val extension: String) {
    // A generic type keeps the name as suggested: with a specific one Android appends its own extension
    // (".uvbundle.zip", ".fcpxml.xml"), which other tools would not recognise.
    BUNDLE(R.string.ed_s3_ic_bundle, R.string.ed_s3_writing_bundle, INTERCHANGE_MIME, "uvbundle"),
    BUNDLE_WITH_MEDIA(R.string.ed_s3_ic_bundle_media, R.string.ed_s3_writing_bundle, INTERCHANGE_MIME, "uvbundle"),
    EDL(R.string.ed_s3_ic_edl, R.string.ed_s3_writing_edl, INTERCHANGE_MIME, "edl"),
    FCPXML(R.string.ed_s3_ic_fcpxml, R.string.ed_s3_writing_fcpxml, INTERCHANGE_MIME, "fcpxml"),
}

/** The type used when asking for a file to write, so the picker keeps the suggested name. */
const val INTERCHANGE_MIME = "application/octet-stream"

/** An EDL of several tracks is a zip of the files, and a zip is named as such. */
const val ZIP_MIME = "application/zip"

/** The media library (tags, notes, usage, cleanup), marker notes, and exports to other tools. */
sealed interface LibraryIntent : EditorIntent {
    /** Opens the sheet; [assetId] is brought into view and marked. */
    data class Open(val assetId: String? = null) : LibraryIntent
    data object Close : LibraryIntent

    /** Opens the sheet on the file the selected clip reads (find in library). */
    data object RevealSelectedInLibrary : LibraryIntent

    data class QueryChanged(val text: String) : LibraryIntent
    data class FilterSelected(val filter: LibraryFilter) : LibraryIntent
    data class TagSelected(val tag: String?) : LibraryIntent

    data class EditAsset(val assetId: String) : LibraryIntent
    data class TagsChanged(val text: String) : LibraryIntent
    data class NoteChanged(val text: String) : LibraryIntent
    data object ConfirmAssetEdit : LibraryIntent
    data object DismissAssetEdit : LibraryIntent

    /** Removes one file from the project, with its clips (one undo step), after a confirmation. */
    data class AskRemoveAsset(val assetId: String) : LibraryIntent
    data object ConfirmRemoveAsset : LibraryIntent
    data object DismissRemoveAsset : LibraryIntent

    data object AskDeleteUnused : LibraryIntent
    data object ConfirmDeleteUnused : LibraryIntent
    data object DismissDeleteUnused : LibraryIntent

    /** Selects the next clip on the timeline that uses [assetId] and moves the playhead there; again steps to the one after. */
    data class FindInTimeline(val assetId: String) : LibraryIntent

    /**
     * Asks the screen for a place to write the export (the document picker); [ExportTo] follows. A bundle first
     * opens the dialog that asks what goes in; the picker comes after [ConfirmBundleExport].
     */
    data class RequestExport(val kind: InterchangeKind) : LibraryIntent
    data class ExportTo(val kind: InterchangeKind, val uri: String) : LibraryIntent

    data class BundleChoiceChanged(val choice: BundleChoice) : LibraryIntent
    data object ConfirmBundleExport : LibraryIntent
    data object DismissBundleExport : LibraryIntent
}
