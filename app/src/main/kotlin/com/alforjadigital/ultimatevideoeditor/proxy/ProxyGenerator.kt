package com.alforjadigital.ultimatevideoeditor.proxy

import com.alforjadigital.ultimatevideoeditor.domain.SourceColorSpace
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportCodec
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportErrorCode
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportException
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportHandle
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportListener
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportRequest
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportRunner
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportSettings
import com.alforjadigital.ultimatevideoeditor.engine.export.VideoClipSpec
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

/** Makes the proxy of one job. One at a time; [cancelCurrent] may be called from any thread. */
interface ProxyTranscoder {
    /**
     * Blocks until the proxy of [entry] is written (returns the READY entry) or fails.
     * @throws ProxyException with the reason; the index then holds the outcome (removed or FAILED).
     */
    fun generate(entry: ProxyEntry, onProgress: (permille: Int) -> Unit): ProxyEntry

    fun cancelCurrent()

    /** Stops the running job but keeps what it has finished, so its next run carries on from there (playback, low memory). */
    fun yieldCurrent() = cancelCurrent()
}

/**
 * Makes proxies with the same offline engine the exporter uses: a one-clip movie at the source's own
 * frame rate and length, scaled down, H.264, no audio (sound always comes from the original). Because the
 * frame rate and the length are the source's, every timeline frame maps to the same frame of the proxy.
 * The encoder inserts a keyframe every second, which is what scrubbing needs. The movie is made in pieces ([ProxyChunks]) joined at
 * the end, so a job that is interrupted carries on from the first missing piece.
 *
 * HDR sources get an HLG 10-bit HEVC proxy (so the preview keeps their colours) where the device can encode one, and otherwise an
 * SDR Rec.709 H.264 stand-in, tone-mapped; [ProxyEntry.colorSpace] says which, and the preview reads the proxy as that.
 */
