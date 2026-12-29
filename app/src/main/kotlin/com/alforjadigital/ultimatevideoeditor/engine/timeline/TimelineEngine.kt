package com.alforjadigital.ultimatevideoeditor.engine.timeline

import android.view.Surface
import com.alforjadigital.ultimatevideoeditor.engine.EngineException
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Native status codes (mirror of uv::core::Status). */
enum class EngineStatus(val code: Int) {
    OK(0), INVALID_ARGUMENT(1), BAD_SNAPSHOT(2), IO_ERROR(3), UNSUPPORTED_FORMAT(4),
    CODEC_ERROR(5), GL_ERROR(6), NOT_INITIALIZED(7), CANCELLED(8), UNKNOWN(-1);

    companion object {
        fun fromCode(code: Int): EngineStatus = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** Order mirrors uv::timeline::HitKind; PLAYHEAD is the playhead handle inside the ruler. */
/**
 * [ABOVE_LANES] is the free room between the ruler and the first lane (the 'add a lane' zone) and
 * [OUTSIDE] means the finger left the panel; both exist so a drag can tell where it would land.
 * [LANE_HEADER] is the name tab at the left edge of a lane: a long press there starts a lane drag.
 * [MARKER] is a ruler marker; the hit's `clipKey` is the marker's index in the snapshot's marker list.
 */
enum class HitKind {
    NONE, RULER, CLIP, CLIP_LEFT_EDGE, CLIP_RIGHT_EDGE, EMPTY_TRACK, PLAYHEAD, ABOVE_LANES, OUTSIDE, LANE_HEADER, MARKER,

    /** The fade-in circle in the top-left corner of the selected audio clip; `clipKey` is the clip. */
    FADE_IN_HANDLE,

    /** The fade-out circle in its top-right corner. */
    FADE_OUT_HANDLE,

    /** A point of the volume curve of the selected audio clip; the hit's `index` is its position in the curve. */
    VOLUME_POINT,
}

/** What the indicator drawn over the timeline during a clip drag shows; mirrors the native `DropHintKind`. */
enum class DropIndicator(val code: Int) { NONE(0), INSERT(1), OVERWRITE(2), NEW_LANE(3), CANCEL(4) }

/**
 * What is under a touch. [index] is the position of the point for [HitKind.VOLUME_POINT]. [dbTenths] is the gain under the
 * finger in tenths of a dB on the volume curve's scale, or null outside the lanes: it lets a drag read the value without
 * knowing the lane's geometry (see `audio_shaping.h`). [laneId] is the id of lane [trackIndex] in the snapshot the canvas had when
 * it was hit (see [TimelineEngine.setSnapshot]), so a caller whose own timeline has moved on still knows which lane was touched.
 */
private const val NO_DB = Long.MIN_VALUE

data class TimelineHit(
    val kind: HitKind,
    val trackIndex: Int,
    val clipKey: Long,
    val frame: Long,
    val index: Int = -1,
    val dbTenths: Long? = null,
    val laneId: String? = null,
)

/**
 * Owns the native timeline canvas, waveform service and thumbnail service. Call all methods from the main thread;
 * [onWaveform] is invoked on a native worker thread and must hop to the main thread itself.
 */
class TimelineEngine(
    density: Float,
    private val onThumbnailError: (assetKey: Long, status: EngineStatus, detail: String) -> Unit = { _, _, _ -> },
    private val onWaveform: (assetKey: Long, status: EngineStatus) -> Unit,
) : AutoCloseable {

    private val listener = object : WaveformListener {
        override fun onWaveformReady(assetKey: Long, statusCode: Int) {
            onWaveform(assetKey, EngineStatus.fromCode(statusCode))
        }
    }

    private val thumbnailListener = object : ThumbnailListener {
        override fun onThumbnailError(assetKey: Long, statusCode: Int, detail: String) {
            onThumbnailError(assetKey, EngineStatus.fromCode(statusCode), detail)
        }
    }

    private var handle: Long = try {
        NativeTimeline.nativeCreate(density, listener)
    } catch (e: UnsatisfiedLinkError) {
        throw EngineException("Native engine is not available", e)
    }

    // Text bitmaps for the canvas are made on their own thread: never on the main thread nor the render thread.
    private val labelExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "timeline-text").apply { isDaemon = true } }
    private val labelPump = LabelPump(
        AndroidLabelRasteriser(density),
        object : LabelSink {
            override fun putLabel(hash: Long, label: RasterLabel) {
                // Closed meanwhile: nothing to draw into any more.
                val h = handle
                if (h != 0L) NativeTimeline.nativeLabelPut(h, hash, label.pixels, label.width, label.height, label.colour)
            }

            override fun takeEvicted(out: LongArray): Int {
                val h = handle
                return if (h != 0L) NativeTimeline.nativeLabelTakeEvicted(h, out) else 0
            }

            override fun labelGeneration(): Int {
                val h = handle
                return if (h != 0L) NativeTimeline.nativeLabelGeneration(h) else 0
            }
        },
        labelExecutor,
    )

