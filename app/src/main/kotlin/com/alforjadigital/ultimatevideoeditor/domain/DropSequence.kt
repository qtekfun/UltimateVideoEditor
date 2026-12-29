package com.alforjadigital.ultimatevideoeditor.domain

/**
 * Several new clips dropped together (photos picked in the media tray and carried as one): they land in a row, in the order given,
 * the way [DropPlan.decideNew] decided for a single clip as long as all of them. An insert goes in at the decided cut and every
 * later clip follows the previous one (each end is a cut again); an overwrite or a placement in free space lays them end to end
 * from the decided start; a new lane is made for the first and the others follow it on that lane.
 */
object DropSequence {
    /**
     * The commands that place [clips] for [decision] on [timeline], in order, or null if the decision places nothing (a cancel) or
     * one of them cannot land. [wrap] lets the caller extend each command (for example to detach a video's sound); it sees the
     * timeline as the earlier clips of the row left it. Applying the commands in order gives the result.
     */
    fun commands(
        timeline: Timeline,
        decision: DropDecision,
        clips: List<Clip>,
        wrap: (EditCommand, Clip, Timeline) -> EditCommand = { command, _, _ -> command },
    ): List<EditCommand>? {
        if (clips.isEmpty() || decision.command == null) return null
        val hint = decision.hint
        val base = ClipDeletion.baseTrack(timeline)?.id
        var working = timeline
        var cursor = FrameIndex(hint.startFrame)
        var lane = hint.trackId
        val out = ArrayList<EditCommand>(clips.size)
        for ((i, clip) in clips.withIndex()) {
            val placed = clip.copy(timelineStart = cursor)
            val plain = when (decision.kind) {
                DropKind.NEW_LANE -> if (i == 0) EditCommand.AddClipOnNewLane(placed, cursor) else EditCommand.OverwriteNewClip(placed, lane ?: return null, cursor)
                DropKind.INSERT -> {
                    val on = lane ?: return null
                    if (on == base) EditCommand.InsertBase(placed, cursor) else EditCommand.InsertNewOnLane(placed, on, cursor)
                }
                DropKind.OVERWRITE, DropKind.MOVE -> EditCommand.OverwriteNewClip(placed, lane ?: return null, cursor)
                DropKind.REORDER, DropKind.CANCEL -> return null
            }
            val command = wrap(plain, placed, working)
            working = (command.apply(working) as? EditResult.Success)?.value ?: return null
            val track = working.trackOfClip(clip.id) ?: return null
            if (i == 0) lane = track.id
            cursor = checkNotNull(track.clip(clip.id)).timelineEnd
            out += command
        }
        return out
    }
}
