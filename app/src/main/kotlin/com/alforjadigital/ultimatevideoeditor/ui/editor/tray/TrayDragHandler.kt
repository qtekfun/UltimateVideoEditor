package com.alforjadigital.ultimatevideoeditor.ui.editor.tray

import com.alforjadigital.ultimatevideoeditor.R
import com.alforjadigital.ultimatevideoeditor.data.MediaImportException
import com.alforjadigital.ultimatevideoeditor.data.MissingMedia
import com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto
import com.alforjadigital.ultimatevideoeditor.domain.Clip
import com.alforjadigital.ultimatevideoeditor.domain.DropAim
import com.alforjadigital.ultimatevideoeditor.domain.DropDecision
import com.alforjadigital.ultimatevideoeditor.domain.DropHint
import com.alforjadigital.ultimatevideoeditor.domain.DropKind
import com.alforjadigital.ultimatevideoeditor.domain.DropPlan
import com.alforjadigital.ultimatevideoeditor.domain.DropSequence
import com.alforjadigital.ultimatevideoeditor.domain.DropTarget
import com.alforjadigital.ultimatevideoeditor.domain.EditCommand
import com.alforjadigital.ultimatevideoeditor.domain.EditResult
import com.alforjadigital.ultimatevideoeditor.domain.FrameIndex
import com.alforjadigital.ultimatevideoeditor.domain.SnapGuides
import com.alforjadigital.ultimatevideoeditor.domain.Timeline
import com.alforjadigital.ultimatevideoeditor.domain.TimelineOps
import com.alforjadigital.ultimatevideoeditor.domain.Track
import com.alforjadigital.ultimatevideoeditor.domain.TrackType
import com.alforjadigital.ultimatevideoeditor.ui.editor.*
import com.alforjadigital.ultimatevideoeditor.ui.editor.timeline.TimelineDragHandler
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.AssetKind
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.MediaImportHandler
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.PlacementHandler
import com.alforjadigital.ultimatevideoeditor.ui.text.UiText
import com.alforjadigital.ultimatevideoeditor.ui.text.reasonOf
import kotlinx.coroutines.launch

/**
 * Dragging media that is not on the timeline yet, from the tray or from another app, onto the canvas: the lane it would land on, the guide line, the
 * drop hint, and the placement on release.
 */
