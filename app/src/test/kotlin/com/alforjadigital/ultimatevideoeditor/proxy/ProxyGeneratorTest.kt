package com.alforjadigital.ultimatevideoeditor.proxy

import com.alforjadigital.ultimatevideoeditor.engine.export.ExportCodec
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportErrorCode
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.concurrent.thread

class ProxyGeneratorTest {
    @get:Rule val tmp = TemporaryFolder()

    private val media = FakeMedia()
    private val runner = FakeRunner(media)
    private val index by lazy { ProxyIndex(File(tmp.root, "proxies")) { 42L } }
    private val generator by lazy { ProxyGenerator(runner, media, index) { 42L } }

    private fun queued(asset: com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto = testAsset(), short: Int = 720): ProxyEntry {
        val job = jobOf(asset)
        val entry = ProxyEntry(ProxyKeys.of(job, short), job, ProxyState.QUEUED, short)
        index.put(entry)
        return entry
    }

    @Test
    fun `a proxy is a one-clip movie at the source frame rate and length, so every frame maps to the same frame`() {
        val asset = testAsset(frames = 450, fpsNum = 60000, fpsDen = 1001)
        media.infos[asset.uri] = UHD
        media.sizes[asset.uri] = 5_000_000
        generator.generate(queued(asset)) { }

        val request = runner.requests.single()
        assertEquals(60000, request.projectFpsNum)
        assertEquals(1001, request.projectFpsDen)
        assertEquals(60000, request.settings.fpsNum)
        assertEquals(1001, request.settings.fpsDen)
        assertEquals(450L, request.totalFrames)
        val clip = request.videoClips.single()
        assertEquals(0L, clip.startFrame)
        assertEquals(450L, clip.durationFrames)
        assertEquals(0L, clip.sourceInFrame)
        assertNull(clip.sourceFrames) // plain 1x: source frame = timeline frame
        assertEquals(1280, request.canvasWidth)
        assertEquals(720, request.canvasHeight)
        assertEquals(1280, request.settings.width)
        assertEquals(ExportCodec.H264, request.settings.codec)
        assertFalse(request.settings.hdr)
        assertNull(request.audioSnapshot) // sound always comes from the original
    }

    @Test
    fun `a successful job ends READY with the file renamed from its part`() {
        val asset = testAsset()
        media.infos[asset.uri] = UHD
        media.sizes[asset.uri] = 7_000_000
        val entry = queued(asset)

        val ready = generator.generate(entry) { }

        assertEquals(ProxyState.READY, ready.state)
        assertEquals(1000L, ready.bytes)
        assertEquals(7_000_000L, ready.sourceBytes)
        assertEquals(42L, ready.createdAtMs)
        assertEquals("${entry.key}.mp4", ready.fileName)
        assertTrue(index.finalFileFor(entry.key).isFile)
        assertFalse(index.partFileFor(entry.key).exists())
        assertEquals(ready, index.get(entry.key))
    }

    @Test
    fun `an HDR source is read with its own colour mode and the proxy keeps HDR (it was an SDR stand-in before 0_5_8)`() {
        val asset = testAsset(colorSpace = "Rec2020-HLG")
        media.infos[asset.uri] = UHD

        generator.generate(queued(asset)) { }

        assertEquals(1, runner.requests.single().videoClips.single().colorMode) // an HLG source
        assertTrue(runner.requests.single().settings.hdr) // written as HLG, so the preview shows the colours of the original
    }

    @Test
    fun `progress is passed on`() {
        val asset = testAsset()
        media.infos[asset.uri] = UHD
        val seen = ArrayList<Int>()

        generator.generate(queued(asset)) { seen += it }

        assertEquals(listOf(500), seen)
    }

