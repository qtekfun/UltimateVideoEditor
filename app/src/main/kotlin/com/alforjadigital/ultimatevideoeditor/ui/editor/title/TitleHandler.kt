package com.alforjadigital.ultimatevideoeditor.ui.editor.title

import com.alforjadigital.ultimatevideoeditor.R
import com.alforjadigital.ultimatevideoeditor.domain.AddCaptions
import com.alforjadigital.ultimatevideoeditor.domain.AddCaptionsToTrack
import com.alforjadigital.ultimatevideoeditor.domain.AddTextTemplate
import com.alforjadigital.ultimatevideoeditor.domain.Clip
import com.alforjadigital.ultimatevideoeditor.domain.ClipDeletion
import com.alforjadigital.ultimatevideoeditor.domain.EditCommand
import com.alforjadigital.ultimatevideoeditor.domain.PlaceOnFreeLane
import com.alforjadigital.ultimatevideoeditor.domain.EditResult
import com.alforjadigital.ultimatevideoeditor.domain.FrameIndex
import com.alforjadigital.ultimatevideoeditor.domain.LayerPlacement
import com.alforjadigital.ultimatevideoeditor.domain.MotionPreset
import com.alforjadigital.ultimatevideoeditor.domain.SetTitleMotion
import com.alforjadigital.ultimatevideoeditor.domain.StillKind
import com.alforjadigital.ultimatevideoeditor.domain.TextTemplate
import com.alforjadigital.ultimatevideoeditor.domain.TextTemplates
import com.alforjadigital.ultimatevideoeditor.domain.TitleContent
import com.alforjadigital.ultimatevideoeditor.domain.TitleLayerEdit
import com.alforjadigital.ultimatevideoeditor.domain.TitleMotion
import com.alforjadigital.ultimatevideoeditor.domain.Track
import com.alforjadigital.ultimatevideoeditor.domain.TrackType
import com.alforjadigital.ultimatevideoeditor.domain.captions.CAPTION_ID_PREFIX
import com.alforjadigital.ultimatevideoeditor.engine.still.StickerIds
import com.alforjadigital.ultimatevideoeditor.ui.editor.*
import com.alforjadigital.ultimatevideoeditor.ui.text.UiText

/**
 * Titles, stickers and captions on the timeline: adding them, the text and style editor (an edit in progress is shown live and committed as
 * one undo step), layer gestures on the preview, motion presets and text templates.
 */
