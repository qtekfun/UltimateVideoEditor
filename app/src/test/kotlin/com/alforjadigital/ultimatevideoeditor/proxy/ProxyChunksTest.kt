package com.alforjadigital.ultimatevideoeditor.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyChunksTest {
    @Test
    fun `pieces cover the clip end to end without gaps or overlap`() {
        for ((total, num, den) in listOf(Triple(1L, 30, 1), Triple(600L, 30, 1), Triple(601L, 30, 1), Triple(51_314L, 60, 1), Triple(9_999L, 30000, 1001))) {
            val chunks = ProxyChunks.plan(total, num, den)
            assertEquals(0L, chunks.first().startFrame)
            chunks.zipWithNext().forEach { (a, b) -> assertEquals(a.startFrame + a.frames, b.startFrame) }
            assertEquals(total, chunks.sumOf { it.frames })
            assertEquals(chunks.indices.toList(), chunks.map { it.index })
            assertTrue(chunks.all { it.frames > 0 })
        }
    }

    @Test
    fun `a piece is twenty seconds of source, rounded up to whole frames`() {
        assertEquals(1200L, ProxyChunks.plan(51_314, 60, 1).first().frames)
        assertEquals(600L, ProxyChunks.plan(10_000, 30, 1).first().frames)
        assertEquals(600L, ProxyChunks.plan(10_000, 30000, 1001).first().frames) // 599.4 -> 600
        assertEquals(1, ProxyChunks.plan(600, 30, 1).size)
        assertEquals(2, ProxyChunks.plan(601, 30, 1).size)
    }

    @Test
    fun `frame times use the engine's rounding (export_math frameToUs)`() {
        assertEquals(16_683L, ProxyChunks.frameToUs(1, 60000, 1001))
        assertEquals(33_367L, ProxyChunks.frameToUs(2, 60000, 1001))
        assertEquals(1_001_000L, ProxyChunks.frameToUs(60, 60000, 1001))
        assertEquals(855_233_333L, ProxyChunks.frameToUs(51_314, 60, 1))
    }

    @Test
    fun `a joined proxy has exactly the times of a one-piece export`() {
        for ((num, den) in listOf(30 to 1, 60 to 1, 24000 to 1001, 30000 to 1001, 60000 to 1001, 25 to 1)) {
            val chunks = ProxyChunks.plan(5_000, num, den)
            for (chunk in chunks) {
                for (k in 0 until chunk.frames) {
                    val inPiece = ProxyChunks.frameToUs(k, num, den) // what the piece's own export wrote
                    assertEquals("$num/$den frame ${chunk.startFrame + k}", ProxyChunks.frameToUs(chunk.startFrame + k, num, den), ProxyChunks.joinedUs(chunk.startFrame, inPiece, num, den))
                }
            }
        }
    }

    @Test
    fun `progress runs from the piece's start to its end and never past the whole`() {
        val chunks = ProxyChunks.plan(1500, 30, 1)
        assertEquals(400, ProxyChunks.progress(chunks[1], 0, 1500))
        assertEquals(600, ProxyChunks.progress(chunks[1], 500, 1500))
        assertEquals(1000, ProxyChunks.progress(chunks[2], 1000, 1500))
        assertEquals(1000, ProxyChunks.progress(chunks[2], 5000, 1500))
    }
}
