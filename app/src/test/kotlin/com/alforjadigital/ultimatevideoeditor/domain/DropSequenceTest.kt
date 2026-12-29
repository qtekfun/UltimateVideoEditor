package com.alforjadigital.ultimatevideoeditor.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DropSequenceTest {
    // Display order: overlay on top, base, audio below.
    private fun scene() = timeline(
        track("v2", clip("p", 0, 60), clip("q", 60, 40), clip("r", 150, 30)),
        track("v1", clip("a", 0, 100), clip("b", 100, 100)),
        track("a1", type = TrackType.AUDIO),
    )

    private val row = listOf(clip("n1", 0, 30, asset = "x"), clip("n2", 0, 20, asset = "y"), clip("n3", 0, 10, asset = "z"))

    /** The row as one clip, the stand-in the drop is decided for. */
    private val whole = clip("group", 0, 60, asset = null)

    private fun place(t: Timeline, start: Long, target: DropTarget, aim: DropAim = DropAim()): Timeline {
        val decision = DropPlan.decideNew(t, whole, TrackType.VIDEO, f(start), target, null, aim)
        val commands = checkNotNull(DropSequence.commands(t, decision, row))
        val result = EditCommand.Batch(commands).apply(t) as EditResult.Success
        assertEquals(emptyList<String>(), result.value.invariantViolations())
        return result.value
    }

    private fun Timeline.layout(trackId: String) = checkNotNull(track(trackId)).clips.map { Triple(it.id, it.timelineStart.value, it.timelineEnd.value) }

    @Test
    fun `inserted at a cut of the base, the row goes in in order and the rest of the base moves by its length`() {
        val t = place(scene(), 98, DropTarget.Lane("v1"))
        assertEquals(
            listOf(Triple("a", 0L, 100L), Triple("n1", 100L, 130L), Triple("n2", 130L, 150L), Triple("n3", 150L, 160L), Triple("b", 160L, 260L)),
            t.layout("v1"),
        )
    }

    @Test
    fun `at the start of the base the row goes first`() {
        val t = place(scene(), 2, DropTarget.Lane("v1"))
        assertEquals(listOf("n1", "n2", "n3", "a", "b"), t.layout("v1").map { it.first })
        assertEquals(0L, t.layout("v1").first().second)
    }

    @Test
    fun `in free space on an overlay the row is laid end to end from the drop`() {
        val scene = timeline(track("v2", clip("p", 0, 60)), track("v1", clip("a", 0, 300)))
        val t = place(scene, 100, DropTarget.Lane("v2"))
        assertEquals(
            listOf(Triple("p", 0L, 60L), Triple("n1", 100L, 130L), Triple("n2", 130L, 150L), Triple("n3", 150L, 160L)),
            t.layout("v2"),
        )
    }

    @Test
    fun `over clips of an overlay the row overwrites what it covers`() {
        val t = place(scene(), 80, DropTarget.Lane("v2"), DropAim(choice = DropChoice.OVERWRITE))
        assertEquals(
            listOf(Triple("p", 0L, 60L), Triple("q", 60L, 80L), Triple("n1", 80L, 110L), Triple("n2", 110L, 130L), Triple("n3", 130L, 140L), Triple("r", 150L, 180L)),
            t.layout("v2"),
        )
    }

    @Test
    fun `in a cut between touching overlay clips the row goes in and only that lane's later clips move`() {
        val t = place(scene(), 60, DropTarget.Lane("v2"))
        assertEquals(listOf("p", "n1", "n2", "n3", "q", "r"), t.layout("v2").map { it.first })
        assertEquals(Triple("q", 120L, 160L), t.layout("v2")[4])
        assertEquals(scene().layout("v1"), t.layout("v1"))
    }

    @Test
    fun `on a new lane the row shares one lane above the others`() {
        val before = scene()
        val t = place(before, 40, DropTarget.AboveLanes)
        assertEquals(before.tracks.size + 1, t.tracks.size)
        val lane = checkNotNull(t.trackOfClip("n1"))
        assertEquals(lane.id, t.trackOfClip("n3")?.id)
        assertEquals(listOf(Triple("n1", 40L, 70L), Triple("n2", 70L, 90L), Triple("n3", 90L, 100L)), t.layout(lane.id))
    }

    @Test
    fun `a cancel places nothing`() {
        val decision = DropPlan.decideNew(scene(), whole, TrackType.VIDEO, f(10), DropTarget.Outside)
        assertNull(DropSequence.commands(scene(), decision, row))
        assertNull(DropSequence.commands(scene(), DropPlan.decideNew(scene(), whole, TrackType.VIDEO, f(10), DropTarget.Lane("v1")), emptyList()))
    }

    @Test
    fun `each command is wrapped with the timeline the earlier clips left`() {
        val seen = mutableListOf<Int>()
        val decision = DropPlan.decideNew(scene(), whole, TrackType.VIDEO, f(98), DropTarget.Lane("v1"))
        DropSequence.commands(scene(), decision, row) { command, _, t -> seen += t.track("v1")?.clips?.size ?: 0; command }
        assertEquals(listOf(2, 3, 4), seen)
    }
}