internal class TitleHandler(
    host: EditorHost,
) : EditorHost by host {

    /** A title text/style edit in progress: shown live, committed as one undo step. */
    private class TitleSession(val clipId: String, val base: TitleContent, var content: TitleContent)

    private var titleEdit: TitleSession? = null

    /** Forgets the edit in progress without committing it (the timeline changed under it). */
    fun discard() {
        titleEdit = null
    }

    fun applyTextTemplate(templateId: String, text: String) = applyTemplate(TextTemplates.find(templateId), text)

    /** Puts [template] (a built-in or a saved preset) on the timeline at the playhead as one undo step and selects it. */
    fun applyTemplate(template: TextTemplate?, text: String) {
        if (template == null) {
            emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_that_text_template_is_not)))
            return
        }
        val fps = state.value.fps
        val frames = fps.microsToFrames((template.defaultSeconds * MICROS_PER_SECOND).toLong()).coerceAtLeast(2)
        val token = idGenerator()
        val ids = List(TextTemplates.idCount(template)) { "tpl-$token-$it" }
        val command = AddTextTemplate(
            templateId = template.id,
            template = template,
            text = text.ifBlank { template.defaultText },
            start = state.value.playhead,
            durationFrames = frames,
            canvasWidth = state.value.canvasWidth,
            canvasHeight = state.value.canvasHeight,
            fps = fps,
            ids = ids,
            preferredTrackId = state.value.selectedTrackId,
        )
        if (!execute(command)) return
        // A template is one title clip: select it so the inspector shows what the user will want to change.
        val clipId = ids[0]
        val trackId = history.timeline.trackOfClip(clipId)?.id
        reduce { copy(selectedClipId = clipId, selectedTrackId = trackId, inspectorOpen = true) }
    }

    fun addTitle(text: String = DEFAULT_TITLE_TEXT) {
        val fps = state.value.fps
        val frames = (fps.microsToFrames(TITLE_DEFAULT_MICROS)).coerceAtLeast(1)
        val clip = Clip(
            id = "title-${idGenerator()}",
            assetId = null,
            timelineStart = state.value.playhead,
            sourceIn = FrameIndex.ZERO,
            sourceOut = FrameIndex(frames),
            title = TitleContent(text.ifBlank { DEFAULT_TITLE_TEXT }),
        )
        // The selected lane when it is free at the playhead, else any free overlay lane, else a new lane on top.
        val newLane = uniqueTrackId(history.timeline.tracks, "track-v")
        if (!execute(PlaceOnFreeLane(clip, state.value.selectedTrackId, newLane))) return
        val trackId = history.timeline.trackOfClip(clip.id)?.id
        reduce { copy(selectedClipId = clip.id, selectedTrackId = trackId, inspectorOpen = true) }
    }

    fun addSticker(stickerId: String) {
        if (!StickerIds.isKnown(stickerId)) {
            emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_that_sticker_is_not_available)))
            return
        }
        val frames = state.value.fps.microsToFrames(STICKER_DEFAULT_MICROS).coerceAtLeast(1)
        val clip = Clip(
            id = "sticker-${idGenerator()}",
            assetId = stickerId,
            timelineStart = state.value.playhead,
            sourceIn = FrameIndex.ZERO,
            sourceOut = FrameIndex(frames),
            still = StillKind.STICKER,
        )
        // Same rule as titles: a free spot on the selected lane or another overlay, a new lane on top only when none is free.
        val newLane = uniqueTrackId(history.timeline.tracks, "track-v")
        if (!execute(PlaceOnFreeLane(clip, state.value.selectedTrackId, newLane))) return
        val trackId = history.timeline.trackOfClip(clip.id)?.id
        reduce { copy(selectedClipId = clip.id, selectedTrackId = trackId, inspectorOpen = true) }
    }

    fun addCaptionClips(clips: List<Clip>, intoExistingTrack: Boolean) {
        if (clips.isEmpty()) return
        // Typed captions share one caption track; an imported file gets a track of its own (one per language).
        val existing = history.timeline.tracks.firstOrNull { track ->
            track.type == TrackType.VIDEO && track.clips.isNotEmpty() && track.clips.all { it.id.startsWith(CAPTION_ID_PREFIX) }
        }
        if (intoExistingTrack && existing != null) {
            if (!execute(AddCaptionsToTrack(existing.id, clips))) return
            reduce { copy(selectedTrackId = existing.id, selectedClipId = clips.first().id) }
            return
        }
        val track = Track(uniqueTrackId(history.timeline.tracks, "track-v"), TrackType.VIDEO)
        // Captions go above everything on a lane of their own, so they never cut a title or a clip already placed.
        if (!execute(AddCaptions(track, 0, clips))) return
        reduce { copy(selectedTrackId = track.id, selectedClipId = clips.first().id) }
    }

    fun updateTitle(content: TitleContent) {
        val clipId = state.value.selectedClipId ?: return
        val clip = history.timeline.trackOfClip(clipId)?.clip(clipId) ?: return
        val base = clip.title ?: return
        // An invalid value (an empty text while typing) is not shown; the last valid one stays.
        if (content.problem() != null) return
        val session = titleEdit?.takeIf { it.clipId == clipId } ?: TitleSession(clipId, base, base).also { titleEdit = it }
        session.content = content
        val result = EditCommand.SetTitle(clipId, content).apply(history.timeline)
        if (result is EditResult.Success) reduce { copy(dragPreview = result.value) }
    }

    fun endTitleEdit(commit: Boolean) {
        val session = titleEdit ?: return
        titleEdit = null
        if (commit && session.content != session.base && execute(EditCommand.SetTitle(session.clipId, session.content))) return
        reduce { copy(dragPreview = null) }
    }

    fun selectTitleLayer(index: Int) {
        val clipId = state.value.selectedClipId
        reduce { copy(titleLayerRef = if (clipId != null && index >= 0) TitleLayerRef(clipId, index) else null) }
    }

    /** A step of a preview gesture on the selected layer of a multilayer title: moves, scales and turns just that layer. */
    fun layerGesture(step: EditorIntent.LayerGesture) {
        val ref = state.value.titleLayerRef ?: return
        val clipId = state.value.selectedClipId?.takeIf { it == ref.clipId } ?: return
        val clip = history.timeline.trackOfClip(clipId)?.clip(clipId) ?: return
        val base = titleEdit?.takeIf { it.clipId == clipId }?.content ?: clip.title ?: return
        if (!base.isLayered || ref.index !in base.layers.indices) return
        val layer = base.layers[ref.index]
        val p = layer.placement
        // Gestures are in canvas pixels; offsets are canvas fractions inside a title that the clip's own scale then enlarges.
        val clipScale = clip.transform.scaleX.coerceAtLeast(MIN_CLIP_SCALE)
        val moved = p.copy(
            offsetX = (p.offsetX + step.panX / (state.value.canvasWidth * clipScale)).coerceIn(-LayerPlacement.MAX_OFFSET, LayerPlacement.MAX_OFFSET),
            offsetY = (p.offsetY + step.panY / (state.value.canvasHeight * clipScale)).coerceIn(-LayerPlacement.MAX_OFFSET, LayerPlacement.MAX_OFFSET),
            scale = (p.scale * step.zoom).coerceIn(LayerPlacement.MIN_SCALE, LayerPlacement.MAX_SCALE),
            rotationDegrees = p.rotationDegrees + step.rotationDegrees,
        )
        updateTitle(TitleLayerEdit.replace(base, ref.index, layer.withPlacement(moved)))
    }

    /** In and out animation of the selected title as keyframes, replacing the clip's own. */
    fun applyTitleMotion(intro: MotionPreset, outro: MotionPreset) = withSelection { clipId ->
        val clip = history.timeline.trackOfClip(clipId)?.clip(clipId)
        if (clip?.title == null) {
            emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_select_a_title_first)))
            return@withSelection
        }
        val edge = state.value.fps.microsToFrames((TitleMotion.DEFAULT_EDGE_SECONDS * MICROS_PER_SECOND).toLong()).coerceAtLeast(1)
        execute(SetTitleMotion(clipId, intro, outro, edge, state.value.canvasWidth, state.value.canvasHeight))
    }
}
