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
import com.alforjadigital.ultimatevideoeditor.domain.Clip
import com.alforjadigital.ultimatevideoeditor.domain.DropKind
import androidx.compose.ui.geometry.Offset
import com.alforjadigital.ultimatevideoeditor.engine.timeline.HitKind
import com.alforjadigital.ultimatevideoeditor.engine.timeline.TimelineHit
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.AssetKind
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.RootBounds
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.TrayCarry
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.TrayDragController
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.TrayDragSink
import com.alforjadigital.ultimatevideoeditor.ui.editor.tray.TrayPointer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Dragging media from the tray (or from another app) onto the timeline, and the tray's own library edits. */
@OptIn(ExperimentalCoroutinesApi::class)
class TrayViewModelTest {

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

    private class FakeImporter(val media: Map<String, ProbedMedia>) : MediaImporter {
        override suspend fun import(uri: String): ProbedMedia = media[uri] ?: throw MediaImportException("Unsupported file")
    }

    private val settings = ProjectSettingsDto(1920, 1080, 30, 1, "Rec709-SDR")
    private val video = MediaAssetDto("vid", "content://m/vid", 300, 30, 1, "Rec709-SDR", hasVideo = true, hasAudio = false)
    private val sound = MediaAssetDto("snd", "content://m/snd", 240, 30, 1, "Rec709-SDR", hasVideo = false, hasAudio = true)
    private val newVideo = ProbedMedia(10_000_000, 30, 1, "Rec709-SDR", hasVideo = true, hasAudio = false)
    private val newAudio = ProbedMedia(4_000_000, 0, 0, "Rec709-SDR", hasVideo = false, hasAudio = true)

    // Lane indexes: 0 = v2 (overlay), 1 = v1 (base), 2 = a1. While a video or photo is carried the canvas also shows the
    // 'new lane' row on top, so for those drags the shown indexes are 0 = new lane, 1 = v2, 2 = v1, 3 = a1.
    private val withOverlay = listOf(
        TrackDto("v2", "video", 0, listOf(ClipDto("o1", "vid", 300, 0, 60))),
        TrackDto("v1", "video", 1, listOf(ClipDto("c1", "vid", 0, 0, 100), ClipDto("c2", "vid", 100, 0, 100))),
        TrackDto("a1", "audio", 2),
    )

    // Only the base and an audio lane: shown while a video is carried as 0 = new lane, 1 = v1, 2 = a1.
    private val baseOnly = listOf(
        TrackDto("v1", "video", 0, listOf(ClipDto("c1", "vid", 0, 0, 100), ClipDto("c2", "vid", 100, 0, 100))),
        TrackDto("a1", "audio", 1),
    )

    private fun project(tracks: List<TrackDto> = withOverlay) = ProjectDto(
        id = "p1", name = "T", settings = settings, mediaLibrary = listOf(video, sound), tracks = tracks,
    )

    private class Harness(val vm: EditorViewModel, val store: FakeStore, val effects: MutableList<EditorEffect>) {
        val state get() = vm.state.value
        fun clips(trackId: String): List<Clip> = state.timeline.track(trackId)?.clips.orEmpty()
        fun layout(trackId: String) = clips(trackId).map { Triple(it.id, it.timelineStart.value, it.timelineEnd.value) }

        /** Selects [clipId] by a tap on it, which also makes its lane the selected one. */
        fun select(clipId: String) {
            val ordered = state.visibleTimeline.tracks.flatMap { it.clips }.map { it.id }
            val key = vm.snapshotOf(state).clips[ordered.indexOf(clipId)].clipKey
            val lane = state.timeline.tracks.indexOfFirst { t -> t.clips.any { it.id == clipId } }
            vm.onIntent(EditorIntent.TapTimeline(TimelineHit(HitKind.CLIP, lane, key, 0)))
            check(state.selectedClipId == clipId)
        }
    }

    /** The project's own files are readable (an unknown file would be flagged missing at load). */
    private fun known(vararg extra: Pair<String, ProbedMedia>) = FakeImporter(
        mapOf(
            "content://m/vid" to ProbedMedia(10_000_000, 30, 1, "Rec709-SDR", hasVideo = true, hasAudio = false),
            "content://m/snd" to ProbedMedia(8_000_000, 0, 0, "Rec709-SDR", hasVideo = false, hasAudio = true),
        ) + extra,
    )

