package com.alforjadigital.ultimatevideoeditor.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Trimming an animated title (or photo, sticker) keeps its in and out animations on their edges. */
class TitleTrimMotionTest {
    private val rest = ClipTransform.IDENTITY

    /** A 60-frame title at 100 with a 12-frame fade in and out: keys at 0, 12, 47, 59. */
    private fun animated(intro: MotionPreset = MotionPreset.FADE, outro: MotionPreset = MotionPreset.FADE): Timeline {
        val keys = TitleMotion.keyframes(rest, 60, 1920, 1080, intro, outro, 12)
        val title = clip("t", 100, 60, asset = null).copy(title = TitleContent("Hello"), keyframes = keys)
        return timeline(track("t1", title, type = TrackType.VIDEO))
    }

    private fun Timeline.title(): Clip = checkNotNull(track("t1")?.clip("t"))
    private fun Clip.opacityAt(frame: Long) = Keyframes.evaluate(keyframes, frame, transform).opacity

    @Test
    fun `a longer title stays on screen and fades out at its new end`() {
        val longer = TimelineOps.trim(animated(), "t", TrimEdge.END, f(220)).getOrFail().title()
        assertEquals(120L, longer.durationFrames)
        assertEquals(listOf(0L, 12L, 107L, 119L), longer.keyframes.map { it.frame })
        assertEquals("visible where it used to have faded out", 1.0, longer.opacityAt(70), 1e-9)
        assertEquals(1.0, longer.opacityAt(107), 1e-9)
        assertEquals(0.0, longer.opacityAt(119), 1e-9)
    }

    @Test
    fun `growing at the start keeps the fade in at the new start`() {
        val earlier = TimelineOps.trim(animated(), "t", TrimEdge.START, f(70)).getOrFail().title()
        assertEquals(70L, earlier.timelineStart.value)
        assertEquals(listOf(0L, 12L, 77L, 89L), earlier.keyframes.map { it.frame })
        assertEquals(0.0, earlier.opacityAt(0), 1e-9)
        assertEquals(1.0, earlier.opacityAt(20), 1e-9)
    }

    @Test
    fun `a shorter title keeps the whole fade out`() {
        val shorter = TimelineOps.trim(animated(), "t", TrimEdge.END, f(140)).getOrFail().title()
        assertEquals(listOf(0L, 12L, 27L, 39L), shorter.keyframes.map { it.frame })
        assertEquals(0.0, shorter.opacityAt(39), 1e-9)
    }

    @Test
    fun `too short to keep both animations whole, the old crop applies`() {
        // 60 -> 20 frames: the 35-frame still stretch cannot absorb 40 frames.
        val keys = TitleMotion.keyframes(rest, 60, 1920, 1080, MotionPreset.FADE, MotionPreset.FADE, 12)
        assertNull(Keyframes.moveEdge(keys, 60, TrimEdge.END, -40))
        val tiny = TimelineOps.trim(animated(), "t", TrimEdge.END, f(120)).getOrFail().title()
        assertEquals(20L, tiny.durationFrames)
    }

    @Test
    fun `an intro alone is not stretched by a longer end`() {
        val longer = TimelineOps.trim(animated(outro = MotionPreset.NONE), "t", TrimEdge.END, f(220)).getOrFail().title()
        assertEquals(listOf(0L, 12L), longer.keyframes.map { it.frame })
        assertEquals(1.0, longer.opacityAt(110), 1e-9)
    }

    @Test
    fun `a video clip's keyframes are cropped as before`() {
        val keys = listOf(Keyframe(0, rest), Keyframe(49, rest.copy(opacity = 0.0)))
        val video = timeline(track("v1", clip("v", 0, 50, srcIn = 0).copy(keyframes = keys)))
        val shorter = TimelineOps.trim(video, "v", TrimEdge.END, f(30)).getOrFail().track("v1")!!.clip("v")!!
        assertEquals(29L, shorter.keyframes.last().frame)
    }
}