    @Test
    fun `a video that is already small needs no proxy and leaves nothing behind`() {
        val asset = testAsset()
        media.infos[asset.uri] = SourceInfo(1280, 720)
        val entry = queued(asset)

        try {
            generator.generate(entry) { }
            fail("expected NOT_NEEDED")
        } catch (e: ProxyException) {
            assertEquals(ProxyErrorCode.NOT_NEEDED, e.code)
        }
        assertNull(index.get(entry.key))
        assertTrue(runner.requests.isEmpty())
    }

    @Test
    fun `an unreadable source fails the entry with a reason`() {
        val asset = testAsset() // no probe registered
        val entry = queued(asset)

        try {
            generator.generate(entry) { }
            fail("expected SOURCE_UNREADABLE")
        } catch (e: ProxyException) {
            assertEquals(ProxyErrorCode.SOURCE_UNREADABLE, e.code)
        }
        val failed = index.get(entry.key)!!
        assertEquals(ProxyState.FAILED, failed.state)
        assertNotNull(failed.error)
    }

    @Test
    fun `a source that cannot be opened closes what it opened and fails with IO`() {
        val asset = testAsset()
        media.infos[asset.uri] = UHD
        media.failOpenSource = true
        val entry = queued(asset)

        try {
            generator.generate(entry) { }
            fail("expected IO")
        } catch (e: ProxyException) {
            assertEquals(ProxyErrorCode.IO, e.code)
        }
        assertEquals(ProxyState.FAILED, index.get(entry.key)!!.state)
        assertFalse(index.partFileFor(entry.key).exists())
    }

    @Test
    fun `an encoder that cannot do it fails the entry and deletes the part`() {
        val asset = testAsset()
        media.infos[asset.uri] = UHD
        runner.behavior = { request, listener ->
            media.outputs.getValue(request.outputFd).writeBytes(ByteArray(10))
            listener.onFinished(ExportException(ExportErrorCode.UNSUPPORTED_FORMAT, "no AVC encoder"))
        }
        val entry = queued(asset)

        try {
            generator.generate(entry) { }
            fail("expected ENCODER_UNSUPPORTED")
        } catch (e: ProxyException) {
            assertEquals(ProxyErrorCode.ENCODER_UNSUPPORTED, e.code)
        }
        assertEquals(ProxyState.FAILED, index.get(entry.key)!!.state)
        assertFalse(index.partFileFor(entry.key).exists())
        assertFalse(index.finalFileFor(entry.key).exists())
    }

    @Test
    fun `an engine that refuses to start is reported without leaving a part file`() {
        val asset = testAsset()
        media.infos[asset.uri] = UHD
        runner.startError = ExportException(ExportErrorCode.NOT_INITIALIZED, "native engine missing")
        val entry = queued(asset)

        try {
            generator.generate(entry) { }
            fail("expected ENGINE")
        } catch (e: ProxyException) {
            assertEquals(ProxyErrorCode.ENGINE, e.code)
        }
        assertFalse(index.partFileFor(entry.key).exists())
    }

    @Test
    fun `an empty output is a failure, not a ready proxy`() {
        val asset = testAsset()
        media.infos[asset.uri] = UHD
        runner.behavior = { _, listener -> listener.onFinished(null) } // wrote nothing
        val entry = queued(asset)

        try {
            generator.generate(entry) { }
            fail("expected IO")
        } catch (e: ProxyException) {
            assertEquals(ProxyErrorCode.IO, e.code)
        }
        assertEquals(ProxyState.FAILED, index.get(entry.key)!!.state)
    }

    @Test
    fun `cancelling a running job leaves no trace`() {
        val asset = testAsset()
        media.infos[asset.uri] = UHD
        runner.behavior = { request, _ -> media.outputs.getValue(request.outputFd).writeBytes(ByteArray(10)) } // never finishes by itself
        val entry = queued(asset)
        var thrown: ProxyException? = null
        val worker = thread {
            try {
                generator.generate(entry) { }
            } catch (e: ProxyException) {
                thrown = e
            }
        }

        waitUntil { runner.requests.isNotEmpty() }
        generator.cancelCurrent()
        worker.join(5_000)

        assertEquals(ProxyErrorCode.CANCELLED, thrown?.code)
        assertNull(index.get(entry.key))
        assertFalse(index.partFileFor(entry.key).exists())
    }