    private fun TestScope.harness(importer: MediaImporter = known(), tracks: List<TrackDto> = withOverlay): Harness {
        var counter = 0
        val store = FakeStore(project(tracks))
        val vm = EditorViewModel("p1", store, importer, idGenerator = { "n${counter++}" })
        val effects = mutableListOf<EditorEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.effects.collect { effects += it } }
        advanceUntilIdle()
        return Harness(vm, store, effects)
    }

    private fun Harness.move(frame: Long, lane: Int, zone: DragZone = DragZone.LANES) =
        vm.onIntent(EditorIntent.TrayDragMove(frame, lane, zone))

    // region dragging an asset from the tray

    @Test
    fun `near a cut on the base the indicator shows an insert and a release inserts and selects the clip`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        h.move(104, lane = 2)

        assertEquals(DropKind.INSERT, h.state.dropHint?.kind)
        assertEquals("v1", h.state.dropHint?.trackId)
        assertEquals(100L, h.state.dropHint?.startFrame)

        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))

        val base = h.clips("v1")
        assertEquals(3, base.size)
        assertEquals(100L, base[1].timelineStart.value)
        assertEquals(300L, base[1].durationFrames)
        assertEquals(400L, base[2].timelineStart.value)
        assertEquals(base[1].id, h.state.selectedClipId)
        assertNull(h.state.dropHint)
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())

        h.vm.onIntent(EditorIntent.Undo)
        assertEquals(2, h.clips("v1").size)
    }

    @Test
    fun `over the body of a base clip the indicator shows an overwrite`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        h.move(150, lane = 2)

        assertEquals(DropKind.OVERWRITE, h.state.dropHint?.kind)
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))

        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())
        assertTrue(h.clips("v1").any { it.timelineStart.value == 150L && it.assetId == "vid" })
    }

    @Test
    fun `free space on an overlay lane is shown as the range the clip will cover and places the clip`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        h.move(20, lane = 1)

        assertEquals(DropKind.OVERWRITE, h.state.dropHint?.kind)
        assertEquals("v2", h.state.dropHint?.trackId)
        assertEquals(20L, h.state.dropHint?.startFrame)
        assertEquals(320L, h.state.dropHint?.endFrame)

        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertTrue(h.clips("v2").any { it.timelineStart.value == 20L && it.assetId == "vid" })
    }

    @Test
    fun `above the lanes a new lane is shown and created on release in one undo step`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        h.move(40, lane = -1, zone = DragZone.ABOVE_LANES)

        assertEquals(DropKind.NEW_LANE, h.state.dropHint?.kind)
        // The canvas draws the placeholder on a lane of the timeline it shows, so one is in the preview.
        val laneId = checkNotNull(h.state.dropHint?.trackId)
        assertNotNull(h.state.dragPreview?.track(laneId))
        assertEquals(3, h.state.timeline.tracks.size)

        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertEquals(4, h.state.timeline.tracks.size)
        val top = h.state.timeline.tracks.first()
        assertEquals(listOf("vid"), top.clips.map { it.assetId })
        assertEquals(40L, top.clips.single().timelineStart.value)

        h.vm.onIntent(EditorIntent.Undo)
        assertEquals(3, h.state.timeline.tracks.size)
    }

    @Test
    fun `a carried video shows the new-lane row from the start, and letting go on it makes the lane in one undo step`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        // Before the finger reaches the timeline the row is already there, above the top video lane, for it to aim at.
        assertEquals(listOf(DROP_LANE_ID, "v2", "v1", "a1"), h.state.dragPreview?.tracks?.map { it.id })
        assertEquals(3, h.state.timeline.tracks.size)

        h.move(40, lane = 0)
        assertEquals(DropKind.NEW_LANE, h.state.dropHint?.kind)
        assertEquals(DROP_LANE_ID, h.state.dropHint?.trackId)
        assertEquals(DropKind.NEW_LANE, h.state.trayDrop?.kind)

        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertEquals(4, h.state.timeline.tracks.size)
        val top = h.state.timeline.tracks.first()
        assertEquals(listOf("vid"), top.clips.map { it.assetId })
        assertEquals(40L, top.clips.single().timelineStart.value)
        assertNull(h.state.dragPreview)
        assertNull(h.state.trayDrop)
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())

        h.vm.onIntent(EditorIntent.Undo)
        assertEquals(3, h.state.timeline.tracks.size)
    }

    @Test
    fun `the lane under the new-lane row is itself, also straight after the row`() = runTest(dispatcher) {
        // The row is on screen all along, so nothing shifts under the finger and nothing may hold 'new lane' once it leaves the row.
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        repeat(2) {
            h.move(20, lane = 0)
            assertEquals(DropKind.NEW_LANE, h.state.dropHint?.kind)
            h.move(20, lane = 1)
            assertEquals("v2", h.state.dropHint?.trackId)
            assertEquals(DropKind.OVERWRITE, h.state.dropHint?.kind)
            h.move(20, lane = -1, zone = DragZone.ABOVE_LANES)
            assertEquals(DropKind.NEW_LANE, h.state.dropHint?.kind)
            h.move(20, lane = 1)
            assertEquals("v2", h.state.dropHint?.trackId)
        }
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertEquals(3, h.state.timeline.tracks.size)
        assertTrue(h.clips("v2").any { it.assetId == "vid" && it.timelineStart.value == 20L })
    }

    @Test
    fun `leaving the timeline keeps the new-lane row, and a cancel removes it and changes nothing`() = runTest(dispatcher) {
        val h = harness()
        val before = h.state.timeline
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        h.move(40, lane = 0)
        h.vm.onIntent(EditorIntent.TrayDragLeave)
        assertNull(h.state.dropHint)
        assertNull(h.state.trayDrop)
        assertEquals(DROP_LANE_ID, h.state.dragPreview?.tracks?.first()?.id)

        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = false))
        assertNull(h.state.dragPreview)
        assertEquals(before, h.state.timeline)
    }

    @Test
    fun `carried sound offers no new-lane row`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("snd"))
        assertNull(h.state.dragPreview)
        h.move(50, lane = 2)
        assertNull(h.state.dragPreview)
        assertEquals("a1", h.state.dropHint?.trackId)
    }

    @Test
    fun `the label at the finger names the lane and what letting go does`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        h.move(104, lane = 2)
        assertEquals(TrayDropLabel("V1", DropKind.INSERT), h.state.trayDrop)
        h.move(150, lane = 2)
        assertEquals(TrayDropLabel("V1", DropKind.OVERWRITE), h.state.trayDrop)
        // Free space on the overlay lane (the 300-frame clip ends where o1 starts) is a plain placement, though the canvas tints
        // the range like an overwrite.
        h.move(0, lane = 1)
        assertEquals(TrayDropLabel("V2", DropKind.MOVE), h.state.trayDrop)
        h.move(310, lane = 1)
        assertEquals(TrayDropLabel("V2", DropKind.OVERWRITE), h.state.trayDrop)
        h.move(10, lane = -1, zone = DragZone.OUTSIDE)
        assertEquals(TrayDropLabel(null, DropKind.CANCEL), h.state.trayDrop)
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = false))
        assertNull(h.state.trayDrop)
    }

    private val picture = ProbedMedia(0, 30, 1, "Rec709-SDR", hasVideo = false, hasAudio = false, isImage = true)

    /** Three photos in the tray (not on the timeline), in the order given; returns their asset ids. */
    private fun TestScope.photos(h: Harness, vararg uris: String): List<String> {
        h.vm.onIntent(EditorIntent.ImportToTray(uris.toList()))
        advanceUntilIdle()
        return uris.map { uri -> h.state.assets.single { it.uri == uri }.id }
    }

    private val pics = arrayOf("content://ph/1", "content://ph/2", "content://ph/3")

    @Test
    fun `picked photos carried together land in a row on a new lane, in the order picked, in one undo step`() = runTest(dispatcher) {
        val h = harness(known(*pics.map { it to picture }.toTypedArray()))
        val ids = photos(h, *pics)
        val picked = listOf(ids[2], ids[0], ids[1])
        h.vm.onIntent(EditorIntent.TrayDragStart(ids[0], picked))
        h.move(30, lane = 0)
        assertEquals(DropKind.NEW_LANE, h.state.dropHint?.kind)
        // The indicator covers the whole row: three photos of 5 s (150 frames) each.
        assertEquals(30L + 450L, h.state.dropHint?.endFrame)

        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        val top = h.state.timeline.tracks.first()
        assertEquals(4, h.state.timeline.tracks.size)
        assertEquals(picked, top.clips.map { it.assetId })
        assertEquals(listOf(30L, 180L, 330L), top.clips.map { it.timelineStart.value })
        assertEquals(top.clips.last().id, h.state.selectedClipId)
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())

        h.vm.onIntent(EditorIntent.Undo)
        assertEquals(3, h.state.timeline.tracks.size)
    }

    @Test
    fun `picked photos carried into a cut of the base go in together and the rest of the base moves after them`() = runTest(dispatcher) {
        val h = harness(known(*pics.map { it to picture }.toTypedArray()))
        val ids = photos(h, *pics)
        h.vm.onIntent(EditorIntent.TrayDragStart(ids[1], ids))
        h.move(104, lane = 2)
        assertEquals(TrayDropLabel("V1", DropKind.INSERT), h.state.trayDrop)
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))

        assertEquals(listOf("c1") + ids.indices.map { "p$it" } + "c2", h.clips("v1").map { c -> ids.indexOf(c.assetId).let { if (it >= 0) "p$it" else c.id } })
        assertEquals(550L, h.clips("v1").last().timelineStart.value)
        // The playhead waits after the row, ready for what comes next.
        assertEquals(550L, h.state.playhead.value)
        h.vm.onIntent(EditorIntent.Undo)
        assertEquals(listOf("c1", "c2"), h.clips("v1").map { it.id })
    }

    @Test
    fun `sound picked with photos stays behind, and a cancelled group places nothing`() = runTest(dispatcher) {
        val h = harness(known(*pics.map { it to picture }.toTypedArray()))
        val ids = photos(h, pics[0], pics[1])
        val before = h.state.timeline
        h.vm.onIntent(EditorIntent.TrayDragStart(ids[0], listOf(ids[0], "snd", ids[1])))
        h.move(10, lane = -1, zone = DragZone.OUTSIDE)
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertEquals(before, h.state.timeline)

        h.vm.onIntent(EditorIntent.TrayDragStart(ids[0], listOf(ids[0], "snd", ids[1])))
        h.move(0, lane = 0)
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertEquals(listOf(ids[0], ids[1]), h.state.timeline.tracks.first().clips.map { it.assetId })
        assertTrue(h.clips("a1").isEmpty())
    }

    @Test
    fun `an audio asset cancels over a video lane and lands on an audio lane`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("snd"))
        h.move(50, lane = 1)
        assertEquals(DropKind.CANCEL, h.state.dropHint?.kind)
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertEquals(2, h.clips("v1").size)
        assertTrue(h.clips("a1").isEmpty())
        assertTrue(h.state.timeline.tracks.sumOf { it.clips.size } == 3)

        h.vm.onIntent(EditorIntent.TrayDragStart("snd"))
        h.move(50, lane = 2)
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertEquals(listOf(Triple(h.clips("a1")[0].id, 50L, 290L)), h.layout("a1"))
    }

    @Test
    fun `leaving the canvas hides the indicator, coming back shows it, and a cancel changes nothing`() = runTest(dispatcher) {
        val h = harness()
        val before = h.state.timeline
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        h.move(104, lane = 2)
        assertNotNull(h.state.dropHint)

        h.vm.onIntent(EditorIntent.TrayDragLeave)
        assertNull(h.state.dropHint)
        h.move(104, lane = 2)
        assertEquals(DropKind.INSERT, h.state.dropHint?.kind)

        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = false))
        assertNull(h.state.dropHint)
        assertEquals(before, h.state.timeline)
        // With the session gone, a release is ignored.
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertEquals(before, h.state.timeline)
    }

    @Test
    fun `dragging off every lane cancels and a release does nothing`() = runTest(dispatcher) {
        val h = harness()
        val before = h.state.timeline
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        h.move(10, lane = -1, zone = DragZone.OUTSIDE)
        assertEquals(DropKind.CANCEL, h.state.dropHint?.kind)
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertEquals(before, h.state.timeline)
    }

    @Test
    fun `a carried asset whose start is pulled onto a clip edge shows the snap line, and leaving or releasing clears it`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("snd"))
        // The clip edge of the overlay clip at frame 300 is a target; 2 frames short of it the audio start snaps there.
        h.move(298, lane = 2)
        assertEquals(DropKind.OVERWRITE, h.state.dropHint?.kind)
        assertEquals(300L, h.state.dropHint?.startFrame)
        assertEquals(300L, h.state.dragOverlay?.guideFrame)
        assertEquals(emptyList<String>(), h.state.dragOverlay?.clipIds)

        // Well away from every edge: no snap, no line.
        h.move(150, lane = 2)
        assertNull(h.state.dragOverlay)

        h.move(298, lane = 2)
        assertNotNull(h.state.dragOverlay)
        h.vm.onIntent(EditorIntent.TrayDragLeave)
        assertNull(h.state.dragOverlay)

        h.move(298, lane = 2)
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        assertNull(h.state.dragOverlay)
        assertEquals(300L, h.clips("a1").single().timelineStart.value)
    }

    @Test
    fun `an insert on the base has no snap line`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        h.move(104, lane = 2)
        assertEquals(DropKind.INSERT, h.state.dropHint?.kind)
        assertNull(h.state.dragOverlay)
    }

    // The whole chain of a tile drag below the gesture: root pointer samples -> controller -> TimelineTrayDrop -> intents -> editor.
    private fun Harness.carryTo(hit: (Float, Float) -> TimelineHit, bounds: RootBounds?, path: List<Pair<Float, Float>>, lift: Boolean = true): TrayDragController {
        val drop = TimelineTrayDrop(hit, { _, _ -> }, vm::onIntent, density = 1f)
        drop.bounds = bounds
        val controller = TrayDragController()
        controller.sink = drop
        controller.logger = { _, e -> throw e }
        controller.pickUp(TrayCarry("vid", "vid", "", AssetKind.VIDEO, null, Offset(path.first().first, path.first().second), Offset.Zero), 7L)
        for ((x, y) in path) assertTrue(controller.onPointerEvent(listOf(TrayPointer(7L, x, y, pressed = true, newDown = false))))
        if (lift) controller.onPointerEvent(listOf(TrayPointer(7L, path.last().first, path.last().second, pressed = false, newDown = false)))
        return controller
    }

    private val timelineBounds = RootBounds(0f, 100f, 1000f, 700f)

    /** The same chain for a file of a linked folder, which is not in the library until it is released over the timeline. */
    private fun Harness.carryFileTo(uri: String, hit: (Float, Float) -> TimelineHit, bounds: RootBounds?, path: List<Pair<Float, Float>>): TrayDragController {
        val drop = TimelineTrayDrop(hit, { _, _ -> }, vm::onIntent, density = 1f)
        drop.bounds = bounds
        val controller = TrayDragController()
        controller.sink = drop
        controller.logger = { _, e -> throw e }
        controller.pickUp(TrayCarry(uri, "clip", "0:10", AssetKind.VIDEO, null, Offset(path.first().first, path.first().second), Offset.Zero, fileUri = uri), 7L)
        for ((x, y) in path) assertTrue(controller.onPointerEvent(listOf(TrayPointer(7L, x, y, pressed = true, newDown = false))))
        controller.onPointerEvent(listOf(TrayPointer(7L, path.last().first, path.last().second, pressed = false, newDown = false)))
        return controller
    }

    @Test
    fun `a file of a linked folder released over the timeline joins the project and lands where it was dropped`() = runTest(dispatcher) {
        val inFolder = "content://m/tree/root/document/shot"
        val h = harness(known(inFolder to newVideo))
        val c = h.carryFileTo(inFolder, { x, _ -> TimelineHit(HitKind.CLIP, 2, 0L, x.toLong()) }, timelineBounds, listOf(50f to 400f, 104f to 400f))
        advanceUntilIdle()

        assertNull(c.carry)
        val asset = h.state.assets.single { it.uri == inFolder }
        assertEquals(3, h.clips("v1").size)
        assertTrue(h.clips("v1").any { it.assetId == asset.id })
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())
        assertNull(h.state.dropHint)
    }

    @Test
    fun `a file of a linked folder released on the new-lane row of a project with only the base makes a lane and leaves the base`() = runTest(dispatcher) {
        val inFolder = "content://m/tree/root/document/shot"
        val h = harness(known(inFolder to newVideo), tracks = baseOnly)
        val base = h.layout("v1")
        val c = h.carryFileTo(inFolder, { x, _ -> TimelineHit(HitKind.EMPTY_TRACK, 0, 0L, x.toLong()) }, timelineBounds, listOf(50f to 300f, 130f to 300f))
        advanceUntilIdle()

        assertNull(c.carry)
        val asset = h.state.assets.single { it.uri == inFolder }
        assertEquals(3, h.state.timeline.tracks.size)
        val top = h.state.timeline.tracks.first()
        assertEquals(listOf(asset.id), top.clips.map { it.assetId })
        assertEquals(base, h.layout("v1"))
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())
    }

    @Test
    fun `a canvas drag whose lift never arrived does not stop a tray drag from showing where it lands`() = runTest(dispatcher) {
        // The canvas can lose the lift of a scrub (the view rebuilt under the finger, the screen folded): the drag stays open.
        val inFolder = "content://m/tree/root/document/shot"
        val h = harness(known(inFolder to newVideo), tracks = baseOnly)
        h.vm.onIntent(EditorIntent.DragStart(TimelineHit(HitKind.PLAYHEAD, -1, 0L, 0)))
        val base = h.layout("v1")
        val drop = TimelineTrayDrop({ x, _ -> TimelineHit(HitKind.EMPTY_TRACK, 0, 0L, x.toLong()) }, { _, _ -> }, h.vm::onIntent, density = 1f)
        drop.bounds = timelineBounds
        val controller = TrayDragController()
        controller.sink = drop
        controller.logger = { _, e -> throw e }
        controller.pickUp(TrayCarry(inFolder, "clip", "0:10", AssetKind.VIDEO, null, Offset(50f, 300f), Offset.Zero, fileUri = inFolder), 7L)
        controller.onPointerEvent(listOf(TrayPointer(7L, 130f, 300f, pressed = true, newDown = false)))

        assertEquals(DROP_LANE_ID, h.state.dragPreview?.tracks?.first()?.id)
        assertEquals(DropKind.NEW_LANE, h.state.dropHint?.kind)

        controller.onPointerEvent(listOf(TrayPointer(7L, 130f, 300f, pressed = false, newDown = false)))
        advanceUntilIdle()
        assertEquals(3, h.state.timeline.tracks.size)
        assertEquals(base, h.layout("v1"))
    }

    @Test
    fun `before the canvas draws the new-lane row, a hit means the lane the canvas had, not the row`() = runTest(dispatcher) {
        // The state adds the row at once, the canvas a few frames later: until then its lane 0 is still v1.
        val h = harness(tracks = baseOnly)
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        assertEquals(listOf(DROP_LANE_ID, "v1", "a1"), h.state.dragPreview?.tracks?.map { it.id })

        h.vm.onIntent(EditorIntent.TrayDragMove(40, 0, laneId = "v1"))
        assertEquals("v1", h.state.dropHint?.trackId)
        assertEquals(DropKind.OVERWRITE, h.state.dropHint?.kind)

        // Drawn: lane 0 is the row.
        h.vm.onIntent(EditorIntent.TrayDragMove(40, 0, laneId = DROP_LANE_ID))
        assertEquals(DropKind.NEW_LANE, h.state.dropHint?.kind)
        h.vm.onIntent(EditorIntent.TrayDragMove(40, 1, laneId = "v1"))
        assertEquals("v1", h.state.dropHint?.trackId)
    }

    @Test
    fun `a folder file let go before the canvas drew the row lands on the lane the canvas showed`() = runTest(dispatcher) {
        val h = harness(known("content://ext/new" to newVideo), tracks = baseOnly)
        h.vm.onIntent(EditorIntent.ExternalDragStart(listOf(AssetKind.VIDEO), pickedUp = true))
        h.vm.onIntent(EditorIntent.ExternalDrop(listOf("content://ext/new"), 230, 0, laneId = "v1"))
        advanceUntilIdle()
        assertEquals(2, h.state.timeline.tracks.size)
        assertEquals(3, h.clips("v1").size)
    }

    @Test
    fun `a tile drag whose end never arrived is replaced by the next tile picked up`() = runTest(dispatcher) {
        val inFolder = "content://m/tree/root/document/shot"
        val h = harness(known(inFolder to newVideo), tracks = baseOnly)
        h.vm.onIntent(EditorIntent.TrayDragStart("snd"))
        h.move(10, lane = 1)
        // The next pickup is a folder file: its own drag, with the new-lane row a sound drag does not offer.
        h.vm.onIntent(EditorIntent.ExternalDragStart(listOf(AssetKind.VIDEO), pickedUp = true))
        assertEquals(DROP_LANE_ID, h.state.dragPreview?.tracks?.first()?.id)
        h.move(130, lane = 0)
        assertEquals(DropKind.NEW_LANE, h.state.dropHint?.kind)
        h.vm.onIntent(EditorIntent.ExternalDrop(listOf(inFolder), 130, 0))
        advanceUntilIdle()
        assertEquals(3, h.state.timeline.tracks.size)
        assertEquals(listOf(h.state.assets.single { it.uri == inFolder }.id), h.state.timeline.tracks.first().clips.map { it.assetId })

        // A library tile the same way.
        h.vm.onIntent(EditorIntent.TrayDragStart("snd"))
        h.vm.onIntent(EditorIntent.TrayDragStart("vid"))
        assertEquals(DROP_LANE_ID, h.state.dragPreview?.tracks?.first()?.id)
    }

    @Test
    fun `files from another app entering the canvas again keep their drag`() = runTest(dispatcher) {
        val h = harness(known("content://ext/new" to newVideo), tracks = baseOnly)
        h.vm.onIntent(EditorIntent.ExternalDragStart(listOf(AssetKind.VIDEO)))
        h.move(130, lane = 0)
        h.vm.onIntent(EditorIntent.TrayDragLeave)
        h.vm.onIntent(EditorIntent.ExternalDragStart(listOf(AssetKind.AUDIO)))
        h.move(130, lane = 0)
        assertEquals(DropKind.NEW_LANE, h.state.dropHint?.kind)
    }

    @Test
    fun `a file of a linked folder released outside the timeline adds nothing and the ghost ends`() = runTest(dispatcher) {
        val inFolder = "content://m/tree/root/document/shot"
        val h = harness(known(inFolder to newVideo))
        val before = h.state.timeline
        val c = h.carryFileTo(inFolder, { x, _ -> TimelineHit(HitKind.CLIP, 1, 0L, x.toLong()) }, timelineBounds, listOf(50f to 50f))
        advanceUntilIdle()

        assertTrue(c.carry?.returning == true)
        assertEquals(2, h.state.assets.size)
        assertEquals(before, h.state.timeline)
        assertNull(h.state.dropHint)
    }

    @Test
    fun `a file of a linked folder is never reordered in the tray`() {
        val controller = TrayDragController()
        var reordered = false
        controller.onReorder = { _, _ -> reordered = true }
        controller.sink = object : TrayDragSink {
            override fun begin(assetId: String) = Unit
            override fun move(x: Float, y: Float) = Unit
            override fun drop(x: Float, y: Float) = false
            override fun cancel() = Unit
            override fun frame(nowMs: Long) = Unit
        }
        controller.pickUp(TrayCarry("u", "u", "", AssetKind.VIDEO, null, Offset(1f, 1f), Offset(5f, 5f), fileUri = "u"), 7L)
        controller.onPointerEvent(listOf(TrayPointer(7L, 1f, 1f, pressed = false, newDown = false)))
        assertEquals(false, reordered)
        assertTrue(controller.carry?.returning == true)
    }

    @Test
    fun `lifting the finger over the base cut inserts the carried asset and clears the ghost`() = runTest(dispatcher) {
        val h = harness()
                val c = h.carryTo({ x, _ -> TimelineHit(HitKind.CLIP, 2, 0L, x.toLong()) }, timelineBounds, listOf(50f to 400f, 104f to 400f))
        assertNull(c.carry)
        assertEquals(3, h.clips("v1").size)
        assertEquals(100L, h.clips("v1")[1].timelineStart.value)
        assertNull(h.state.dropHint)
    }

    @Test
    fun `lifting over free overlay space overwrites there`() = runTest(dispatcher) {
        val h = harness()
        val c = h.carryTo({ x, _ -> TimelineHit(HitKind.EMPTY_TRACK, 1, 0L, x.toLong()) }, timelineBounds, listOf(150f to 300f))
        assertNull(c.carry)
        assertEquals(listOf(150L), h.clips("v2").map { it.timelineStart.value }.filter { it == 150L })
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())
    }

    @Test
    fun `lifting outside the timeline places nothing and the ghost still ends`() = runTest(dispatcher) {
        val h = harness()
        val before = h.state.timeline
        val c = h.carryTo({ x, _ -> TimelineHit(HitKind.CLIP, 1, 0L, x.toLong()) }, timelineBounds, listOf(500f to 50f))
        assertEquals(before, h.state.timeline)
        assertTrue(c.carry?.returning == true)
        c.finishReturn()
        assertNull(c.carry)
        assertNull(h.state.dropHint)
    }

    @Test
    fun `a timeline whose bounds are not known yet cancels instead of sticking`() = runTest(dispatcher) {
        val h = harness()
        val before = h.state.timeline
        val c = h.carryTo({ x, _ -> TimelineHit(HitKind.CLIP, 1, 0L, x.toLong()) }, null, listOf(104f to 400f))
        assertEquals(before, h.state.timeline)
        c.finishReturn()
        assertNull(c.carry)
    }

    @Test
    fun `an unknown asset cannot be dragged`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.TrayDragStart("nope"))
        h.move(104, lane = 1)
        assertNull(h.state.dropHint)
        assertTrue(h.effects.any { it is EditorEffect.ShowMessage })
    }

    // endregion

    // region files from other apps

    @Test
    fun `files dropped from another app are imported and placed where they landed`() = runTest(dispatcher) {
        val h = harness(known("content://ext/new" to newVideo))
        h.vm.onIntent(EditorIntent.ExternalDragStart(listOf(AssetKind.VIDEO)))
        h.move(104, lane = 2)
        assertEquals(DropKind.INSERT, h.state.dropHint?.kind)

        h.vm.onIntent(EditorIntent.ExternalDrop(listOf("content://ext/new"), 104, 2))
        advanceUntilIdle()

        assertNull(h.state.dropHint)
        val asset = h.state.assets.single { it.uri == "content://ext/new" }
        assertEquals(300L, asset.durationFrames)
        val base = h.clips("v1")
        assertEquals(3, base.size)
        assertEquals(asset.id, base[1].assetId)
        assertEquals(100L, base[1].timelineStart.value)
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())
        h.vm.onIntent(EditorIntent.Undo)
        assertEquals(2, h.clips("v1").size)
    }

    @Test
    fun `an audio file dropped on a video lane is imported but not placed, with a message`() = runTest(dispatcher) {
        val h = harness(known("content://ext/song" to newAudio))
        val before = h.state.timeline
        h.vm.onIntent(EditorIntent.ExternalDrop(listOf("content://ext/song"), 50, 1))
        advanceUntilIdle()

        assertEquals(before, h.state.timeline)
        assertTrue(h.state.assets.any { it.uri == "content://ext/song" })
        assertTrue(h.effects.any { it is EditorEffect.ShowMessage })
    }

    @Test
    fun `an unreadable dropped file reports an error and the rest still go in`() = runTest(dispatcher) {
        val h = harness(known("content://ext/new" to newVideo))
        h.vm.onIntent(EditorIntent.ExternalDrop(listOf("content://ext/bad", "content://ext/new"), 104, 1))
        advanceUntilIdle()

        assertTrue(h.effects.any { it is EditorEffect.ShowMessage })
        assertTrue(h.state.assets.any { it.uri == "content://ext/new" })
        assertTrue(h.clips("v1").any { it.assetId == h.state.assets.first { a -> a.uri == "content://ext/new" }.id })
    }

    // endregion

    // region the library

    @Test
    fun `importing to the tray adds the asset without touching the timeline`() = runTest(dispatcher) {
        val h = harness(known("content://ext/new" to newVideo))
        val before = h.state.timeline
        h.vm.onIntent(EditorIntent.ImportToTray(listOf("content://ext/new")))
        advanceUntilIdle()

        assertEquals(3, h.state.assets.size)
        assertEquals(before, h.state.timeline)
        assertEquals(false, h.state.isImporting)
    }

    @Test
    fun `a file reached through a linked folder is the asset the project already has`() = runTest(dispatcher) {
        // The importer knows only the picker's URI of the file, so a second asset would fail: the file is found by what the provider calls it.
        val h = harness(known("content://m/document/ext" to newVideo))
        h.vm.onIntent(EditorIntent.ImportToTray(listOf("content://m/document/ext")))
        advanceUntilIdle()
        val messagesBefore = h.effects.size
        val ids = h.state.assets.map { it.id }

        h.vm.onIntent(EditorIntent.ImportToTray(listOf("content://m/tree/root/document/ext")))
        advanceUntilIdle()

        assertEquals(ids, h.state.assets.map { it.id })
        assertEquals(3, h.state.assets.size)
        assertEquals(messagesBefore, h.effects.size)
    }

    @Test
    fun `a new file from a linked folder joins the project once, however many times it is added`() = runTest(dispatcher) {
        val inFolder = "content://m/tree/root/document/new"
        val h = harness(known(inFolder to newVideo))
        h.vm.onIntent(EditorIntent.ImportMedia(listOf(inFolder)))
        advanceUntilIdle()
        // The same file by the picker's URI is not known to the importer: it must be found as the asset already there.
        h.vm.onIntent(EditorIntent.ImportMedia(listOf("content://m/document/new", inFolder)))
        advanceUntilIdle()

        assertEquals(1, h.state.assets.count { it.uri == inFolder })
        assertEquals(3, h.state.assets.size)
    }

    @Test
    fun `adding to the end appends to the base track, whatever lane is selected`() = runTest(dispatcher) {
        val inFolder = "content://m/tree/root/document/tail"
        val h = harness(known(inFolder to newVideo))
        h.select("o1")
        h.vm.onIntent(EditorIntent.ImportMedia(listOf(inFolder), atEnd = true))
        advanceUntilIdle()

        val asset = h.state.assets.single { it.uri == inFolder }
        val placed = h.clips("v1").single { it.assetId == asset.id }
        assertEquals(200L, placed.timelineStart.value)
        assertEquals(listOf("o1"), h.clips("v2").map { it.id })
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())
    }

    private val voiceTake = ProbedMedia(4_000_000, 0, 0, "Rec709-SDR", hasVideo = false, hasAudio = true)

    @Test
    fun `a voice-over take goes on its own new audio lane when the existing one has sound under it, in one undo step`() = runTest(dispatcher) {
        val take = "file:///voice/take1.wav"
        val h = harness(known(take to voiceTake))
        // The project's a1 lane is empty; put sound on it where the voice will go.
        h.vm.onIntent(EditorIntent.TrayDragStart("snd"))
        h.vm.onIntent(EditorIntent.TrayDragMove(10, 2))
        h.vm.onIntent(EditorIntent.TrayDragEnd(commit = true))
        val music = h.clips("a1").single()
        val lanes = h.state.timeline.tracks.size

        h.vm.onIntent(EditorIntent.PlaceVoiceOver(take, startFrame = 20, trimMs = 0))
        advanceUntilIdle()

        assertEquals(lanes + 1, h.state.timeline.tracks.size)
        // The music is untouched.
        assertEquals(listOf(music), h.clips("a1"))
        val placed = h.state.timeline.tracks.last().clips.single()
        assertEquals(20L, placed.timelineStart.value)
        assertEquals(0L, placed.sourceIn.value)
        assertEquals(h.state.assets.single { it.uri == take }.id, placed.assetId)
        assertEquals(placed.id, h.state.selectedClipId)
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())
        // The recorder panel is told, so it can offer Undo and Record again.
        assertTrue(h.effects.contains(EditorEffect.VoiceOverPlaced))

        h.vm.onIntent(EditorIntent.Undo)
        assertEquals(lanes, h.state.timeline.tracks.size)
    }

    @Test
    fun `a voice-over take uses the free audio lane and cuts the lead off its start`() = runTest(dispatcher) {
        val take = "file:///voice/take2.wav"
        val h = harness(known(take to voiceTake))
        val lanes = h.state.timeline.tracks.size

        h.vm.onIntent(EditorIntent.PlaceVoiceOver(take, startFrame = 50, trimMs = 200))
        advanceUntilIdle()

        assertEquals(lanes, h.state.timeline.tracks.size)
        val placed = h.clips("a1").single()
        assertEquals(50L, placed.timelineStart.value)
        // 200 ms at 30 fps.
        assertEquals(6L, placed.sourceIn.value)
        assertEquals(placed.sourceOut.value - 6, placed.durationFrames)
    }

    @Test
    fun `a voice-over take that cannot be read adds nothing and says so`() = runTest(dispatcher) {
        val h = harness()
        val before = h.state.timeline
        val messages = h.effects.size
        h.vm.onIntent(EditorIntent.PlaceVoiceOver("file:///voice/missing.wav", 0, 0))
        advanceUntilIdle()
        assertEquals(before, h.state.timeline)
        assertEquals(messages + 1, h.effects.size)
    }

    @Test
    fun `adding at the playhead inserts into the base, never on the selected overlay`() = runTest(dispatcher) {
        val inFolder = "content://m/tree/root/document/here"
        val h = harness(known(inFolder to newVideo))
        h.select("o1")
        h.vm.onIntent(EditorIntent.SetPlayhead(140))
        h.vm.onIntent(EditorIntent.ImportMedia(listOf(inFolder)))
        advanceUntilIdle()
        val asset = h.state.assets.single { it.uri == inFolder }
        // The base has no gaps: the clip goes in at a cut of the base (here the one at 100), and later base clips move right.
        val base = h.clips("v1")
        assertEquals(listOf("c1", asset.id, "c2"), base.map { if (it.assetId == asset.id) asset.id else it.id })
        assertEquals(listOf("o1"), h.clips("v2").map { it.id })
        assertEquals(emptyList<String>(), h.state.timeline.invariantViolations())
    }

    @Test
    fun `reordering moves an asset within the library and saves the new order`() = runTest(dispatcher) {
        val h = harness()
        h.vm.onIntent(EditorIntent.ReorderAsset("snd", 0))
        assertEquals(listOf("snd", "vid"), h.state.assets.map { it.id })

        h.vm.onIntent(EditorIntent.Flush)
        advanceUntilIdle()
        assertEquals(listOf("snd", "vid"), h.store.project?.mediaLibrary?.map { it.id })

        // Out-of-range and unknown moves change nothing.
        h.vm.onIntent(EditorIntent.ReorderAsset("snd", 0))
        h.vm.onIntent(EditorIntent.ReorderAsset("missing", 1))
        assertEquals(listOf("snd", "vid"), h.state.assets.map { it.id })
    }

    // endregion
}
