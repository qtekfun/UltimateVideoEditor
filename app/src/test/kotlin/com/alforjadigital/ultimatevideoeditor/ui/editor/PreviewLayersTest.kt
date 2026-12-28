package com.alforjadigital.ultimatevideoeditor.ui.editor

import com.alforjadigital.ultimatevideoeditor.domain.ClipTransform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewLayersTest {
    private val w = 1920
    private val h = 1080

    @Test
    fun `a full screen video fills the canvas and a portrait one is pillarboxed`() {
        val wide = PlacedLayer("v", 3840, 2160, ClipTransform.IDENTITY, fitted = true)
        assertEquals(listOf(CanvasPoint(0.0, 0.0), CanvasPoint(1920.0, 0.0), CanvasPoint(1920.0, 1080.0), CanvasPoint(0.0, 1080.0)), PreviewLayers.corners(wide, w, h))
        val portrait = PlacedLayer("p", 1080, 1920, ClipTransform.IDENTITY, fitted = true)
        assertTrue(PreviewLayers.contains(portrait, w, h, 960.0, 540.0))
        assertFalse("the bars beside a portrait video are not the video", PreviewLayers.contains(portrait, w, h, 100.0, 540.0))
    }

    @Test
    fun `a screenshot moved and scaled down is found where it is drawn and only there`() {
        // A photo arrives at its contain size in canvas pixels (607 x 1080 for a 1080 x 1920 screenshot), not fitted again.
        val shot = PlacedLayer("shot", 607, 1080, ClipTransform(positionX = 500.0, positionY = 0.0, scaleX = 0.5, scaleY = 0.5), fitted = false)
        // Centre at x = 1460, 303.5 x 540 on screen.
        assertTrue(PreviewLayers.contains(shot, w, h, 1460.0, 540.0))
        assertTrue(PreviewLayers.contains(shot, w, h, 1460.0 + 150.0, 540.0 + 260.0))
        assertFalse(PreviewLayers.contains(shot, w, h, 1460.0 + 160.0, 540.0))
        assertFalse("where it was before the move", PreviewLayers.contains(shot, w, h, 960.0, 540.0))
    }

    @Test
    fun `a turned layer is hit inside its turned outline`() {
        val bar = PlacedLayer("bar", 400, 100, ClipTransform(rotationDegrees = 90.0), fitted = false)
        // Turned a quarter: 100 wide and 400 tall around the centre.
        assertTrue(PreviewLayers.contains(bar, w, h, 960.0, 540.0 + 180.0))
        assertFalse(PreviewLayers.contains(bar, w, h, 960.0 + 180.0, 540.0))
        val corners = PreviewLayers.corners(bar, w, h)
        assertEquals(1010.0, corners[0].x, 1e-9)  // the top left corner turned clockwise to the top right
        assertEquals(340.0, corners[0].y, 1e-9)
    }

    @Test
    fun `the topmost visible layer under the finger wins`() {
        val base = PlacedLayer("base", 1920, 1080, ClipTransform.IDENTITY, fitted = true)
        val sticker = PlacedLayer("sticker", 378, 378, ClipTransform(positionX = -600.0), fitted = false)
        val hidden = PlacedLayer("hidden", 1920, 1080, ClipTransform(opacity = 0.0), fitted = true)
        val layers = listOf(base, sticker, hidden)
        assertEquals("sticker", PreviewLayers.hit(layers, w, h, 360.0, 540.0))
        assertEquals("base", PreviewLayers.hit(layers, w, h, 1500.0, 540.0))
        assertNull("nothing outside a moved layer", PreviewLayers.hit(listOf(sticker), w, h, 1500.0, 540.0))
        assertNull(PreviewLayers.hit(emptyList(), w, h, 1.0, 1.0))
    }
}
