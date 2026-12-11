package com.qtekfun.ultimatevideoeditor.engine.preview

/**
 * When the preview tries again to open an asset that failed to open. A failure used to drop the
 * clip's layer for the rest of the editing session, even when the cause was passing (a file still
 * being written, a codec busy with another app, a storage hiccup). Now it is retried with a growing
 * wait, and the user is told only the first time. Pure: the caller passes the clock.
 */
class OpenRetry(
    private val firstWaitMs: Long = FIRST_WAIT_MS,
    private val maxWaitMs: Long = MAX_WAIT_MS,
) {
    private class Failure(val count: Int, val retryAtMs: Long)

    private val failures = HashMap<Int, Failure>()

    /** True when [key] may be opened now: it never failed, or its wait is over. */
    fun mayOpen(key: Int, nowMs: Long): Boolean = failures[key]?.let { nowMs >= it.retryAtMs } ?: true

    /** Records a failed open. Returns true when this is the first failure, the one to report to the user. */
    fun failed(key: Int, nowMs: Long): Boolean {
        val count = (failures[key]?.count ?: 0) + 1
        val wait = (firstWaitMs shl (count - 1).coerceAtMost(MAX_SHIFT)).coerceAtMost(maxWaitMs)
        failures[key] = Failure(count, nowMs + wait)
        return count == 1
    }

    /** The asset opened: forget its failures. */
    fun opened(key: Int) {
        failures -= key
    }

    /** Milliseconds until the earliest pending retry, or null when nothing waits. */
    fun nextRetryInMs(nowMs: Long): Long? = failures.values.minOfOrNull { it.retryAtMs }?.let { (it - nowMs).coerceAtLeast(0) }

    private companion object {
        const val FIRST_WAIT_MS = 2_000L
        const val MAX_WAIT_MS = 60_000L
        const val MAX_SHIFT = 16
    }
}
