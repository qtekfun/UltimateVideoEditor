package com.alforjadigital.ultimatevideoeditor.ui.editor

import com.alforjadigital.ultimatevideoeditor.domain.DropTarget

/**
 * Whether the 'add a lane' target is open during a drag, and the lane index the finger landed on when the row the open itself
 * adds pushed the layout under it ([anchor], null until that first lane hit).
 */
internal data class NewLaneLatch(val open: Boolean = false, val anchor: Int? = null)

internal data class ResolvedTarget(val target: DropTarget?, val latch: NewLaneLatch)

/**
 * The drop target under the finger, with the 'add a lane' target held steady.
 *
 * Opening it shows a provisional lane, so the timeline grows by a row and the same finger position can then hit an existing
 * lane (or the provisional one at another index). Read naively that closes the target, the layout returns and it opens again.
 * So, once open, the target stays on 'add a lane' while the finger is over the room above the lanes, over the provisional
 * lane, or over the single lane it first lands on after the shift ([NewLaneLatch.anchor]); it closes when the finger leaves
 * the panel or moves to another lane. [shownIds] is the lane order of the timeline being shown (provisional lane included),
 * [committedIds] those of the committed one. [canOpen] is false for a drag that cannot make a lane (nothing is shown, nothing shifts).
 * A gap between lanes keeps [previous].
 *
 * With [steady] the provisional lane is on screen for the whole drag (a drag from the media tray), so nothing shifts when the
 * finger reaches it and no latch is needed: the provisional lane (or the room above the lanes) is 'add a lane', every other lane
 * is itself. [laneId], when the canvas named the lane it was hit on, is that lane, whatever [trackIndex] means in [shownIds].
 */
internal fun resolveDropTarget(
    zone: DragZone,
    trackIndex: Int,
    shownIds: List<String>,
    committedIds: Set<String>,
    previous: DropTarget?,
    latch: NewLaneLatch,
    canOpen: Boolean,
    steady: Boolean = false,
    laneId: String? = null,
): ResolvedTarget = when {
    steady -> ResolvedTarget(steadyTarget(zone, laneId ?: shownIds.getOrNull(trackIndex), committedIds, previous), NewLaneLatch())
    else -> latchedTarget(zone, trackIndex, shownIds, committedIds, previous, latch, canOpen)
}

private fun steadyTarget(zone: DragZone, id: String?, committedIds: Set<String>, previous: DropTarget?): DropTarget? = when (zone) {
    DragZone.OUTSIDE -> DropTarget.Outside
    DragZone.ABOVE_LANES -> DropTarget.AboveLanes
    DragZone.LANES -> when {
        id == null -> previous
        id !in committedIds -> DropTarget.AboveLanes
        else -> DropTarget.Lane(id)
    }
}

private fun latchedTarget(
    zone: DragZone,
    trackIndex: Int,
    shownIds: List<String>,
    committedIds: Set<String>,
    previous: DropTarget?,
    latch: NewLaneLatch,
    canOpen: Boolean,
): ResolvedTarget = when (zone) {
    DragZone.OUTSIDE -> ResolvedTarget(DropTarget.Outside, NewLaneLatch())
    DragZone.ABOVE_LANES -> ResolvedTarget(DropTarget.AboveLanes, NewLaneLatch(open = canOpen))
    DragZone.LANES -> {
        val id = shownIds.getOrNull(trackIndex)
        when {
            id == null -> ResolvedTarget(previous, latch)
            id !in committedIds -> ResolvedTarget(DropTarget.AboveLanes, NewLaneLatch(open = canOpen))
            canOpen && latch.open && latch.anchor == null -> ResolvedTarget(DropTarget.AboveLanes, NewLaneLatch(open = true, anchor = trackIndex))
            canOpen && latch.open && latch.anchor == trackIndex -> ResolvedTarget(DropTarget.AboveLanes, latch)
            else -> ResolvedTarget(DropTarget.Lane(id), NewLaneLatch())
        }
    }
}
