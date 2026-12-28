package com.alforjadigital.ultimatevideoeditor.ui.editor.library

import com.alforjadigital.ultimatevideoeditor.R
import com.alforjadigital.ultimatevideoeditor.data.MediaCaches
import com.alforjadigital.ultimatevideoeditor.data.MissingMedia
import com.alforjadigital.ultimatevideoeditor.domain.EditCommand
import com.alforjadigital.ultimatevideoeditor.domain.GroupDelete
import com.alforjadigital.ultimatevideoeditor.ui.editor.*
import com.alforjadigital.ultimatevideoeditor.ui.editor.interchange.InterchangeHandler
import com.alforjadigital.ultimatevideoeditor.ui.editor.playback.PlaybackController
import com.alforjadigital.ultimatevideoeditor.ui.editor.timeline.SelectionHandler
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.usageCounts
import com.alforjadigital.ultimatevideoeditor.ui.library.Library
import com.alforjadigital.ultimatevideoeditor.ui.library.LibraryQuery
import com.alforjadigital.ultimatevideoeditor.ui.text.UiText

/**
 * The media library sheet: searching and filtering, tags and notes, removing files that nothing uses, and finding where a file is used on the
 * timeline. Exports to other tools start here (the bundle dialog) and are carried out by the interchange handler.
 */