    init {
        if (handle == 0L) throw EngineException("Could not create the native timeline")
        val attached = NativeThumbnails.nativeAttach(handle, thumbnailListener)
        if (attached != EngineStatus.OK.code) {
            close()
            throw EngineException("Could not start the thumbnail service: ${EngineStatus.fromCode(attached)}")
        }
    }

    fun surfaceCreated(surface: Surface) = throwIfFailed(NativeTimeline.nativeSurfaceCreated(live(), surface), "surfaceCreated")

    // The view can outlive the engine by a frame when a screen is torn down; late surface
    // callbacks after close() have nothing left to release.
    fun surfaceChanged(width: Int, height: Int) {
        viewWidth = width
        if (handle != 0L) NativeTimeline.nativeSurfaceChanged(handle, width, height)
    }

    fun surfaceDestroyed() {
        if (handle != 0L) NativeTimeline.nativeSurfaceDestroyed(handle)
    }

    /** The lane ids of the snapshot the canvas holds, in its lane order; a hit names the lane it touched with them. */
    private var laneIds: List<String> = emptyList()

    /**
     * Replaces what the canvas draws. [laneIds] are its lanes' ids in order: the native side swaps the snapshot at once, so
     * hits from now on refer to these lanes, even before the caller's state has caught up (a row added for a drag is drawn a
     * few frames after the state that adds it).
     */
    fun setSnapshot(snapshot: TimelineSnapshot, laneIds: List<String> = emptyList()) {
        val buffer = snapshot.encode()
        throwIfFailed(NativeTimeline.nativeSetSnapshot(live(), buffer, buffer.remaining()), "setSnapshot")
        this.laneIds = laneIds
        labelPump.request(snapshot.labelNeeds())
    }

    /** Sets the canvas colours from the app palette (`Palette.nativeColours()`); redraws at once. */
    fun setPalette(argb: IntArray) = NativeTimeline.nativeSetPalette(live(), argb)

    /** How waveform amplitudes become heights: linear (the default) or decibels; the code is [WaveformScale.code]. */
    fun setWaveformScale(scale: WaveformScale) = NativeTimeline.nativeSetWaveformScale(live(), scale.code)

    fun scrollBy(dx: Float, dy: Float) = NativeTimeline.nativeScrollBy(live(), dx, dy)
    fun zoomBy(factor: Float, focusX: Float) {
        detailZoomed = false
        NativeTimeline.nativeZoomBy(live(), factor, focusX)
    }
    fun fling(velocityX: Float) = NativeTimeline.nativeFling(live(), velocityX)

    /** Refits the time axis to the project length while it is still following it. */
    fun followContent() = NativeTimeline.nativeFollowContent(live())

    /**
     * The "Fit" button: zooms the time axis so the whole project fits. It keeps following the panel and the project length until
     * the user zooms by hand. Lane heights are not touched: they are the layout sheet's preset.
     */
    fun fitToContent() {
        detailZoomed = false
        NativeTimeline.nativeFitToContent(live())
    }

    private var detailZoomed = false
    private var viewWidth = 0

    /**
     * Zooms the time axis in as far as it goes around [focusX] (the view centre when null), or, when it already is, back out to the
     * whole project. Zooming or fitting by hand forgets which of the two comes next.
     */
    fun toggleDetailZoom(focusX: Float?) {
        val h = live()
        if (detailZoomed) {
            NativeTimeline.nativeFitToContent(h)
        } else {
            NativeTimeline.nativeZoomBy(h, DETAIL_ZOOM_FACTOR, focusX ?: (viewWidth / 2f))
        }
        detailZoomed = !detailZoomed
    }

    /** False once the user has zoomed by hand, until the next [fitToContent]. */
    fun isAutoFit(): Boolean = NativeTimeline.nativeIsAutoFit(live())
    fun setPlayhead(frame: Long) = NativeTimeline.nativeSetPlayhead(live(), frame)

    /** Scrolls, keeping the zoom, until [frame] is on screen (pages when it leaves the view). */
    fun ensureVisible(frame: Long) = NativeTimeline.nativeEnsureVisible(live(), frame)

    /** Draws the drop indicator on lane [trackIndex] of the current snapshot over [startFrame, endFrame). */
    /** Lane height as a multiple of the default (0.5 to 3); the lanes, their waveforms, thumbnails and diamonds scale with it. */
    fun setLaneScale(scale: Float, audioFactor: Float) = NativeTimeline.nativeSetLaneScale(live(), scale, audioFactor)

