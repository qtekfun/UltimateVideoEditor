package com.alforjadigital.ultimatevideoeditor.ui.export

import com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto
import com.alforjadigital.ultimatevideoeditor.domain.Clip
import com.alforjadigital.ultimatevideoeditor.domain.FrameIndex
import com.alforjadigital.ultimatevideoeditor.domain.FrameRate
import com.alforjadigital.ultimatevideoeditor.domain.TitleContent
import com.alforjadigital.ultimatevideoeditor.domain.timeline
import com.alforjadigital.ultimatevideoeditor.domain.track
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportHandle
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportListener
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportRequest
import com.alforjadigital.ultimatevideoeditor.engine.export.ExportRunner
import com.alforjadigital.ultimatevideoeditor.engine.title.TitleBitmap
import com.alforjadigital.ultimatevideoeditor.engine.title.TitleRasterException
import com.alforjadigital.ultimatevideoeditor.engine.title.TitleRasterizer
import com.alforjadigital.ultimatevideoeditor.ui.text.english
import java.nio.ByteBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression: a project with a dozen titles closed the app when exported. Every title was drawn at the size of the canvas (about
 * 29 MB each) and all were held at once before the engine started, past the 256 MB the app may use. Titles now reach the engine
 * on request, like photos and stickers, so what is held is bounded by the engine's picture budget, not by the number of titles.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ExportTitlesOnDemandTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private class Io : ExportIO {
        private var next = 100
        override fun openAsset(uri: String) = next++
        override fun openOutput(uri: String) = next++
        override fun close(fd: Int) = Unit
        override fun deleteOutput(uri: String) = true
    }

    private class Runner : ExportRunner {
        var request: ExportRequest? = null
        override fun start(request: ExportRequest, listener: ExportListener): ExportHandle {
            this.request = request
            return object : ExportHandle {
                override fun cancel() = Unit
                override fun close() = Unit
            }
        }
    }

    /** Counts the drawings it makes and how many of their pixel buffers are still referenced. */
    private class CountingTitles(private val failOn: (TitleContent) -> Boolean = { false }) : TitleRasterizer {
        val drawn = ArrayList<String>()
        override fun rasterize(content: TitleContent, canvasWidth: Int, canvasHeight: Int): TitleBitmap {
            drawn += content.text
            if (failOn(content)) throw TitleRasterException("the font is missing")
            return TitleBitmap(64, 32, ByteBuffer.allocateDirect(64 * 32 * 4))
        }
    }

    private val video = MediaAssetDto("v", "content://v", 3600, 30, 1, "Rec709-SDR", hasVideo = true, hasAudio = false)

    private fun input(titles: Int) = ExportInput(
        projectId = "",
        projectName = "Titles",
        projectWidth = 3840,
        projectHeight = 2160,
        fps = FrameRate(30, 1),
        timeline = timeline(
            track(
                "v2",
                *Array(titles) { i -> Clip("t$i", null, FrameIndex(i * 60L), FrameIndex.ZERO, FrameIndex(60), title = TitleContent("Title $i")) },
            ),
            track("v1", Clip("c", "v", FrameIndex(0), FrameIndex.ZERO, FrameIndex(titles * 60L))),
        ),
        assets = listOf(video),
    )

    private fun start(titles: Int, rasterizer: TitleRasterizer, runner: Runner): ExportViewModel {
        val vm = ExportViewModel(Io(), runner, dispatcher, titleRasterizer = rasterizer)
        vm.onIntent(ExportIntent.Open(input(titles)))
        vm.onIntent(ExportIntent.LocationChosen("content://out/movie.mp4"))
        return vm
    }

    @Test
    fun `twelve titles are not handed to the engine up front`() {
        val runner = Runner()
        start(12, CountingTitles(), runner)
        val request = runner.request!!
        assertTrue("titles held up front: ${request.titles.size}", request.titles.isEmpty())
        val keys = request.videoClips.map { it.titleKey }.filter { it != 0 }.distinct()
        assertEquals(12, keys.size)
    }

    @Test
    fun `the engine pulls each title on request, at its own key`() {
        val rasterizer = CountingTitles()
        val runner = Runner()
        start(12, rasterizer, runner)
        val request = runner.request!!
        val provider = request.pictureProvider!!
        rasterizer.drawn.clear()
        for (key in request.videoClips.map { it.titleKey }.filter { it != 0 }.distinct()) {
            val title = provider.load(key)!!
            assertEquals(key, title.key)
            assertEquals(64 to 32, title.width to title.height)
        }
        assertEquals((0 until 12).map { "Title $it" }.toSet(), rasterizer.drawn.toSet())
        assertNull(provider.lastError)
    }

    @Test
    fun `a title that cannot be drawn still fails the export before the engine starts`() {
        val runner = Runner()
        val vm = start(3, CountingTitles(failOn = { it.text == "Title 1" }), runner)
        assertNull("the engine is never started", runner.request)
        val phase = vm.state.value.phase
        assertTrue("phase was $phase", phase is ExportPhase.Failed)
        assertTrue((phase as ExportPhase.Failed).message.english().contains("the font is missing"))
    }

    @Test
    fun `a title that fails during the export says why`() {
        val provider = StillPictureProvider(
            emptyMap(), { _, _, _ -> error("no stills") }, 1920, 1080,
            titles = mapOf(5 to TitleContent("x")), titleRasterizer = CountingTitles(failOn = { true }),
        )
        assertNull(provider.load(5))
        assertEquals("the font is missing", provider.lastError)
    }
}
