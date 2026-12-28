package com.alforjadigital.ultimatevideoeditor.proxy

import com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportErrorCode
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportException
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportHandle
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportListener
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportRequest
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportRunner
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun testAsset(
    id: String = "a1",
    uri: String = "content://media/$id",
    frames: Long = 300,
    fpsNum: Int = 30,
    fpsDen: Int = 1,
    colorSpace: String = "Rec709-SDR",
    hasVideo: Boolean = true,
    hasAudio: Boolean = true,
    isImage: Boolean = false,
) = MediaAssetDto(id, uri, frames, fpsNum, fpsDen, colorSpace, hasVideo = hasVideo, hasAudio = hasAudio, isImage = isImage)

internal val UHD = SourceInfo(width = 3840, height = 2160, bitrateBps = 80_000_000, sizeBytes = 1_000_000)

/** A fake media layer: probes come from [infos], descriptors are just numbers, outputs are real files. */
internal class FakeMedia(val infos: MutableMap<String, SourceInfo> = mutableMapOf(), val sizes: MutableMap<String, Long> = mutableMapOf()) : ProxyMediaAccess {
    val outputs = HashMap<Int, File>()
    val closed = ArrayList<Int>()
    var failOpenSource = false
    private var nextFd = 100

    override fun openSource(uri: String): Int {
        if (failOpenSource) throw IOException("denied")
        return nextFd++
    }

    override fun openOutput(file: File): Int {
        file.writeBytes(ByteArray(0))
        val fd = nextFd++
        outputs[fd] = file
        return fd
    }

    override fun close(fd: Int) {
        closed += fd
    }

    override fun sizeOf(uri: String): Long = sizes[uri] ?: -1L

    override fun probe(uri: String): SourceInfo = infos[uri] ?: throw ProxyException(ProxyErrorCode.SOURCE_UNREADABLE, "no such file")

    /** Each join: the start frame and name of every piece. */
    val joins = ArrayList<List<Pair<Long, String>>>()
    var joinable = true

    override fun join(pieces: List<Pair<Long, File>>, fpsNum: Int, fpsDen: Int, out: File): Boolean {
        joins += pieces.map { (start, file) -> start to file.name }
        if (!joinable) return false
        out.writeBytes(pieces.fold(ByteArray(0)) { bytes, (_, file) -> bytes + file.readBytes() })
        return true
    }
}

/** A fake exporter that records requests and, by default, writes 1000 bytes and finishes at once. */
internal class FakeRunner(private val media: FakeMedia) : ExportRunner {
    val requests = ArrayList<ExportRequest>()
    var startError: ExportException? = null
    var cancelCalls = 0
    var captured: ExportListener? = null
    var behavior: (ExportRequest, ExportListener) -> Unit = { request, listener ->
        media.outputs.getValue(request.outputFd).writeBytes(ByteArray(1000))
        listener.onProgress(500)
        listener.onFinished(null)
    }

    override fun start(request: ExportRequest, listener: ExportListener): ExportHandle {
        startError?.let { throw it }
        requests += request
        captured = listener
        behavior(request, listener)
        return object : ExportHandle {
            override fun cancel() {
                cancelCalls++
                captured?.onFinished(ExportException(ExportErrorCode.CANCELLED, "cancelled"))
            }

            override fun close() = Unit
        }
    }
}

/**
 * A transcoder that records the order of jobs and can be held back until released.
 *
 * [hold] keeps a started job RUNNING until the test counts it down; [gate] keeps a job from starting at all.
 * Both wait far longer than any [waitUntil] so a slow machine can never see the job finish by itself: a test
 * that sets one must release it in a `finally` (a timeout is only a safety net so the worker thread cannot leak).
 */
internal class FakeTranscoder(private val index: ProxyIndex) : ProxyTranscoder {
    val order = ArrayList<String>()
    @Volatile var hold: CountDownLatch? = null
    @Volatile var cancelled = false
    @Volatile var failWith: ProxyException? = null
    val started = CountDownLatch(1)
    @Volatile var gate: CountDownLatch? = null

    override fun generate(entry: ProxyEntry, onProgress: (Int) -> Unit): ProxyEntry {
        gate?.await(HOLD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        order += entry.key
        started.countDown()
        index.put(entry.copy(state = ProxyState.RUNNING))
        onProgress(500)
        hold?.await(HOLD_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (cancelled) {
            cancelled = false
            index.remove(entry.key)
            throw ProxyException(ProxyErrorCode.CANCELLED, "cancelled")
        }
        failWith?.let {
            index.put(entry.copy(state = ProxyState.FAILED, error = it.message))
            throw it
        }
        val file = index.finalFileFor(entry.key)
        file.writeBytes(ByteArray(100))
        val ready = entry.copy(state = ProxyState.READY, fileName = file.name, bytes = 100, width = 1280, height = 720, lastUsedMs = order.size.toLong())
        index.put(ready)
        return ready
    }

    override fun cancelCurrent() {
        cancelled = true
        hold?.countDown()
    }

    @Volatile var yields = 0

    override fun yieldCurrent() {
        yields++
        cancelCurrent()
    }
}

/** Longer than any [waitUntil]: a held job must never end by timing out before the test looks at it. */
internal const val HOLD_TIMEOUT_SECONDS = 60L

/** Waiting costs nothing once the condition holds, so the limit only matters when something is really stuck. */
internal fun waitUntil(timeoutMs: Long = 30_000, condition: () -> Boolean) {
    val end = System.nanoTime() + timeoutMs * 1_000_000
    while (!condition()) {
        check(System.nanoTime() < end) { "condition not met in ${timeoutMs}ms" }
        Thread.sleep(5)
    }
}

/** A READY entry with a real file of [bytes] bytes under [index]. */
internal fun readyEntry(index: ProxyIndex, key: String, bytes: Int = 100, lastUsed: Long = 1): ProxyEntry {
    val file = index.finalFileFor(key)
    file.writeBytes(ByteArray(bytes))
    val job = ProxyJob("content://$key", 300, 30, 1, "Rec709-SDR")
    return ProxyEntry(key, job, ProxyState.READY, 720, 1280, 720, file.name, bytes.toLong(), 0, 1, lastUsed)
}
