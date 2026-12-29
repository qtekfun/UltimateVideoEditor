package com.alforjadigital.ultimatevideoeditor.proxy

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.alforjadigital.ultimatevideoeditor.engine.export.NativeExportRunner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Makes a real proxy of a real file on the device with the real engine. The source is given by the
 * instrumentation argument `proxySource` (a file the app can read); without it the test is skipped.
 * The frame rate and length come from `proxyFrames` and `proxyFpsNum` (defaults: 240 frames at 30).
 */
@RunWith(AndroidJUnit4::class)
class ProxyGenerationInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()

    private class Setup(val source: File, val frames: Long, val fpsNum: Int, val dir: File, val index: ProxyIndex, val generator: ProxyGenerator, val entry: ProxyEntry)

    private fun setup(): Setup {
        val sourcePath = args.getString("proxySource")
        assumeTrue("no proxySource argument", sourcePath != null)
        val source = File(checkNotNull(sourcePath))
        assertTrue("source not readable: $source", source.canRead())
        val frames = args.getString("proxyFrames")?.toLong() ?: 240L
        val fpsNum = args.getString("proxyFpsNum")?.toInt() ?: 30
        val dir = File(context.cacheDir, "proxy-test-${System.nanoTime()}")
        val index = ProxyIndex(dir)
        val generator = ProxyGenerator(NativeExportRunner(), AndroidProxyMediaAccess(context), index)
        val job = ProxyJob(android.net.Uri.fromFile(source).toString(), frames, fpsNum, 1, "Rec709-SDR")
        val entry = ProxyEntry(ProxyKeys.of(job, 720), job, ProxyState.QUEUED, 720)
        index.put(entry)
        return Setup(source, frames, fpsNum, dir, index, generator, entry)
    }

    @Test
    fun aProxyOfAHeavyVideoKeepsFrameRateAndLengthAndHasNoAudio() {
        val t = setup()
        try {
            val started = System.nanoTime()
            var lastPermille = 0
            val ready = t.generator.generate(t.entry) { lastPermille = it }
            val seconds = (System.nanoTime() - started) / 1e9
            Log.i("ProxyTest", "proxy made in %.1f s for %d frames (%d permille at last report), %d bytes".format(seconds, t.frames, lastPermille, ready.bytes))
            assertEquals(ProxyState.READY, ready.state)
            checkProxy(t, ready)
        } finally {
            t.dir.deleteRecursively()
        }
    }

    /**
     * A proxy interrupted in its second piece (as playback or low memory does) carries on from there: the next run does not
     * make the first piece again, and the joined file is the same movie a single run gives. Needs a source longer than one piece
     * ([ProxyChunks.CHUNK_SECONDS]).
     */
    @Test
    fun anInterruptedProxyCarriesOnAndTheJoinedFileIsWhole() {
        val t = setup()
        val pieces = ProxyChunks.plan(t.frames, t.fpsNum, 1)
        assumeTrue("the source fits in one piece", pieces.size >= 2)
        try {
            val firstPieceEnd = ProxyChunks.progress(pieces[1], 0, t.frames)
            var yielded = false
            try {
                t.generator.generate(t.entry) { permille ->
                    if (!yielded && permille > firstPieceEnd) {
                        yielded = true
                        t.generator.yieldCurrent()
                    }
                }
            } catch (e: ProxyException) {
                assertEquals(ProxyErrorCode.CANCELLED, e.code)
            }
            assertTrue("the job was interrupted", yielded)
            assertEquals(ProxyState.QUEUED, t.index.get(t.entry.key)?.state)
            assertEquals("the first piece is kept", 1, t.index.chunkFiles(t.entry.key).size)

            var firstReport = -1
            val ready = t.generator.generate(checkNotNull(t.index.get(t.entry.key))) { if (firstReport < 0) firstReport = it }
            assertTrue("the second run starts where the first stopped ($firstReport)", firstReport >= firstPieceEnd)
            assertEquals(ProxyState.READY, ready.state)
            checkProxy(t, ready)
        } finally {
            t.dir.deleteRecursively()
        }
    }

    private fun checkProxy(t: Setup, ready: ProxyEntry) {
        val file = checkNotNull(t.index.fileOf(ready))
        assertTrue(file.length() > 0)
        assertFalse(t.index.partFileFor(t.entry.key).exists())
        assertTrue("no pieces left behind", t.index.chunkFiles(t.entry.key).isEmpty())
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            val formats = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            val video = formats.single { it.getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            assertEquals("a proxy has no audio track", 1, formats.size)
            assertEquals(1280, video.getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(720, video.getInteger(MediaFormat.KEY_HEIGHT))
            // Every frame at its own time, as in a one-piece export: no gap, no repeat at a join, the length and rate of the source.
            extractor.selectTrack(formats.indexOf(video))
            val times = ArrayList<Long>()
            while (extractor.sampleTime >= 0) {
                times += extractor.sampleTime
                extractor.advance()
            }
            times.sort()
            Log.i("ProxyTest", "proxy has ${times.size} frames, last pts ${times.lastOrNull()} us")
            assertEquals("same frame count as the source", t.frames, times.size.toLong())
            val halfFrameUs = 500_000L / t.fpsNum
            times.forEachIndexed { i, us ->
                val expected = ProxyChunks.frameToUs(i.toLong(), t.fpsNum, 1)
                assertTrue("frame $i at $us us, expected $expected", kotlin.math.abs(us - expected) < halfFrameUs)
            }
        } finally {
            extractor.release()
        }
        assertEquals("every frame decodes, across the joins too", t.frames, decodedFrames(file))
    }

    private fun decodedFrames(file: File): Long {
        val extractor = MediaExtractor()
        extractor.setDataSource(file.absolutePath)
        val format = extractor.getTrackFormat(0)
        extractor.selectTrack(0)
        val codec = MediaCodec.createDecoderByType(checkNotNull(format.getString(MediaFormat.KEY_MIME)))
        var decoded = 0L
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            val deadline = System.nanoTime() + 300_000_000_000L
            while (true) {
                check(System.nanoTime() < deadline) { "decoding the proxy stalled after $decoded frames" }
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val size = extractor.readSampleData(checkNotNull(codec.getInputBuffer(inIndex)), 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outIndex >= 0) {
                    if (info.size > 0) decoded++
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            codec.release()
            extractor.release()
        }
        return decoded
    }
}
