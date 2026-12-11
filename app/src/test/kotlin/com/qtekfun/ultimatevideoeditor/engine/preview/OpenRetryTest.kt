package com.qtekfun.ultimatevideoeditor.engine.preview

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
}