    @Test
    fun `an HDR source gets an HLG 10-bit HEVC proxy that keeps its colours`() {
        for ((space, nativeMode) in listOf("Rec2020-HLG" to 1, "Rec2020-PQ" to 4)) {
            val asset = testAsset(id = "h-$space", colorSpace = space)
            media.infos[asset.uri] = UHD
            runner.requests.clear()

            val ready = generator.generate(queued(asset)) { }

            val request = runner.requests.single()
            assertEquals(ExportCodec.HEVC, request.settings.codec)
            assertTrue(request.settings.hdr)
            assertEquals(nativeMode, request.videoClips.single().colorMode) // the source is read as what it is, the output is HLG
            assertEquals("Rec2020-HLG", ready.colorSpace) // a PQ source is converted to HLG: the proxy file is HLG either way
        }
    }

    @Test
    fun `a device that cannot encode HDR gets the SDR stand-in and the entry says so`() {
        val asset = testAsset(colorSpace = "Rec2020-HLG")
        media.infos[asset.uri] = UHD
        val seen = ArrayList<Boolean>()
        runner.behavior = { request, listener ->
            seen += request.settings.hdr
            if (request.settings.hdr) {
                listener.onFinished(ExportException(ExportErrorCode.CODEC_ERROR, "no 10-bit encoder"))
            } else {
                media.outputs.getValue(request.outputFd).writeBytes(ByteArray(1000))
                listener.onFinished(null)
            }
        }

        val ready = generator.generate(queued(asset)) { }

        assertEquals(listOf(true, false), seen) // HDR first, then one SDR retry
        assertEquals(ExportCodec.H264, runner.requests.last().settings.codec)
        assertFalse(runner.requests.last().settings.hdr)
        assertEquals(ProxyState.READY, ready.state)
        assertEquals("Rec709-SDR", ready.colorSpace)
        assertEquals(SourceColorSpaceIds.SDR, index.get(ready.key)?.colorSpace)
    }

    @Test
    fun `an SDR source is never encoded as HDR and a failure that is not about the encoder is not retried`() {
        val sdr = testAsset(id = "s1")
        media.infos[sdr.uri] = UHD
        assertEquals("Rec709-SDR", generator.generate(queued(sdr)) { }.colorSpace)
        assertFalse(runner.requests.single().settings.hdr)

        val hdr = testAsset(id = "h1", colorSpace = "Rec2020-HLG")
        media.infos[hdr.uri] = UHD
        runner.requests.clear()
        runner.behavior = { _, listener -> listener.onFinished(ExportException(ExportErrorCode.IO_ERROR, "disk full")) }
        try {
            generator.generate(queued(hdr)) { }
            fail("the failure must reach the caller")
        } catch (e: ProxyException) {
            assertEquals(ProxyErrorCode.IO, e.code)
        }
        assertEquals(1, runner.requests.size) // an I/O failure is not a reason to try SDR
    }

    // A 30 fps clip of 1500 frames is made in 20 s pieces: 600 + 600 + 300.
    private fun longAsset() = testAsset(id = "long", frames = 1500).also {
        media.infos[it.uri] = UHD
    }

    @Test
    fun `a long clip is made in pieces, each reading its own stretch of the source, then joined in order`() {
        val asset = longAsset()
        val progress = ArrayList<Int>()

        val ready = generator.generate(queued(asset)) { progress += it }

        assertEquals(listOf(0L, 600L, 1200L), runner.requests.map { it.videoClips.single().sourceInFrame })
        assertEquals(listOf(600L, 600L, 300L), runner.requests.map { it.totalFrames })
        assertEquals(listOf(600L, 600L, 300L), runner.requests.map { it.videoClips.single().durationFrames })
        assertTrue(runner.requests.all { it.videoClips.single().startFrame == 0L })
        assertEquals(listOf(0L, 600L, 1200L), media.joins.single().map { it.first })
        assertEquals(ProxyState.READY, ready.state)
        assertEquals(3000L, ready.bytes) // the three pieces of the fake runner, joined
        assertTrue(index.chunkFiles(ready.key).isEmpty())
        assertFalse(index.partFileFor(ready.key).exists())
        assertEquals(progress.sorted(), progress) // the bar never goes back between pieces
        assertTrue(progress.last() >= 800)
    }

