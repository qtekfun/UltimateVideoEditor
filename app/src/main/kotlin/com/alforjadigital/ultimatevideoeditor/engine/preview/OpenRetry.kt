package com.alforjadigital.ultimatevideoeditor.engine.preview

/**
 * When the preview tries again to open an asset that failed to open. A failure used to drop the
 * clip's layer for the rest of the editing session, even when the cause was passing (a file still
 * being written, a codec busy with another app, a storage hiccup). Now it is retried with a growing
 * wait, and the user is told only the first time.
 *
 * A decoder that stops while its asset is open ([stopped]: a broken codec, or one the system took back for another app)
 * is replaced at once; one that keeps stopping waits longer each time. Pure: the caller passes the clock.
 */
class OpenRetry(
    private val firstWaitMs: Long = FIRST_WAIT_MS,
    private val maxWaitMs: Long = MAX_WAIT_MS,
    private val stableMs: Long = STABLE_MS,
) {
    private class Failure(val count: Int, val retryAtMs: Long)

    private val failures = HashMap<Int, Failure>()

    private class Stop(val count: Int, val atMs: Long)

    /** Survives a successful open, or a decoder that opens and stops again would be reopened in a tight loop. */
    private val stops = HashMap<Int, Stop>()

    /** True when [key] may be opened now: it never failed, or its wait is over. */
    fun mayOpen(key: Int, nowMs: Long): Boolean = failures[key]?.let { nowMs >= it.retryAtMs } ?: true

    /** Records a failed open. Returns true when this is the first failure, the one to report to the user. */
    fun failed(key: Int, nowMs: Long): Boolean {
        val count = (failures[key]?.count ?: 0) + 1
        failures[key] = Failure(count, nowMs + waitAfter(count))
        return count == 1
    }

    /**
     * Records that the decoder of the open asset [key] stopped. It may be opened again now, unless it had already stopped
     * less than [stableMs] ago. Returns true when it did, that is when a fresh decoder has not helped and the user should know.
     */
    fun stopped(key: Int, nowMs: Long): Boolean {
        val last = stops[key]?.takeIf { nowMs - it.atMs < stableMs + waitAfter(it.count - 1) }
        val count = (last?.count ?: 0) + 1
        stops[key] = Stop(count, nowMs)
        // Count 0: should the reopen fail, that is the first failed open and is reported.
        failures[key] = Failure(0, nowMs + waitAfter(count - 1))
        return count > 1
    }

    private fun waitAfter(count: Int): Long =
        if (count <= 0) 0 else (firstWaitMs shl (count - 1).coerceAtMost(MAX_SHIFT)).coerceAtMost(maxWaitMs)

    /** The asset opened: forget its failures. */
    fun opened(key: Int) {
        failures -= key
    }

    /**
     * Milliseconds until the earliest retry still to come, or null when nothing waits. One that is already due does not count (its
     * clip may be off screen and stay due for long), or it would hide the wait of the others.
     */
    fun nextRetryInMs(nowMs: Long): Long? = failures.values.filter { it.retryAtMs > nowMs }.minOfOrNull { it.retryAtMs - nowMs }

    private companion object {
        const val FIRST_WAIT_MS = 2_000L
        const val MAX_WAIT_MS = 60_000L
        const val STABLE_MS = 30_000L
        const val MAX_SHIFT = 16
    }
}
