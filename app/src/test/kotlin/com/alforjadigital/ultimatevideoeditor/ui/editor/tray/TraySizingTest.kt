package com.alforjadigital.ultimatevideoeditor.ui.editor.tray

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bottom tray's size over the window and font-scale matrix: it never takes the room the picture and timeline need. */
class TraySizingTest {
    private val heights = listOf(200f, 320f, 360f, 480f, 568f, 640f, 740f, 891f, 960f, 1200f, 1600f)
    private val scales = listOf(0.85f, 1f, 1.3f, 1.5f, 2f)
    private val widths = listOf(240f, 320f, 360f, 411f, 600f, 840f, 1280f)

    @Test
    fun `the body never exceeds what is left after the picture, the timeline and the editor rows`() {
        for (h in heights) for (s in scales) for (snap in TrayHeight.entries) {
            val body = TraySizing.bodyHeightDp(h, s, snap)
            assertTrue("h=$h s=$s $snap", body >= 0f)
            assertTrue("h=$h s=$s $snap", body <= maxOf(0f, TraySizing.availableBodyDp(h, s)) + 0.001f)
        }
    }

    @Test
    fun `the picture and the timeline keep their minimum with the tray at its tallest`() {
        for (h in heights) for (s in scales) {
            val body = TraySizing.bodyHeightDp(h, s, TrayHeight.FULL)
            val rest = h - body - TraySizing.HEADER_DP * s.coerceIn(1f, 2f) - TraySizing.CHROME_DP * s.coerceIn(1f, 2f)
            if (body > 0f) assertTrue("h=$h s=$s rest=$rest", rest >= TraySizing.MIN_PREVIEW_DP + TraySizing.MIN_TIMELINE_DP - 0.001f)
        }
    }

    @Test
    fun `a body is either absent or usable`() {
        for (h in heights) for (s in scales) for (snap in TrayHeight.entries) {
            val body = TraySizing.bodyHeightDp(h, s, snap)
            assertTrue("h=$h s=$s $snap body=$body", body == 0f || body >= TraySizing.MIN_BODY_DP)
        }
    }

    @Test
    fun `collapsed is always zero`() {
        for (h in heights) for (s in scales) assertEquals(0f, TraySizing.bodyHeightDp(h, s, TrayHeight.COLLAPSED), 0f)
    }

    @Test
    fun `snap heights grow with the snap and with the window`() {
        for (s in scales) {
            var previousHalf = 0f
            var previousFull = 0f
            for (h in heights) {
                val half = TraySizing.bodyHeightDp(h, s, TrayHeight.HALF)
                val full = TraySizing.bodyHeightDp(h, s, TrayHeight.FULL)
                assertTrue("h=$h s=$s half=$half full=$full", full >= half)
                assertTrue("window grows h=$h s=$s", half >= previousHalf && full >= previousFull)
                previousHalf = half
                previousFull = full
            }
        }
    }

    @Test
    fun `larger text never gives a taller tray`() {
        for (h in heights) for (snap in TrayHeight.entries) {
            var previous = Float.MAX_VALUE
            for (s in scales.sorted()) {
                val body = TraySizing.bodyHeightDp(h, s, snap)
                assertTrue("h=$h $snap s=$s", body <= previous + 0.001f)
                previous = body
            }
        }
    }

    @Test
    fun `a short landscape window has no room for a bottom tray`() {
        assertFalse(TraySizing.canExpand(360f, 1f))
        assertFalse(TraySizing.canExpand(320f, 1f))
        assertEquals(0f, TraySizing.bodyHeightDp(360f, 1f, TrayHeight.HALF), 0f)
    }

    @Test
    fun `phones and tablets in portrait get the old sizes or a little less`() {
        // 640 dp phone: a usable half; the old fixed 250 / 420 are the ceiling for these sizes.
        assertTrue(TraySizing.canExpand(891f, 1f))
        assertTrue(TraySizing.bodyHeightDp(891f, 1f, TrayHeight.HALF) in 160f..280f)
        assertTrue(TraySizing.bodyHeightDp(1200f, 1f, TrayHeight.FULL) <= 520f)
    }

