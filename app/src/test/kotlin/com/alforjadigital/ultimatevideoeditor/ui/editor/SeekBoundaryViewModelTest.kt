package com.alforjadigital.ultimatevideoeditor.ui.editor

import com.alforjadigital.ultimatevideoeditor.data.MediaImportException
import com.alforjadigital.ultimatevideoeditor.data.MediaImporter
import com.alforjadigital.ultimatevideoeditor.data.ProbedMedia
import com.alforjadigital.ultimatevideoeditor.data.ProjectError
import com.alforjadigital.ultimatevideoeditor.data.ProjectStore
import com.alforjadigital.ultimatevideoeditor.data.model.ClipDto
import com.alforjadigital.ultimatevideoeditor.data.model.MediaAssetDto
import com.alforjadigital.ultimatevideoeditor.data.model.ProjectDto
import com.alforjadigital.ultimatevideoeditor.data.model.ProjectSettingsDto
import com.alforjadigital.ultimatevideoeditor.data.model.TrackDto
import com.alforjadigital.ultimatevideoeditor.domain.FrameIndex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The transport buttons (start, frame steps, previous / next clip boundary, end) and loop playback
 * (DECISIONS "Transport buttons stop playback").
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeekBoundaryViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeStore(var project: ProjectDto?) : ProjectStore {
        override suspend fun load(id: String): ProjectDto = project ?: throw ProjectError.NotFound(id)

        override suspend fun save(project: ProjectDto) {
            this.project = project
        }
    }

    private object NoImporter : MediaImporter {
        override suspend fun import(uri: String): ProbedMedia = throw MediaImportException("Unsupported file")
    }

    private class FakeOutput : PlaybackOutput {
        val calls = mutableListOf<String>()
        var heard: Long? = null

        override fun play(fromFrame: Long) {
            calls += "play($fromFrame)"
        }

        override fun pause() {
            calls += "pause"
        }

        override fun seek(frame: Long) {
            calls += "seek($frame)"
        }

        override fun heardFrame(): Long? = heard
    }

    private val settings = ProjectSettingsDto(1920, 1080, 30, 1, "Rec709-SDR")
    private val asset = MediaAssetDto("a1", "content://m/a1", durationFrames = 600, nativeFpsNum = 30, nativeFpsDen = 1, colorSpace = "Rec709-SDR")

    private fun clipDto(id: String, start: Long) = ClipDto(id, "a1", timelineStartFrame = start, sourceInFrame = 0, sourceOutFrame = 100)

    /** Three 100 frame clips on the base: boundaries at 0, 100, 200 and 300. */
    private fun project() = ProjectDto(
        id = "p1",
        name = "Test",
        settings = settings,
        mediaLibrary = listOf(asset),
        tracks = listOf(
            TrackDto("v1", "video", 0, listOf(clipDto("c1", 0), clipDto("c2", 100), clipDto("c3", 200))),
            TrackDto("a1", "audio", 1),
        ),
    )

    private class Harness(val vm: EditorViewModel, val out: FakeOutput) {
        val state get() = vm.state.value
    }

    private fun TestScope.harness(): Harness {
        val vm = EditorViewModel("p1", FakeStore(project()), NoImporter, nanoClock = { testScheduler.currentTime * 1_000_000 })
        val out = FakeOutput().also { vm.playbackOutput = it }
        advanceUntilIdle()
        return Harness(vm, out)
    }

    @Test
    fun `next boundary while playing stops playback and lands exactly on the boundary`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TogglePlay)
        advanceTimeBy(1_500) // about frame 45
        assertTrue(h.state.isPlaying)
        h.out.calls.clear()

        h.vm.onIntent(EditorIntent.SeekNext)

        assertFalse(h.state.isPlaying)
        assertEquals(FrameIndex(100), h.state.playhead)
        assertEquals(listOf("pause", "seek(100)"), h.out.calls)
        advanceTimeBy(5_000)
        assertEquals(FrameIndex(100), h.state.playhead)
        assertFalse(h.state.isPlaying)
    }

    @Test
    fun `previous boundary while playing stops playback and lands exactly on the boundary`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.SetPlayhead(150))
        h.vm.onIntent(EditorIntent.TogglePlay)
        advanceTimeBy(500)
        assertTrue(h.state.isPlaying)
        h.out.calls.clear()

        h.vm.onIntent(EditorIntent.SeekPrevious)

        assertFalse(h.state.isPlaying)
        assertEquals(FrameIndex(100), h.state.playhead)
        assertEquals(listOf("pause", "seek(100)"), h.out.calls)
        advanceTimeBy(5_000)
        assertEquals(FrameIndex(100), h.state.playhead)
    }

    @Test
    fun `the boundary is chosen from where the playhead is, not from the audio clock`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TogglePlay)
        h.out.heard = 120
        advanceTimeBy(20)
        assertEquals(FrameIndex(120), h.state.playhead)

        h.vm.onIntent(EditorIntent.SeekNext)

        assertEquals(FrameIndex(200), h.state.playhead)
        h.out.heard = 260 // the stopped output must not drag the playhead along any more
        advanceTimeBy(1_000)
        assertEquals(FrameIndex(200), h.state.playhead)
    }

    @Test
    fun `with no boundary left in that direction playback still stops and the playhead stays`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TogglePlay)
        h.out.heard = 299
        advanceTimeBy(20)
        h.vm.onIntent(EditorIntent.SeekNext) // 300 is the last boundary
        assertEquals(FrameIndex(300), h.state.playhead)

        h.vm.onIntent(EditorIntent.SetPlayhead(10))
        h.vm.onIntent(EditorIntent.TogglePlay)
        h.vm.onIntent(EditorIntent.SeekPrevious) // the start of the timeline is a boundary too
        assertFalse(h.state.isPlaying)
        assertEquals(FrameIndex(0), h.state.playhead)

        h.vm.onIntent(EditorIntent.TogglePlay)
        h.vm.onIntent(EditorIntent.SeekPrevious) // already at the start: nothing before it
        assertFalse(h.state.isPlaying)
        assertEquals(FrameIndex(0), h.state.playhead)
    }

    @Test
    fun `the buttons keep working when paused`() = runTest(dispatcher) {
        val h = harness()

        h.vm.onIntent(EditorIntent.SeekNext)
        assertEquals(FrameIndex(100), h.state.playhead)
        h.vm.onIntent(EditorIntent.SeekNext)
        assertEquals(FrameIndex(200), h.state.playhead)
        h.vm.onIntent(EditorIntent.SeekPrevious)
        assertEquals(FrameIndex(100), h.state.playhead)
        assertFalse(h.state.isPlaying)
        assertEquals(listOf("seek(100)", "seek(200)", "seek(100)"), h.out.calls)
    }

    @Test
    fun `start and end stop playback and land on the first frame and right after the last clip`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.SetPlayhead(150))
        h.vm.onIntent(EditorIntent.TogglePlay)
        h.out.heard = 160
        advanceTimeBy(20)

        h.vm.onIntent(EditorIntent.SeekEnd)
        assertFalse(h.state.isPlaying)
        assertEquals(FrameIndex(300), h.state.playhead)

        h.vm.onIntent(EditorIntent.SeekStart)
        assertEquals(FrameIndex(0), h.state.playhead)
        h.out.heard = 260 // the stopped output must not drag the playhead along
        advanceTimeBy(1_000)
        assertEquals(FrameIndex(0), h.state.playhead)
        assertFalse(h.state.isPlaying)
    }

    @Test
    fun `a frame step moves exactly one frame, stops playback and stays inside the timeline`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.StepFrames(-1)) // at 0: nothing before it
        assertEquals(FrameIndex(0), h.state.playhead)
        h.vm.onIntent(EditorIntent.StepFrames(1))
        assertEquals(FrameIndex(1), h.state.playhead)

        h.vm.onIntent(EditorIntent.SetPlayhead(99))
        h.vm.onIntent(EditorIntent.TogglePlay)
        h.out.heard = 120
        advanceTimeBy(20)
        h.vm.onIntent(EditorIntent.StepFrames(-1))
        assertFalse(h.state.isPlaying)
        assertEquals(FrameIndex(119), h.state.playhead)

        h.vm.onIntent(EditorIntent.SeekEnd)
        h.vm.onIntent(EditorIntent.StepFrames(1)) // the end is the last place the playhead can go
        assertEquals(FrameIndex(300), h.state.playhead)
        h.vm.onIntent(EditorIntent.StepFrames(-1))
        assertEquals(FrameIndex(299), h.state.playhead)
    }

    @Test
    fun `without loop playback stops at the end`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TogglePlay)
        h.out.heard = 300
        advanceTimeBy(100)
        assertFalse(h.state.isPlaying)
        assertEquals(FrameIndex(300), h.state.playhead)
    }

    @Test
    fun `with loop playback goes on from the start at the end and keeps playing`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.ToggleLoop)
        assertTrue(h.state.loopPlayback)
        h.vm.onIntent(EditorIntent.SetPlayhead(250))
        h.vm.onIntent(EditorIntent.TogglePlay)
        h.out.calls.clear()
        h.out.heard = 300
        advanceTimeBy(20)

        assertTrue(h.state.isPlaying)
        assertEquals(FrameIndex(0), h.state.playhead)
        assertEquals(listOf("pause", "play(0)"), h.out.calls)

        h.out.heard = 12
        advanceTimeBy(20)
        assertTrue(h.state.isPlaying)
        assertEquals(FrameIndex(12), h.state.playhead)

        h.vm.onIntent(EditorIntent.ToggleLoop)
        h.out.heard = 300
        advanceTimeBy(20)
        assertFalse(h.state.isPlaying)
        assertEquals(FrameIndex(300), h.state.playhead)
    }

    @Test
    fun `a voice-over take suspends the loop so the end still ends the take`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.ToggleLoop)
        h.vm.onIntent(EditorIntent.VoiceTakeActive(true))
        h.vm.onIntent(EditorIntent.SetPlayhead(250))
        h.vm.onIntent(EditorIntent.TogglePlay)
        h.out.heard = 300
        advanceTimeBy(20)
        assertFalse(h.state.isPlaying)
        assertEquals(FrameIndex(300), h.state.playhead)
        assertTrue(h.state.loopPlayback) // still on for the next playback once the take is over
    }
}