    @Test
    fun `a job that yields to playback keeps its finished pieces and the next run carries on from the first missing one`() {
        val asset = longAsset()
        val entry = queued(asset)
        val write = runner.behavior
        runner.behavior = { request, listener ->
            if (runner.requests.size == 2) {
                media.outputs.getValue(request.outputFd).writeBytes(ByteArray(10)) // half a piece
                generator.yieldCurrent()
                listener.onFinished(ExportException(ExportErrorCode.CANCELLED, "cancelled"))
            } else {
                write(request, listener)
            }
        }
        try {
            generator.generate(entry) { }
            fail("a yielded job ends as cancelled")
        } catch (e: ProxyException) {
            assertEquals(ProxyErrorCode.CANCELLED, e.code)
        }
        assertEquals(ProxyState.QUEUED, index.get(entry.key)?.state) // back in the queue, not forgotten
        assertEquals(1, index.chunkFiles(entry.key).size)
        assertFalse(index.partFileFor(entry.key).exists()) // the half-made piece is not kept

        runner.requests.clear()
        runner.behavior = write
        val ready = generator.generate(index.get(entry.key) ?: error("entry gone")) { }

        assertEquals(listOf(600L, 1200L), runner.requests.map { it.videoClips.single().sourceInFrame })
        assertEquals(ProxyState.READY, ready.state)
        assertTrue(index.chunkFiles(entry.key).isEmpty())
    }

    @Test
    fun `cancelling by hand deletes the finished pieces too`() {
        val asset = longAsset()
        val entry = queued(asset)
        val write = runner.behavior
        runner.behavior = { request, listener ->
            if (runner.requests.size == 2) {
                generator.cancelCurrent()
                listener.onFinished(ExportException(ExportErrorCode.CANCELLED, "cancelled"))
            } else {
                write(request, listener)
            }
        }
        try {
            generator.generate(entry) { }
            fail("a cancelled job ends as cancelled")
        } catch (e: ProxyException) {
            assertEquals(ProxyErrorCode.CANCELLED, e.code)
        }
        assertNull(index.get(entry.key))
        assertTrue(index.chunkFiles(entry.key).isEmpty())
    }

    @Test
    fun `pieces the device cannot join are thrown away and the proxy is made in one piece`() {
        val asset = longAsset()
        media.joinable = false

        val ready = generator.generate(queued(asset)) { }

        assertEquals(4, runner.requests.size)
        val whole = runner.requests.last()
        assertEquals(1500L, whole.totalFrames)
        assertEquals(0L, whole.videoClips.single().sourceInFrame)
        assertEquals(ProxyState.READY, ready.state)
        assertTrue(index.chunkFiles(ready.key).isEmpty())
    }

    @Test
    fun `an HDR proxy that fell back to SDR carries on in SDR, so its pieces always match`() {
        val asset = testAsset(id = "hdr-long", frames = 1500, colorSpace = "Rec2020-HLG")
        media.infos[asset.uri] = UHD
        val entry = queued(asset)
        index.chunkFileFor(entry.key, 0, hdr = false).writeBytes(ByteArray(1000))

        val ready = generator.generate(entry) { }

        assertEquals(listOf(600L, 1200L), runner.requests.map { it.videoClips.single().sourceInFrame })
        assertTrue(runner.requests.none { it.settings.hdr })
        assertEquals(SourceColorSpaceIds.SDR, ready.colorSpace)
    }
}

private object SourceColorSpaceIds {
    const val SDR = "Rec709-SDR"
}
