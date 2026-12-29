package com.alforjadigital.ultimatevideoeditor.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaceOnFreeLaneTest {
    private fun title(id: String, start: Long, length: Long) = clip(id, start, length, asset = null).copy(title = TitleContent(id))

    // Top first: two overlays, the base, an audio lane.
    private fun scene() = timeline(
        track("v3", title("busy", 100, 50)),
        track("v2", clip("over", 0, 40)),
        track("v1", clip("base", 0, 500)),
        track("a1", type = TrackType.AUDIO),
    )

    private fun place(t: Timeline, start: Long, length: Long = 30, preferred: String? = null) =
        LaneOps.placeOnFreeLane(t, title("new", start, length), preferred, "fresh").getOrFail()

    @Test
    fun `the preferred lane wins when it is free over the whole range`() {
        val (t, lane) = place(scene(), 200, preferred = "v2")
        assertEquals("v2", lane)
        assertEquals(4, t.tracks.size)
    }

    @Test
    fun `a busy preferred lane falls back to the topmost free overlay`() {
        assertEquals("v2", place(scene(), 120, preferred = "v3").second) // v3 holds "busy" at 100..150
        assertEquals("v3", place(scene(), 20, preferred = "v2").second) // v2 holds "over" at 0..40
    }

    @Test
    fun `the base and audio lanes are never chosen, even when preferred`() {
        assertEquals("v3", place(scene(), 300, preferred = "v1").second)
        assertEquals("v3", place(scene(), 300, preferred = "a1").second)
    }

    @Test
    fun `boundary frames touch without overlapping`() {
        assertEquals("v3", place(scene(), 150).second) // starts on the frame "busy" ends
        assertEquals("v3", place(scene(), 70, 30).second) // ends on the frame "busy" starts
        assertEquals("v2", place(scene(), 71, 30).second) // one frame into "busy": the next lane down
    }

    @Test
    fun `a new lane goes on top only when no overlay is free, and nothing placed is cut`() {
        val (t, lane) = place(scene(), 10, 100) // overlaps "over" on v2 and "busy" on v3
        assertEquals("fresh", lane)
        assertEquals("fresh", t.tracks.first().id)
        assertEquals(TrackType.VIDEO, t.tracks.first().type)
        assertEquals(listOf("busy"), t.track("v3")!!.clips.map { it.id })
        assertEquals(listOf("over"), t.track("v2")!!.clips.map { it.id })
        assertEquals("v1", ClipDeletion.baseTrack(t)?.id)
        assertTrue(t.invariantViolations().isEmpty())
    }

    @Test
    fun `with only the base a title gets its own lane above it`() {
        val (t, lane) = place(timeline(track("v1", clip("base", 0, 500))), 0)
        assertEquals(listOf("fresh", "v1"), t.tracks.map { it.id })
        assertEquals("fresh", lane)
    }
}
