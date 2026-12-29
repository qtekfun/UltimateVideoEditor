package com.alforjadigital.ultimatevideoeditor.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewStillTest {
    @Test
    fun `playing follows the audio clock, with or without clips`() {
        assertEquals(PreviewStep.FOLLOW, previewStep(isPlaying = true, hasLayers = true, wasFollowing = true))
        assertEquals(PreviewStep.FOLLOW, previewStep(isPlaying = true, hasLayers = false, wasFollowing = false))
    }

    @Test
    fun `paused over clips shows the still frame`() {
        assertEquals(PreviewStep.SHOW, previewStep(isPlaying = false, hasLayers = true, wasFollowing = false))
        assertEquals(PreviewStep.SHOW, previewStep(isPlaying = false, hasLayers = true, wasFollowing = true))
    }

    // Regression: after an undo removed a title past the old end, the paused preview kept showing the title. With nothing under
    // the playhead the paused preview shows the empty scene, which the engine clears to black (as the export gives there).
    @Test
    fun `paused with nothing under the playhead shows the empty scene, never the last picture`() {
        assertEquals(PreviewStep.SHOW, previewStep(isPlaying = false, hasLayers = false, wasFollowing = false))
    }

    @Test
    fun `playback that stops in a gap or at the end keeps its last frame`() {
        assertEquals(PreviewStep.KEEP_LAST_FRAME, previewStep(isPlaying = false, hasLayers = false, wasFollowing = true))
    }
}