class ProxyGenerator(
    private val runner: ExportRunner,
    private val media: ProxyMediaAccess,
    private val index: ProxyIndex,
    private val clock: () -> Long = System::currentTimeMillis,
) : ProxyTranscoder {
    private val running = AtomicReference<ExportHandle?>(null)
    @Volatile private var cancelRequested = false
    @Volatile private var keepProgress = false

    override fun cancelCurrent() {
        keepProgress = false
        cancelRequested = true
        running.get()?.cancel()
    }

    override fun yieldCurrent() {
        keepProgress = true
        cancelRequested = true
        running.get()?.cancel()
    }

    override fun generate(entry: ProxyEntry, onProgress: (Int) -> Unit): ProxyEntry {
        cancelRequested = false
        keepProgress = false
        val job = entry.job
        val info = try {
            media.probe(job.uri)
        } catch (e: ProxyException) {
            fail(entry, e)
            throw e
        }
        val target = ProxyTargets.plan(info, job.fpsNum, job.fpsDen, entry.targetShortSide)
        if (target == null) {
            index.remove(entry.key)
            throw ProxyException(ProxyErrorCode.NOT_NEEDED, "The video is already small enough to edit without a proxy")
        }
        if (cancelRequested) return cancelled(entry)
        index.put(entry.copy(state = ProxyState.RUNNING, width = target.width, height = target.height, error = null))
        val part = index.partFileFor(entry.key)

        // An HDR source gets an HLG 10-bit proxy so the preview keeps its colours; a device whose encoder cannot do that gets the
        // SDR stand-in (tone-mapped), and the entry says so, so the preview and the screen can tell. A run that already fell back
        // left SDR pieces: it carries on in SDR, so the pieces of one proxy always match.
        val source = SourceColorSpace.fromId(job.colorSpace)
        val chunks = ProxyChunks.plan(job.durationFrames, job.fpsNum, job.fpsDen)
        var hdr = source != SourceColorSpace.SDR && index.chunkFiles(entry.key).none { it.name.endsWith(".s.mp4") }
        var error = encodeChunks(entry, job, target, chunks, part, hdr, onProgress)
        if (error != null && hdr && !cancelRequested && codeOf(error) == ProxyErrorCode.ENCODER_UNSUPPORTED) {
            index.deleteChunks(entry.key)
            hdr = false
            error = encodeChunks(entry, job, target, chunks, part, hdr, onProgress)
        }
        if (error == null) error = join(entry, job, target, chunks, part, hdr, onProgress)
        if (error != null) {
            part.delete()
            if (error.code == ExportErrorCode.CANCELLED) return cancelled(entry)
            val failure = ProxyException(codeOf(error), error.message ?: ProxyMessages.FAILED, error)
            fail(entry, failure)
            throw failure
        }
        index.deleteChunks(entry.key)
        val final = index.finalFileFor(entry.key)
        if (!part.isFile || part.length() == 0L || !(final.delete() || !final.exists()) || !part.renameTo(final)) {
            part.delete()
            val failure = ProxyException(ProxyErrorCode.IO, ProxyMessages.NOT_FINISHED)
            fail(entry, failure)
            throw failure
        }
        val now = clock()
        val ready = entry.copy(
            state = ProxyState.READY,
            width = target.width,
            height = target.height,
            fileName = final.name,
            bytes = final.length(),
            sourceBytes = media.sizeOf(job.uri).coerceAtLeast(0L),
            createdAtMs = now,
            lastUsedMs = now,
            error = null,
            colorSpace = if (hdr) SourceColorSpace.HLG.id else SourceColorSpace.SDR.id,
        )
        index.put(ready)
        return ready
    }

    /** Makes every piece that is not on disk yet, each into [part] and then renamed to its piece file. */
    private fun encodeChunks(
        entry: ProxyEntry,
        job: ProxyJob,
        target: ProxyTarget,
        chunks: List<ProxyChunk>,
        part: java.io.File,
        hdr: Boolean,
        onProgress: (Int) -> Unit,
    ): ExportException? {
        for (chunk in chunks) {
            val done = index.chunkFileFor(entry.key, chunk.index, hdr)
            if (done.isFile && done.length() > 0L) continue
            if (cancelRequested) return ExportException(ExportErrorCode.CANCELLED, ProxyMessages.CANCELLED)
            // A resumed job shows where it carries on from at once, not after its first piece.
            if (chunk.index > 0) onProgress(ProxyChunks.progress(chunk, 0, job.durationFrames))
            val error = encode(entry, job, target, part, hdr, chunk) { onProgress(ProxyChunks.progress(chunk, it, job.durationFrames)) }
            if (error != null) return error
            if (!part.isFile || part.length() == 0L || !part.renameTo(done)) return ExportException(ExportErrorCode.IO_ERROR, ProxyMessages.NOT_FINISHED)
        }
        return null
    }

    /**
     * Puts the pieces together into [part]. One piece is simply renamed; several are joined without re-encoding. Pieces the
     * device encoded with different parameter sets cannot be joined: the proxy is then made again in one piece.
     */
    private fun join(
        entry: ProxyEntry,
        job: ProxyJob,
        target: ProxyTarget,
        chunks: List<ProxyChunk>,
        part: java.io.File,
        hdr: Boolean,
        onProgress: (Int) -> Unit,
    ): ExportException? {
        val pieces = chunks.map { it.startFrame to index.chunkFileFor(entry.key, it.index, hdr) }
        part.delete()
        if (pieces.size == 1) {
            return if (pieces.single().second.renameTo(part)) null else ExportException(ExportErrorCode.IO_ERROR, ProxyMessages.NOT_FINISHED)
        }
        val joined = try {
            media.join(pieces, job.fpsNum, job.fpsDen, part)
        } catch (e: IOException) {
            return ExportException(ExportErrorCode.IO_ERROR, e.message ?: ProxyMessages.NOT_FINISHED)
        }
        if (joined) return null
        index.deleteChunks(entry.key)
        if (cancelRequested) return ExportException(ExportErrorCode.CANCELLED, ProxyMessages.CANCELLED)
        val whole = ProxyChunk(0, 0L, job.durationFrames)
        return encode(entry, job, target, part, hdr, whole, onProgress)
    }

    /**
     * Runs the one-clip movie into [part] (HLG 10-bit HEVC when [hdr], else SDR H.264) and returns how it failed, or null when it
     * finished. Opening the files can fail with a [ProxyException]; the engine owns the descriptors from the moment it is started.
     */
    private fun encode(
        entry: ProxyEntry,
        job: ProxyJob,
        target: ProxyTarget,
        part: java.io.File,
        hdr: Boolean,
        chunk: ProxyChunk,
        onProgress: (Int) -> Unit,
    ): ExportException? {
        part.delete()
        var sourceFd = -1
        var outputFd = -1
        try {
            sourceFd = media.openSource(job.uri)
            outputFd = media.openOutput(part)
        } catch (e: IOException) {
            if (sourceFd >= 0) media.close(sourceFd)
            if (outputFd >= 0) media.close(outputFd)
            part.delete()
            val error = ProxyException(ProxyErrorCode.IO, "${ProxyMessages.OPEN_PREFIX}${e.message}", e)
            fail(entry, error)
            throw error
        }

        val request = ExportRequest(
            settings = ExportSettings(
                width = target.width,
                height = target.height,
                fpsNum = job.fpsNum,
                fpsDen = job.fpsDen,
                codec = if (hdr) ExportCodec.HEVC else ExportCodec.H264,
                videoBitrate = target.bitrate,
                hdr = hdr,
            ),
            projectFpsNum = job.fpsNum,
            projectFpsDen = job.fpsDen,
            canvasWidth = target.width,
            canvasHeight = target.height,
            totalFrames = chunk.frames,
            assetFds = mapOf(ASSET_KEY to sourceFd),
            videoClips = listOf(
                VideoClipSpec(
                    startFrame = 0,
                    durationFrames = chunk.frames,
                    sourceInFrame = chunk.startFrame,
                    assetKey = ASSET_KEY,
                    layer = 0,
                    colorMode = SourceColorSpace.fromId(job.colorSpace).nativeModeValue,
                ),
            ),
            audioSnapshot = null,
            outputFd = outputFd,
        )

        val finished = CountDownLatch(1)
        val outcome = AtomicReference<ExportException?>(null)
        val handle = try {
            runner.start(
                request,
                object : ExportListener {
                    override fun onProgress(permille: Int) = onProgress(permille)

                    override fun onFinished(error: ExportException?) {
                        outcome.set(error)
                        finished.countDown()
                    }
                },
            )
        } catch (e: ExportException) {
            // The engine owns the descriptors from the call, even when it throws.
            return e
        }
        running.set(handle)
        if (cancelRequested) handle.cancel()
        try {
            finished.await()
        } finally {
            running.set(null)
            handle.close()
        }
        return outcome.get()
    }

    /**
     * A cancelled job leaves no trace: the user asked for it to stop. A job that yielded (playback, low memory) goes back to the
     * queue with the pieces it finished, so its next run carries on from there.
     */
    private fun cancelled(entry: ProxyEntry): Nothing {
        if (keepProgress) index.put(entry.copy(state = ProxyState.QUEUED, error = null)) else index.remove(entry.key)
        throw ProxyException(ProxyErrorCode.CANCELLED, ProxyMessages.CANCELLED)
    }

    private fun fail(entry: ProxyEntry, error: ProxyException) {
        index.deleteChunks(entry.key)
        index.put(entry.copy(state = ProxyState.FAILED, fileName = null, bytes = 0, error = error.message))
    }

    private fun codeOf(error: ExportException): ProxyErrorCode = when (error.code) {
        ExportErrorCode.UNSUPPORTED_FORMAT, ExportErrorCode.CODEC_ERROR -> ProxyErrorCode.ENCODER_UNSUPPORTED
        ExportErrorCode.IO_ERROR -> ProxyErrorCode.IO
        else -> ProxyErrorCode.ENGINE
    }

    internal companion object {
        /** The single source of the one-clip movie. */
        const val ASSET_KEY = 1L
    }
}