internal class LibraryHandler(
    host: EditorHost,
    private val mediaCaches: MediaCaches,
    private val playback: PlaybackController,
    private val interchangeExport: InterchangeHandler,
    private val selection: SelectionHandler,
) : EditorHost by host {

    fun libraryIntent(intent: LibraryIntent) {
        when (intent) {
            is LibraryIntent.Open -> reduce { copy(library = library.copy(open = true, highlightAssetId = intent.assetId)) }
            LibraryIntent.Close -> reduce { copy(library = library.copy(open = false, highlightAssetId = null)) }
            LibraryIntent.RevealSelectedInLibrary -> {
                val clipId = state.value.selectedClipId
                val assetId = clipId?.let { Library.assetOfClip(history.timeline, it) }
                if (clipId != null && assetId == null) emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_a_title_or_sticker_has)))
                reduce { copy(library = library.copy(open = true, highlightAssetId = assetId, query = if (assetId != null) LibraryQuery() else library.query)) }
            }
            is LibraryIntent.QueryChanged -> reduce { copy(library = library.copy(query = library.query.copy(text = intent.text))) }
            is LibraryIntent.FilterSelected -> reduce { copy(library = library.copy(query = library.query.copy(filter = intent.filter))) }
            is LibraryIntent.TagSelected -> reduce { copy(library = library.copy(query = library.query.copy(tag = intent.tag))) }
            is LibraryIntent.EditAsset -> {
                val asset = state.value.assets.firstOrNull { it.id == intent.assetId } ?: return
                val draft = AssetEditDraft(asset.id, MissingMedia.nameOf(asset), asset.tags.joinToString(", "), asset.note.orEmpty())
                reduce { copy(library = library.copy(editing = draft)) }
            }
            is LibraryIntent.TagsChanged -> reduce { copy(library = library.copy(editing = library.editing?.copy(tags = intent.text))) }
            is LibraryIntent.NoteChanged -> reduce { copy(library = library.copy(editing = library.editing?.copy(note = intent.text.take(Library.MAX_NOTE_LENGTH)))) }
            LibraryIntent.ConfirmAssetEdit -> confirmAssetEdit()
            LibraryIntent.DismissAssetEdit -> reduce { copy(library = library.copy(editing = null)) }
            is LibraryIntent.AskRemoveAsset -> askRemove(intent.assetId)
            LibraryIntent.ConfirmRemoveAsset -> confirmRemove()
            LibraryIntent.DismissRemoveAsset -> reduce { copy(library = library.copy(confirmRemove = null)) }
            LibraryIntent.AskDeleteUnused -> askDeleteUnused()
            LibraryIntent.ConfirmDeleteUnused -> confirmDeleteUnused()
            LibraryIntent.DismissDeleteUnused -> reduce { copy(library = library.copy(confirmDeleteUnused = null)) }
            is LibraryIntent.FindInTimeline -> findInTimeline(intent.assetId)
            is LibraryIntent.RequestExport -> interchangeExport.requestExport(intent.kind)
            is LibraryIntent.ExportTo -> interchangeExport.exportTo(intent.kind, intent.uri)
            is LibraryIntent.BundleChoiceChanged ->
                reduce { copy(library = library.copy(bundleDraft = library.bundleDraft?.copy(choice = intent.choice))) }
            LibraryIntent.DismissBundleExport -> reduce { copy(library = library.copy(bundleDraft = null)) }
            LibraryIntent.ConfirmBundleExport -> interchangeExport.confirmBundleExport()
        }
    }

    /** Tags and notes belong to the library, like its order: saved with the project, not part of the undo history. */
    private fun confirmAssetEdit() {
        val draft = state.value.library.editing ?: return
        var assets = Library.withTags(state.value.assets, draft.assetId, Library.parseTags(draft.tags))
        assets = Library.withNote(assets, draft.assetId, draft.note)
        reduce { copy(assets = assets, library = library.copy(editing = null)) }
        scheduleSave()
    }

    /**
     * How many uses each file has anywhere the user could still get back to: the timeline, every state in the
     * undo and redo history, and the clipboard. Cleaning up must not remove a file that an undo would need.
     */
    private fun protectedUsage(): Map<String, Int> {
        val counts = HashMap<String, Int>()
        for (timeline in history.reachableTimelines()) {
            for ((id, n) in usageCounts(timeline)) counts[id] = maxOf(counts[id] ?: 0, n)
        }
        selection.clipboardAssetIds().forEach { counts[it] = maxOf(counts[it] ?: 0, 1) }
        return counts
    }

    private fun askDeleteUnused() {
        val removable = Library.unused(state.value.shownAssets, usageCounts(history.timeline))
        if (removable.isEmpty()) {
            emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_every_file_in_the_library)))
            return
        }
        reduce { copy(library = library.copy(confirmDeleteUnused = removable.size)) }
    }

    private fun confirmDeleteUnused() {
        val removable = Library.unused(state.value.shownAssets, usageCounts(history.timeline)).map { it.id }.toSet()
        reduce { copy(library = library.copy(confirmDeleteUnused = null)) }
        if (removable.isEmpty()) return
        forget(removable)
        emit(EditorEffect.ShowMessage(UiText.plural(R.plurals.ed_vm_removed_unused, removable.size)))
    }

    private fun clipsOf(assetId: String): List<String> =
        history.timeline.tracks.flatMap { track -> track.clips.filter { it.assetId == assetId }.map { it.id } }

    private fun askRemove(assetId: String) {
        val asset = state.value.shownAssets.firstOrNull { it.id == assetId } ?: return
        reduce { copy(library = library.copy(confirmRemove = AssetRemoval(asset.id, MissingMedia.nameOf(asset), clipsOf(asset.id).size, asset.id in state.value.missingMedia))) }
    }

    /** Deletes the file's clips as one undo step, then takes the file out of the project. */
    private fun confirmRemove() {
        val removal = state.value.library.confirmRemove ?: return
        reduce { copy(library = library.copy(confirmRemove = null)) }
        val clips = clipsOf(removal.assetId)
        when {
            clips.size > 1 -> if (!execute(GroupDelete(clips))) return
            clips.size == 1 -> if (!execute(EditCommand.DeleteClip(clips.single()))) return
        }
        forget(setOf(removal.assetId))
        emit(
            EditorEffect.ShowMessage(
                if (clips.isEmpty()) UiText.res(R.string.ed_vm_removed_file, removal.name)
                else UiText.plural(R.plurals.ed_vm_removed_file_and_clips, clips.size, removal.name, clips.size),
            ),
        )
    }

    /**
     * Takes [ids] out of the project. A file an undo, a redo or the clipboard could still need is only hidden ([EditorState.removedAssetIds]):
     * it is not saved and comes back if an undo puts one of its clips back. The others leave the library at once, with their caches.
     */
    private fun forget(ids: Set<String>) {
        val needed = protectedUsage().keys
        val gone = ids - needed
        reduce {
            copy(
                assets = assets.filter { it.id !in gone },
                removedAssetIds = (removedAssetIds + ids) - gone,
                // A hidden file keeps its problem: an undo that brings it back must show it missing again.
                missingMedia = missingMedia - gone,
            )
        }
        gone.forEach { mediaCaches.invalidate(it) }
        scheduleSave()
    }

    private fun findInTimeline(assetId: String) {
        val timeline = history.timeline
        val uses = Library.uses(timeline, assetId, state.value.fps)
        val use = Library.nextUse(uses, state.value.playhead.value)
        if (use == null) {
            emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_that_file_is_not_used)))
            return
        }
        val trackId = timeline.trackOfClip(use.clipId)?.id
        playback.seekTo(use.startFrame)
        reduce {
            copy(
                selectedClipId = use.clipId,
                selectedClipIds = emptySet(),
                selectedTrackId = trackId ?: selectedTrackId,
                library = library.copy(open = false),
            )
        }
        val position = uses.indexOf(use) + 1
        emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_use_of_choose_find_in, position, uses.size, use.trackLabel)))
    }
}
