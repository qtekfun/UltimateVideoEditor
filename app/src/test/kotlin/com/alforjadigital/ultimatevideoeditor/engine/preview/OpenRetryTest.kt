package com.alforjadigital.ultimatevideoeditor.engine.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenRetryTest {
    @Test
    fun `a failed open is retried after a growing wait instead of never`() {
        val retry = OpenRetry(firstWaitMs = 1_000, maxWaitMs = 4_000)
        assertTrue(retry.mayOpen(7, 0))
        assertTrue("the first failure is reported", retry.failed(7, 0))
        assertFalse(retry.mayOpen(7, 999))
        assertTrue("the clip comes back once the wait is over", retry.mayOpen(7, 1_000))
        assertFalse("later failures are not reported again", retry.failed(7, 1_000))
        assertFalse(retry.mayOpen(7, 2_999))
        assertTrue(retry.mayOpen(7, 3_000))
        retry.failed(7, 3_000)
        retry.failed(7, 7_000)
        assertEquals("the wait is capped", 4_000L, retry.nextRetryInMs(7_000))
    }

    @Test
    fun `a successful open forgets the failures and other assets are not held back`() {
        val retry = OpenRetry(firstWaitMs = 1_000, maxWaitMs = 60_000)
        retry.failed(1, 0)
        assertTrue(retry.mayOpen(2, 0))
        retry.opened(1)
        assertTrue(retry.mayOpen(1, 0))
        assertNull(retry.nextRetryInMs(0))
        assertTrue("after a success a new failure is reported again", retry.failed(1, 10))
    }

    @Test
    fun `a decoder that stopped is replaced at once and without a message`() {
        val retry = OpenRetry(firstWaitMs = 1_000, maxWaitMs = 4_000, stableMs = 10_000)
        retry.opened(4)
        assertFalse(retry.stopped(4, 100_000))
        assertTrue(retry.mayOpen(4, 100_000))
        retry.opened(4)
        assertNull(retry.nextRetryInMs(100_000))
        assertFalse("it ran well for a while: a new stop starts over", retry.stopped(4, 200_000))
        assertTrue(retry.mayOpen(4, 200_000))
    }

    @Test
    fun `a decoder that keeps stopping after each reopen waits longer and is reported`() {
        val retry = OpenRetry(firstWaitMs = 1_000, maxWaitMs = 4_000, stableMs = 10_000)
        retry.stopped(4, 0)
        retry.opened(4)
        assertTrue(retry.stopped(4, 100))
        assertFalse(retry.mayOpen(4, 1_099))
        assertTrue(retry.mayOpen(4, 1_100))
        retry.opened(4)
        assertTrue(retry.stopped(4, 1_200))
        assertFalse(retry.mayOpen(4, 3_199))
        assertTrue("it is never given up", retry.mayOpen(4, 3_200))
        assertTrue("other assets are not held back", retry.mayOpen(5, 1_200))
    }

    @Test
    fun `a reopen that fails after a stop is reported and retried`() {
        val retry = OpenRetry(firstWaitMs = 1_000, maxWaitMs = 4_000, stableMs = 10_000)
        retry.stopped(4, 0)
        assertTrue(retry.failed(4, 10))
        assertFalse(retry.mayOpen(4, 1_009))
        assertTrue(retry.mayOpen(4, 1_010))
    }

    @Test
    fun `a retry that is due but not taken does not hide the wait of another asset`() {
        val retry = OpenRetry(firstWaitMs = 1_000, maxWaitMs = 4_000, stableMs = 10_000)
        retry.stopped(4, 0)  // its clip is off screen: due, but nobody opens it
        retry.failed(5, 500)
        assertEquals(1_000L, retry.nextRetryInMs(500))
    }

    @Test
    fun `the native code for a stopped decoder is understood`() {
        assertEquals(PreviewErrorCode.DecoderStopped, PreviewErrorCode.fromValue(10))
    }
}