internal class TrayDragHandler(
    host: EditorHost,
    private val timelineDrag: TimelineDragHandler,
    private val placement: PlacementHandler,
    private val mediaImport: MediaImportHandler,
) : EditorHost by host {

    /**
     * A drag of media that is not on the timeline yet: [clip] is the clip a release would create ([type] is
     * the kind of lane it needs). [assetId] is null while files from another app are only hovering. With several picked assets
     * carried together, [row] holds their clips in order and [clip] is a stand-in as long as all of them, which is what the drop is
     * decided for; the release places the row ([DropSequence]).
     */
    private class TrayDragSession(val assetId: String?, val clip: Clip, val type: TrackType, val row: List<Clip> = emptyList()) {
        var target: DropTarget? = null
        var latch = NewLaneLatch()
        var command: EditCommand? = null
        var decision: DropDecision? = null
    }

    private var trayDrag: TrayDragSession? = null

    fun trayDragStart(assetId: String, assetIds: List<String> = emptyList()) {
        endStaleDrags(tray = true)
        if (assetIds.size > 1) {
            groupDragStart(assetId, assetIds)
            return
        }
        val asset = state.value.assets.firstOrNull { it.id == assetId }
        if (asset == null) {
            emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_that_media_is_no_longer)))
            return
        }
        if (asset.id in state.value.missingMedia) {
            emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_is_missing_relink_it_first, MissingMedia.nameOf(asset))))
            return
        }
        val (clip, type) = placement.newClipFor(asset) ?: return
        begin(TrayDragSession(asset.id, clip, type))
    }

    /**
     * Several picked assets carried together. Those of the grabbed one's kind (video and photos, or sound) go, in the order they were
     * picked; missing or unknown ones are left out with a message.
     */
    private fun groupDragStart(grabbed: String, assetIds: List<String>) {
        val usable = assetIds.mapNotNull { id ->
            val asset = state.value.assets.firstOrNull { it.id == id }
            when {
                asset == null -> null
                asset.id in state.value.missingMedia -> {
                    emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_is_missing_relink_it_first, MissingMedia.nameOf(asset))))
                    null
                }
                else -> placement.newClipFor(asset)
            }
        }
        val type = usable.firstOrNull { it.first.assetId == grabbed }?.second ?: usable.firstOrNull()?.second ?: return
        val row = usable.filter { it.second == type }.map { it.first }
        if (row.size == 1) {
            begin(TrayDragSession(row.single().assetId, row.single(), type))
            return
        }
        val total = row.sumOf { it.durationFrames }
        val standIn = Clip("clip-group", null, FrameIndex.ZERO, FrameIndex.ZERO, FrameIndex(total))
        begin(TrayDragSession(grabbed, standIn, type, row))
    }

    /**
     * A tile is picked up with the one finger, off the canvas, so a drag still open there (or, with [tray], an earlier tile's) is
     * one whose lift was lost: the view rebuilt under it, the screen folded. Left open it blocked the new drag, which then showed
     * no indicator and no new-lane row. Ends them without committing.
     */
    private fun endStaleDrags(tray: Boolean) {
        if (timelineDrag.isDragging) timelineDrag.dragEnd(commit = false)
        if (tray && trayDrag != null) trayDragEnd(commit = false)
    }

    /** Hovering files are only known by kind: a stand-in clip of a plausible length lets the indicator show where they would land. */
    fun externalDragStart(kinds: List<AssetKind>, pickedUp: Boolean = false) {
        // Files from another app enter again after leaving the canvas in the same drag: that session goes on.
        if (!pickedUp && trayDrag != null) return
        endStaleDrags(tray = pickedUp)
        val kind = kinds.firstOrNull() ?: return
        val type = if (kind == AssetKind.AUDIO) TrackType.AUDIO else TrackType.VIDEO
        val length = if (kind == AssetKind.PHOTO) stillLengthFrames() else state.value.fps.microsToFrames(HOVER_MICROS).coerceAtLeast(1)
        begin(TrayDragSession(null, Clip("clip-hover", null, FrameIndex.ZERO, FrameIndex.ZERO, FrameIndex(length)), type))
    }

    /**
     * A carried video or photo shows the 'new lane' row above the top video lane from the start of the drag to its end, so the
     * finger coming up from the tray can always reach it (the room above the lanes is often a few pixels, or scrolled away).
     */
    private fun begin(session: TrayDragSession) {
        trayDrag = session
        reduce { copy(dragPreview = withDropLane(history.timeline, session), dropHint = null, dragOverlay = null, trayDrop = null) }
    }

    /** [base] with the provisional 'new lane' row a drag of [session] offers, or null for media that cannot make a lane (audio). */
    private fun withDropLane(base: Timeline, session: TrayDragSession): Timeline? {
        if (session.type != TrackType.VIDEO) return null
        val top = base.tracks.indexOfFirst { it.type == TrackType.VIDEO }.coerceAtLeast(0)
        return (TimelineOps.addTrack(base, Track(DROP_LANE_ID, TrackType.VIDEO), top) as? EditResult.Success)?.value
    }

    /** The finger left the timeline: no indicator, but the 'new lane' row stays, ready for when it comes back. */
    fun trayDragLeave() {
        val session = trayDrag
        reduce { copy(dragPreview = session?.let { withDropLane(history.timeline, it) }, dropHint = null, dragOverlay = null, trayDrop = null) }
    }

    /** The lane under the finger; across a gap between lanes the last one stays, and with none yet the drop cancels. */
    private fun trayTarget(session: TrayDragSession, committed: Timeline, trackIndex: Int, zone: DragZone, laneId: String?): DropTarget {
        val shown = state.value.dragPreview ?: committed
        // The canvas draws the 'new lane' row a few frames after the drag starts: until then the index counts its old lanes,
        // so the lane it names comes first.
        val resolved = resolveDropTarget(
            zone, trackIndex, shown.tracks.map { it.id }, committed.tracks.mapTo(HashSet()) { it.id }, session.target, session.latch,
            session.type == TrackType.VIDEO, steady = true, laneId = laneId,
        )
        session.latch = resolved.latch
        return resolved.target ?: DropTarget.Outside
    }

    fun trayDragMove(frame: Long, trackIndex: Int, zone: DragZone, laneId: String? = null) {
        val session = trayDrag ?: return
        val base = history.timeline
        val target = trayTarget(session, base, trackIndex, zone, laneId)
        session.target = target
        val decision = DropPlan.decideNew(
            base, session.clip, session.type, FrameIndex(frame), target, timelineDrag.snapWith(base, state.value.playhead),
            DropAim(choice = timelineDrag.effectiveDropChoice(), finger = FrameIndex(frame.coerceAtLeast(0))),
        )
        session.command = decision.command
        session.decision = decision
        val shown = withDropLane(base, session)
        val hint = when (decision.kind) {
            // The new-lane indicator goes on the provisional row the canvas already shows.
            DropKind.NEW_LANE -> decision.hint.copy(trackId = DROP_LANE_ID)
            // Free space is shown like an overwrite: the tinted range is where the clip will land.
            DropKind.MOVE -> decision.hint.copy(kind = DropKind.OVERWRITE)
            else -> decision.hint
        }
        val label = TrayDropLabel(hint.trackId?.let { id -> (shown ?: base).let { t -> t.track(id)?.let { mixerTrackLabel(t, it) } } }, decision.kind)
        reduce { copy(dragPreview = shown, dropHint = hint, dragOverlay = trayGuide(base, session, frame, decision.hint), trayDrop = label) }
    }

    /**
     * The snap line for a carried asset: where the clip's start or end was pulled onto the playhead, a marker or a clip edge.
     * Inserts go to a junction, not through snapping, so they have none.
     */
    private fun trayGuide(base: Timeline, session: TrayDragSession, requestedFrame: Long, hint: DropHint): DragOverlay? {
        if (hint.kind != DropKind.OVERWRITE && hint.kind != DropKind.MOVE && hint.kind != DropKind.NEW_LANE) return null
        val targets = SnapGuides.targets(base, emptySet(), timelineDrag.snapWith(base, state.value.playhead))
        val requestedStart = maxOf(requestedFrame, 0L)
        val length = session.clip.durationFrames
        val end = hint.startFrame + length
        val guide = when {
            hint.startFrame == requestedStart -> null
            hint.startFrame in targets -> hint.startFrame
            end in targets -> end
            else -> null
        }
        return guide?.let { DragOverlay(emptyList(), it) }
    }

    fun trayDragEnd(commit: Boolean) {
        val session = trayDrag
        val inserting = state.value.dropHint?.kind == DropKind.INSERT
        trayDrag = null
        reduce { copy(dragPreview = null, dropHint = null, dragOverlay = null, trayDrop = null) }
        if (!commit || session == null || session.assetId == null) return
        if (session.row.isNotEmpty()) {
            placeRow(session, inserting)
            return
        }
        val command = session.command ?: return
        if (execute(placement.placing(command, session.clip, session.type))) {
            placement.selectPlaced(session.clip.id)
            if (inserting) timelineDrag.parkPlayheadAfter(listOf(session.clip.id))
        }
    }

    /** Places the clips of a group drag in a row where the drop was decided, as one undo step; selects the last one. */
    private fun placeRow(session: TrayDragSession, inserting: Boolean) {
        val decision = session.decision ?: return
        val base = history.timeline
        val commands = DropSequence.commands(base, decision, session.row) { command, clip, timeline ->
            placement.placing(command, clip, session.type, timeline)
        } ?: return
        if (!execute(EditCommand.Batch(commands))) return
        placement.selectPlaced(session.row.last().id)
        if (inserting) timelineDrag.parkPlayheadAfter(session.row.map { it.id })
    }

    /** Files dropped from another app: imported first (their length is unknown until probed), then placed where they landed. */
    fun externalDrop(uris: List<String>, frame: Long, trackIndex: Int, zone: DragZone, laneId: String? = null) {
        val session = trayDrag
        // Resolved before the preview is cleared: the lane index was hit on the timeline as it was shown.
        val resolved = session?.let { trayTarget(it, history.timeline, trackIndex, zone, laneId) }
        trayDrag = null
        reduce { copy(dragPreview = null, dropHint = null, dragOverlay = null, trayDrop = null) }
        if (uris.isEmpty()) return
        val target = resolved ?: trayTarget(TrayDragSession(null, Clip("clip-hover", null, FrameIndex.ZERO, FrameIndex.ZERO, FrameIndex(1)), TrackType.VIDEO), history.timeline, trackIndex, zone, laneId)
        scope.launch {
            reduce { copy(isImporting = true) }
            var cursor: FrameIndex? = null
            for (uri in uris) {
                try {
                    val asset = mediaImport.assetFor(uri)
                    cursor = if (cursor == null) placeDropped(asset, frame, target) else placement.place(asset, cursor)
                } catch (e: MediaImportException) {
                    emit(EditorEffect.ShowMessage(reasonOf(e, UiText.res(R.string.ed_vm_could_not_import_the_file))))
                }
            }
            reduce { copy(isImporting = false) }
        }
    }

    /** Places [asset] the way a drop at [frame] over [target] would; returns where the clip ends, or null if nothing was placed. */
    private fun placeDropped(asset: MediaAssetDto, frame: Long, target: DropTarget): FrameIndex? {
        val (clip, type) = placement.newClipFor(asset) ?: return null
        val decision = DropPlan.decideNew(
            history.timeline, clip, type, FrameIndex(frame), target, timelineDrag.snapWith(history.timeline, state.value.playhead),
            DropAim(choice = timelineDrag.effectiveDropChoice(), finger = FrameIndex(frame.coerceAtLeast(0))),
        )
        val command = decision.command
        if (command == null) {
            emit(EditorEffect.ShowMessage(UiText.res(R.string.ed_vm_drop_on_a_lane, MissingMedia.nameOf(asset), UiText.res(type.nameRes()))))
            return null
        }
        if (!execute(placement.placing(command, clip, type))) return null
        placement.selectPlaced(clip.id)
        return history.timeline.trackOfClip(clip.id)?.clip(clip.id)?.timelineEnd
    }
}
