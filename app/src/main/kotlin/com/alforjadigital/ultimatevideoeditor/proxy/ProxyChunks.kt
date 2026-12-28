package com.alforjadigital.ultimatevideoeditor.proxy

import java.math.BigInteger

/** One piece of a proxy: [frames] frames of the source starting at [startFrame], made as its own small movie. */
data class ProxyChunk(val index: Int, val startFrame: Long, val frames: Long)

/**
 * A proxy is made in pieces of about [CHUNK_SECONDS] of source, each a finished file, then joined without re-encoding. When
 * the job is interrupted (playback, low memory, an export) only the piece being made is lost; the next run starts from the first
 * piece that is missing instead of from the beginning, so a long 4K clip gets made even if editing keeps interrupting it.
 */
object ProxyChunks {
    const val CHUNK_SECONDS = 20L

    fun plan(totalFrames: Long, fpsNum: Int, fpsDen: Int): List<ProxyChunk> {
        require(totalFrames > 0 && fpsNum > 0 && fpsDen > 0) { "invalid proxy length" }
        val size = maxOf(1L, (CHUNK_SECONDS * fpsNum + fpsDen - 1) / fpsDen)
        val chunks = ArrayList<ProxyChunk>()
        var start = 0L
        while (start < totalFrames) {
            val frames = minOf(size, totalFrames - start)
            chunks += ProxyChunk(chunks.size, start, frames)
            start += frames
        }
        return chunks
    }

    /** Overall progress (0..1000) while [chunk] is [permille] done. */
    fun progress(chunk: ProxyChunk, permille: Int, totalFrames: Long): Int {
        val done = chunk.startFrame + chunk.frames * permille.coerceIn(0, 1000) / 1000
        return (done * 1000 / totalFrames).toInt().coerceIn(0, 1000)
    }

    /** Frame -> microseconds, rounded half up: the same formula as the engine's `frameToUs` (encode/export_math.h). */
    fun frameToUs(frame: Long, fpsNum: Int, fpsDen: Int): Long =
        BigInteger.valueOf(frame).multiply(BigInteger.valueOf(1_000_000L * fpsDen)).add(BigInteger.valueOf(fpsNum / 2L))
            .divide(BigInteger.valueOf(fpsNum.toLong())).toLong()

    /** The frame a piece's sample time stands for (nearest), so it can be written at its exact time in the joined file. */
    fun usToFrame(us: Long, fpsNum: Int, fpsDen: Int): Long {
        val den = 1_000_000L * fpsDen
        return (BigInteger.valueOf(us).multiply(BigInteger.valueOf(fpsNum.toLong())).add(BigInteger.valueOf(den / 2))).divide(BigInteger.valueOf(den)).toLong()
    }

    /** Where a sample at [us] inside the piece that starts at [startFrame] goes in the joined proxy: identical to a one-piece export. */
    fun joinedUs(startFrame: Long, us: Long, fpsNum: Int, fpsDen: Int): Long =
        frameToUs(startFrame + usToFrame(us, fpsNum, fpsDen), fpsNum, fpsDen)
}