    @Test
    fun `an open tray in a window that shrinks still has a way to collapse`() {
        // The header shows its toggle while the tray is open even when the body no longer fits (see MediaTray).
        assertFalse(TraySizing.canExpand(360f, 2f))
        assertEquals(0f, TraySizing.bodyHeightDp(360f, 2f, TrayHeight.FULL), 0f)
    }

    @Test
    fun `tile width grows with the font scale and never exceeds the panel`() {
        for (w in widths) for (s in scales) {
            val tile = TraySizing.tileMinWidthDp(w, s)
            assertTrue("w=$w s=$s", tile <= w)
            assertTrue("w=$w s=$s", tile > 0f)
        }
        assertEquals(104f, TraySizing.tileMinWidthDp(600f, 1f), 0.001f)
        assertTrue(TraySizing.tileMinWidthDp(600f, 1.5f) > TraySizing.tileMinWidthDp(600f, 1f))
        assertEquals(104f * 1.6f, TraySizing.tileMinWidthDp(600f, 2f), 0.001f)
        for (size in TileSize.entries) for (w in widths) assertTrue(TraySizing.tileMinWidthDp(w, 2f, size) <= w)
    }

    /** Rows of 16:9 tiles that fit under the one toolbar row, the way `GridCells.Adaptive` lays them out (6 dp gaps, 8 dp side padding). */
    private fun rowsShown(windowHeightDp: Float, panelWidthDp: Float, size: TileSize, snap: TrayHeight = TrayHeight.HALF): Float {
        val list = TraySizing.bodyHeightDp(windowHeightDp, 1f, snap) - TraySizing.TOOLBAR_DP
        val width = panelWidthDp - 16f
        val tile = TraySizing.tileMinWidthDp(panelWidthDp, 1f, size)
        val columns = maxOf(1, ((width + 6f) / (tile + 6f)).toInt())
        val tileHeight = ((width - 6f * (columns - 1)) / columns) * 9f / 16f
        return list / (tileHeight + 6f)
    }

    @Test
    fun `a phone's half-height tray shows several rows of tiles, not one`() {
        // An ordinary phone upright (411 x 891 dp). Before the redesign it showed one row of 96 dp squares under the controls.
        assertTrue(rowsShown(891f, 411f, TileSize.SMALL) >= 4f)
        assertTrue(rowsShown(891f, 411f, TileSize.MEDIUM) >= 2.5f)
        assertTrue(rowsShown(891f, 411f, TileSize.LARGE) >= 1.5f)
        // A small phone (360 x 640 dp) still shows more than a row at the default size.
        assertTrue(rowsShown(640f, 360f, TileSize.MEDIUM) >= 1.5f)
    }

    @Test
    fun `a pinch steps the tile size one size at a time and stops at the ends`() {
        assertEquals(TileSize.LARGE, TileSize.MEDIUM.afterPinch(1.4f))
        assertEquals(TileSize.SMALL, TileSize.MEDIUM.afterPinch(0.7f))
        assertEquals(null, TileSize.MEDIUM.afterPinch(1.1f))
        assertEquals(null, TileSize.MEDIUM.afterPinch(0.9f))
        assertEquals(TileSize.LARGE, TileSize.LARGE.afterPinch(2f))
        assertEquals(TileSize.SMALL, TileSize.SMALL.afterPinch(0.3f))
        assertTrue(TileSize.SMALL.minWidthDp < TileSize.MEDIUM.minWidthDp && TileSize.MEDIUM.minWidthDp < TileSize.LARGE.minWidthDp)
    }

    @Test
    fun `a stored tile size reads back, and anything else is the default`() {
        for (size in TileSize.entries) assertEquals(size, TileSize.parse(size.name))
        assertEquals(TileSize.MEDIUM, TileSize.parse(null))
        assertEquals(TileSize.MEDIUM, TileSize.parse("HUGE"))
    }
}