    fun setDropHint(indicator: DropIndicator, trackIndex: Int = -1, startFrame: Long = 0, endFrame: Long = 0) =
        NativeTimeline.nativeSetDropHint(live(), indicator.code, trackIndex, startFrame, endFrame)

    /**
     * What is drawn while clips are dragged or trimmed: a line at [snapGuideFrame] (null for none) and the blocks with the
     * given [clipKeys] lifted with a soft shadow. Call with no guide and no keys when the drag ends.
     */
    fun setDragOverlay(snapGuideFrame: Long?, clipKeys: LongArray) =
        NativeTimeline.nativeSetDragOverlay(live(), snapGuideFrame ?: -1L, clipKeys)

    /** Draws the selection rectangle from (x0, y0) to (x1, y1) in view pixels, or hides it with [clearMarquee]. */
    fun setMarquee(x0: Float, y0: Float, x1: Float, y1: Float) = NativeTimeline.nativeSetMarquee(live(), true, x0, y0, x1, y1)

    fun clearMarquee() = NativeTimeline.nativeSetMarquee(live(), false, 0f, 0f, 0f, 0f)

    /** Tints lane [from] and draws a bar where it would land on lane [to] during a lane header drag; -1, -1 clears it. */
    fun setLaneDrag(from: Int, to: Int) = NativeTimeline.nativeSetLaneDrag(live(), from, to)

    /** Draws lane [lane] as the provisional 'new lane' row of a drag from the tray (a faint target with a "+"); -1 clears it. */
    fun setDropLane(lane: Int) = NativeTimeline.nativeSetDropLane(live(), lane)

    /** Keys of the clips whose block intersects the view-pixel rectangle, for the marquee selection. */
    fun clipsInRect(x0: Float, y0: Float, x1: Float, y1: Float): List<Long> =
        NativeTimeline.nativeClipsInRect(live(), x0, y0, x1, y1)?.toList().orEmpty()

    fun hitTest(x: Float, y: Float): TimelineHit {
        val r = NativeTimeline.nativeHitTest(live(), x, y) ?: throw EngineException("hitTest failed")
        val kind = HitKind.entries.getOrElse(r[0].toInt()) { HitKind.NONE }
        val track = r[1].toInt()
        return TimelineHit(
            kind, track, r[2], r[3], index = r.getOrElse(4) { -1L }.toInt(), dbTenths = r.getOrNull(5)?.takeIf { it != NO_DB },
            laneId = laneIds.getOrNull(track),
        )
    }

    /**
     * Starts background extraction (or loads the cache at [cacheFile]). Takes ownership of
     * [fd], which must be a detached descriptor. The result arrives via the `onWaveform` callback.
     */
    fun requestWaveform(assetKey: Long, fd: Int, cacheFile: File) {
        throwIfFailed(NativeTimeline.nativeRequestWaveform(live(), assetKey, fd, cacheFile.absolutePath), "requestWaveform")
    }

    /**
     * Starts background thumbnail generation for a video asset (tiles are cached under [cacheDir]).
     * Takes ownership of [fd], which must be a detached descriptor. Tiles appear on the timeline as
     * they are decoded; a failure is reported through `onThumbnailError`.
     */
    fun requestThumbnails(assetKey: Long, fd: Int, cacheDir: File) {
        throwIfFailed(NativeThumbnails.nativeRegisterAsset(live(), assetKey, fd, cacheDir.absolutePath), "requestThumbnails")
    }

    /**
     * Holds thumbnail decoding while the preview plays (tiles already cached still appear) and resumes it when [held] is false,
     * so the filmstrip never opens a second hardware decoder of a 4K file next to the preview's.
     */
    fun setThumbnailsHeld(held: Boolean) {
        throwIfFailed(NativeThumbnails.nativeSetHeld(live(), held), "setThumbnailsHeld")
    }

    override fun close() {
        val h = handle
        if (h == 0L) return
        handle = 0L
        labelExecutor.shutdown()
        // A bitmap being put on the text thread right now holds the old handle: wait for it before the canvas goes away.
        labelExecutor.awaitTermination(2, TimeUnit.SECONDS)
        NativeTimeline.nativeDestroy(h)
    }

    private fun live(): Long {
        check(handle != 0L) { "TimelineEngine is closed" }
        return handle
    }

    private fun throwIfFailed(code: Int, what: String) {
        val status = EngineStatus.fromCode(code)
        if (status != EngineStatus.OK) throw EngineException("$what failed: $status")
    }
}

/** Larger than the zoom range (0.02 to 96 px per frame), so the native clamp lands on the closest zoom. */
private const val DETAIL_ZOOM_FACTOR = 100_000f
