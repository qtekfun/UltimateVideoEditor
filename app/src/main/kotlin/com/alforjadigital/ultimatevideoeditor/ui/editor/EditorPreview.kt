package com.alforjadigital.ultimatevideoeditor.ui.editor

import com.alforjadigital.ultimatevideoeditor.R
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.alforjadigital.ultimatevideoeditor.data.MediaImportException
import com.alforjadigital.ultimatevideoeditor.data.openMediaFd
import com.alforjadigital.ultimatevideoeditor.domain.ClipTransform
import com.alforjadigital.ultimatevideoeditor.domain.CubeLut
import com.alforjadigital.ultimatevideoeditor.domain.effectLutKeys
import com.alforjadigital.ultimatevideoeditor.domain.toDirectBuffer
import com.alforjadigital.ultimatevideoeditor.domain.FrameRate
import com.alforjadigital.ultimatevideoeditor.domain.TitleContent
import com.alforjadigital.ultimatevideoeditor.engine.preview.DecoderLimits
import com.alforjadigital.ultimatevideoeditor.engine.preview.DecoderPlanner
import com.alforjadigital.ultimatevideoeditor.engine.preview.LayerPlacement
import com.alforjadigital.ultimatevideoeditor.engine.preview.MemoryProfile
import com.alforjadigital.ultimatevideoeditor.engine.preview.MemoryProfiles
import com.alforjadigital.ultimatevideoeditor.engine.preview.OpenRetry
import com.alforjadigital.ultimatevideoeditor.engine.preview.Pressure
import com.alforjadigital.ultimatevideoeditor.proxy.ProxyManager
import com.alforjadigital.ultimatevideoeditor.engine.preview.PreviewEngine
import com.alforjadigital.ultimatevideoeditor.engine.preview.PreviewErrorCode
import com.alforjadigital.ultimatevideoeditor.engine.preview.PreviewException
import com.alforjadigital.ultimatevideoeditor.engine.preview.PreviewLayer
import com.alforjadigital.ultimatevideoeditor.engine.title.AndroidTitleRasterizer
import com.alforjadigital.ultimatevideoeditor.engine.title.TitleKeyCache
import com.alforjadigital.ultimatevideoeditor.engine.title.TitleRasterException
import com.alforjadigital.ultimatevideoeditor.engine.title.TitleRasterizer
import com.alforjadigital.ultimatevideoeditor.engine.still.AndroidStillRasterizer
import com.alforjadigital.ultimatevideoeditor.engine.still.StillFit
import com.alforjadigital.ultimatevideoeditor.engine.still.StillKeyCache
import com.alforjadigital.ultimatevideoeditor.engine.still.StillRasterException
import com.alforjadigital.ultimatevideoeditor.engine.still.StillRasterizer
import com.alforjadigital.ultimatevideoeditor.engine.still.StillRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import com.alforjadigital.ultimatevideoeditor.domain.ClipFx

/**
 * One layer of what the preview should show. Frames are in [fpsNum]/[fpsDen] units: the project
 * rate, since source ranges are kept in project frames. A layer with a [title] is text drawn on
 * the canvas and has no media ([assetKey], [uri] and [sourceFrame] are unused).
 */
data class PreviewRequest(
    val assetKey: Int,
    val uri: String,
    val sourceFrame: Long,
    val fpsNum: Int,
    val fpsDen: Int,
    val transform: ClipTransform = ClipTransform.IDENTITY,
    /** Exclusive source frame where the clip ends; playback holds its last frame there. */
    val endFrame: Long? = null,
    val title: TitleContent? = null,
    /** The clip plays its source backwards: the decoder keeps its window behind the frame, not ahead. */
    val reverse: Boolean = false,
    /** Effects, blend mode and mask of the layer. */
    val fx: ClipFx = ClipFx.NONE,
    /** A photo or sticker: a picture drawn like a title, with no decoder ([assetKey], [uri] and [sourceFrame] are unused). */
    val still: StillRef? = null,
    /** The clip's colour space override as a native index (0 SDR, 1 HLG, 2 PQ), or -1 for the file's own. */
    val sourceOverride: Int = -1,
    /** Smooth slow motion: how far the shown moment is from [sourceFrame] towards its neighbour, 0..1 (0 shows the frame alone). */
    val mix: Float = 0f,
    /** Set when [uri] is a proxy of this asset (see `ProxyPlanner`), so a failure to open it can be traced back. */
    val proxyAssetId: String? = null,
    /** The clip's HDR level: a display-light gain of at most 1 for an HLG or PQ source (1 = none); part of the picture, so a late analysis redraws. */
    val level: Float = 1f,
    /** The timeline clip this layer draws (video, photo or sticker), so a touch on the picture can find it; null for titles and cards. */
    val clipId: String? = null,
)

/** The whole composite: the project canvas and its layers, bottom layer first. */
data class PreviewScene(val canvasWidth: Int, val canvasHeight: Int, val layers: List<PreviewRequest>)

internal fun ClipTransform.toPlacement() = LayerPlacement(
    positionX = positionX.toFloat(),
    positionY = positionY.toFloat(),
    scaleX = scaleX.toFloat(),
    scaleY = scaleY.toFloat(),
    rotationDegrees = rotationDegrees.toFloat(),
    opacity = opacity.toFloat(),
)

/**
 * Connects the editing session to the native preview: opens each asset lazily (off the main
 * thread, since opening does blocking I/O), keeps no more decoders open than the device allows,
 * and sends the composite to the native compositor. All methods except the internal open must be
 * called on the main thread.
 *
 * Failures are reported through [onError] and never swallowed. The preview keeps its last frame
 * when there is nothing to show. When a stack has more layers than the device has hardware
 * decoders, the top layers are shown and the lower ones are left out, with a message.
 */
class EditorPreview(
    private val context: Context,
    private val scope: CoroutineScope,
    private val memory: MemoryProfile = MemoryProfiles.of(context),
    private val maxDecoders: Int = minOf(DecoderLimits.maxPreviewDecoders(), memory.maxDecoders),
    private val rasterizer: TitleRasterizer = AndroidTitleRasterizer(),
    private val stillRasterizer: StillRasterizer = AndroidStillRasterizer(context),
    /** Reads a LUT of the library by key (off the main thread); null when it is missing or unreadable. */
    private val lutLoader: (Int) -> CubeLut? = { null },
    /** The proxy of this asset could not be opened: the owner stops offering it and the original is shown instead. */
    private val onProxyFailed: (assetId: String) -> Unit = {},
    /** An asset was opened by the software (FFmpeg) decoder; [proxyAdvised] when it is too heavy for real time. */
    private val onSoftwareDecoding: (proxyAdvised: Boolean) -> Unit = {},
    /**
     * A decoder failed on the asset with this native key (an I/O or codec error mid-way); null reports it through [onError].
     * A null message: the decoder is being replaced, so there is something to say only if the file itself is gone.
     */
    private val onAssetFailure: ((assetKey: Long, message: String?) -> Unit)? = null,
    private val onError: (String) -> Unit,
) : AutoCloseable {

    private val main = Handler(Looper.getMainLooper())

    /** Null if the native preview could not start; the screen then shows a placeholder. */
    val engine: PreviewEngine? = try {
        PreviewEngine.create(cacheBudgetBytes = memory.cacheBudgetBytes) { e ->
            main.post {
                val restarting = e.hasAsset && e.errorCode == PreviewErrorCode.DecoderStopped && restartDecoder(e.assetKey.toInt())
                val message = if (restarting) null else context.getString(R.string.s5_preview_error, e.message.orEmpty())
                if (e.hasAsset && onAssetFailure != null) onAssetFailure.invoke(e.assetKey, message) else message?.let(onError)
            }
        }
    } catch (e: PreviewException) {
        onError(context.getString(R.string.s5_preview_start_failed, e.message.orEmpty()))
        null
    }

    /**
     * Memory warnings shrink the frame cache for a while; the full budget returns after a quiet minute. The signal is the system's
     * trim callback and, because recent Android versions no longer send the running-app levels, a look at free memory every few seconds.
     */
    private val restoreBudget = Runnable { engine?.setCacheBudget(memory.cacheBudgetBytes) }
    private val pressureCheck = object : Runnable {
        override fun run() {
            applyPressure(MemoryProfiles.pressureNow(context))
            main.postDelayed(this, PRESSURE_CHECK_MS)
        }
    }
    private val trimCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) = applyPressure(MemoryProfiles.pressureOfTrim(level))

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onLowMemory() = applyPressure(Pressure.SEVERE)
    }

    private fun applyPressure(pressure: Pressure) {
        val reduced = MemoryProfiles.underPressure(memory, pressure)
        if (reduced >= memory.cacheBudgetBytes) return
        main.removeCallbacks(restoreBudget)
        engine?.setCacheBudget(reduced)
        main.postDelayed(restoreBudget, BUDGET_RESTORE_MS)
        // Proxies are made on the side with their own 4K decoder: they step back too.
        if (pressure == Pressure.SEVERE) ProxyManager.peek()?.onMemoryPressure()
    }

    init {
        context.applicationContext.registerComponentCallbacks(trimCallbacks)
        main.postDelayed(pressureCheck, PRESSURE_CHECK_MS)
    }

    /** Open assets, least recently shown first. */
    private val open = LinkedHashSet<Int>()

    /** The file each open asset was opened from: a proxy switched on or off, or finished, reopens the asset. */
    private val openUris = HashMap<Int, String>()
    private val opening = HashSet<Int>()

    /** Assets whose decoder stopped before their opening was noted here: closed again as soon as it is. */
    private val stoppedWhileOpening = HashSet<Int>()
    // Assets that failed to open are tried again after a growing wait (a passing cause must not hide the clip for the session).
    private val openRetry = OpenRetry()
    private val retryOpen = Runnable {
        if (!following) latest?.let(::show)
        scheduleRetry(SystemClock.uptimeMillis())  // others may wait longer
    }
    private var latest: PreviewScene? = null

    // Displayed size of each open video (rotation applied) and of each uploaded photo or sticker, in canvas pixels for
    // the pictures: what [placed] needs to say where every clip is drawn.
    private val assetSizes = HashMap<Int, Pair<Int, Int>>()
    private val stillSizes = HashMap<Int, Pair<Int, Int>>()
    private val placedLayers = MutableStateFlow<List<PlacedLayer>>(emptyList())

    /** The clips of the scene last sent to the engine, bottom first, as drawn: for picking a clip by touch and outlining it. */
    val placed: StateFlow<List<PlacedLayer>> = placedLayers.asStateFlow()
    private val anchor = PreviewAnchor(DRIFT_THRESHOLD_FRAMES)

    // `adb shell setprop log.tag.UVSync DEBUG` before opening the editor prints the drift between
    // the audio clock and the native preview clock every few seconds (see scripts/av-drift-test.sh).
    private val syncLogging = Log.isLoggable(SYNC_TAG, Log.DEBUG)
    private val syncStats = SyncStats()
    // True while [follow] drives the preview; the screen's next tick then picks up newly opened assets.
    private var following = false
    private var reportedSkipped: Set<Int> = emptySet()
    private val titleKeys = TitleKeyCache()
    private val brokenTitles = HashSet<Int>()

    // Photos and stickers are decoded off the main thread and uploaded like titles; a layer is
    // left out until its picture is on the GPU, then the scene is resent (as for an opening asset).
    private val stillKeys = StillKeyCache()
    private val loadingStills = HashSet<Int>()
    private val uploadedStills = HashSet<Int>()
    private val brokenStills = HashSet<Int>()

    /** Uploaded pictures that are HLG encoded (HDR photos): their layers are read as HLG sources. */
    private val hlgStills = HashSet<Int>()

    // 3D LUTs are read and parsed off the main thread, then uploaded once per library key (keys are content
    // hashes, so a key never changes meaning). Until a LUT is on the GPU its layer shows ungraded.
    private val uploadedLuts = HashSet<Int>()
    private val loadingLuts = HashSet<Int>()
    private val brokenLuts = HashSet<Int>()

    /**
     * Drops every cached title picture and shows the latest scene again. Called when an imported font
     * changed: titles drawn with a missing font fall back to the default one and must be drawn again.
     */
    fun titlesChanged() {
        titleKeys.clear()
        brokenTitles.clear()
        if (!following) latest?.let(::show)
    }

    /** An export is running: the preview has closed its decoders and opens none until [setDecodersSuspended] (false). */
    private var decodersSuspended = false

    /**
     * Lets go of every video decoder while a movie export runs, and takes them back after. A 4K export opens a hardware decoder per
     * clip on screen next to its encoder, and on some phones the preview's own decoders leave none for it: the export then
     * fell back to a software decoder that could not keep up (1.4.5, DECISIONS 2026-10-29). Titles and stills are still drawn.
     */
    fun setDecodersSuspended(on: Boolean) {
        if (decodersSuspended == on) return
        decodersSuspended = on
        if (!following) latest?.let(::show)
    }

    /** Shows [scene] as a still frame (paused, scrubbing, editing). Stops any native playback. */
    fun show(scene: PreviewScene) {
        val engine = engine ?: return
        following = false
        anchor.reset()
        val ready = prepare(engine, scene)
        publishPlaced(ready)
        // Layers still opening: keep the picture until they can be drawn. An empty scene clears to black (previewStep).
        if (ready.isEmpty() && scene.layers.isNotEmpty()) return
        engine.setScene(
            scene.canvasWidth,
            scene.canvasHeight,
            ready.map { it.toLayer(withEnd = false) },
        )
    }

    /**
     * Keeps the preview in step with playback. [scene] is the composite at [heardFrame], the
     * project frame the audio device is playing. The native clock runs by itself between calls; it
     * is re-anchored only when the composition changes or it drifts from the audio by more than
     * [DRIFT_THRESHOLD_FRAMES]. Where no layer has a clip under the playhead (a gap) playback of
     * the preview stops and the last frame stays up.
     */
    fun follow(scene: PreviewScene, heardFrame: Long, fps: FrameRate, nowNanos: Long = System.nanoTime()) {
        val engine = engine ?: return
        following = true
        val ready = prepare(engine, scene)
        if (ready.isEmpty()) {
            if (anchor.isActive) engine.pause()
            anchor.reset()
            return
        }
        // The composition is the same while each clip's source range maps linearly at 1x to the
        // timeline, which is what the offset (source frame minus playhead) captures. A retimed clip's
        // offset changes every frame, so it re-anchors every tick, like an animated one.
        val composition = ready.map {
            val request = it.request
            FollowedLayer(
                assetKey = request.assetKey,
                titleKey = it.titleKey,
                offset = if (it.titleKey != 0) 0 else request.sourceFrame - heardFrame,
                reverse = request.reverse,
                endFrame = request.endFrame,
                transform = request.transform,
                // An animated effect value changes the picture every frame, like an animated pose.
                fx = request.fx,
            )
        }
        val reanchor = anchor.needsReanchor(composition, heardFrame, nowNanos, fps)
        if (syncLogging) syncStats.record(heardFrame, anchor.expectedFrame(nowNanos, fps), reanchor, nowNanos)
        if (!reanchor) return
        publishPlaced(ready)
        engine.playScene(
            scene.canvasWidth,
            scene.canvasHeight,
            ready.map { it.toLayer(withEnd = true) },
            fps.num,
            fps.den,
        )
        anchor.anchor(composition, heardFrame, nowNanos)
    }

    private fun publishPlaced(ready: List<Ready>) {
        placedLayers.value = ready.mapNotNull { r ->
            val request = r.request
            val clipId = request.clipId ?: return@mapNotNull null
            when {
                request.still != null -> stillSizes[r.titleKey]?.let { (w, h) -> PlacedLayer(clipId, w, h, request.transform, fitted = false) }
                r.titleKey == 0 -> assetSizes[request.assetKey]?.let { (w, h) -> PlacedLayer(clipId, w, h, request.transform, fitted = true) }
                else -> null
            }
        }
    }

    /** True between [follow] and the next [show] or [stopFollowing]. */
    val isFollowing: Boolean get() = following

    /** Stops the native clock after [follow] without touching what is on screen. */
    fun stopFollowing() {
        if (!following) return
        following = false
        anchor.reset()
        engine?.pause()
    }

    private data class FollowedLayer(
        val assetKey: Int,
        val titleKey: Int,
        val offset: Long,
        val reverse: Boolean,
        val endFrame: Long?,
        val transform: ClipTransform,
        val fx: ClipFx,
    )

    /** Plans decoders for [scene], opens what is missing and returns the layers that can be drawn now. */
    private fun prepare(engine: PreviewEngine, scene: PreviewScene): List<Ready> {
        latest = scene
        val media = scene.layers.filter { it.title == null && it.still == null }
        val now = SystemClock.uptimeMillis()
        val neededTopFirst = media.asReversed().map { it.assetKey }.filter { openRetry.mayOpen(it, now) }
        val plan = if (decodersSuspended) DecoderPlanner.released(open.toList()) else DecoderPlanner.plan(maxDecoders, neededTopFirst, open.toList())

        for (key in plan.toClose) {
            open -= key
            openUris -= key
            engine.closeAsset(key)
        }
        // The same media may now be served by another file (a proxy was switched on or off, or finished):
        // close it so the loop below opens it again from the new file. Frame numbers are the same for both.
        for (layer in media) {
            val openedFrom = openUris[layer.assetKey] ?: continue
            if (layer.assetKey in open && openedFrom != layer.uri) {
                open -= layer.assetKey
                openUris -= layer.assetKey
                engine.closeAsset(layer.assetKey)
            }
        }
        reportSkipped(plan.skipped)
        for (layer in media) {
            val key = layer.assetKey
            if (key in plan.render && key !in open && key !in opening) openThen(engine, layer)
        }
        // Layers whose asset is still opening are left out for now; the scene is resent when they are ready.
        val readyRequests = scene.layers.filter { it.title != null || it.still != null || (it.assetKey in open && it.assetKey in plan.render) }
        for (layer in readyRequests) if (layer.title == null && layer.still == null) touch(layer.assetKey)
        val ready = readyRequests.mapNotNull { layer ->
            val title = layer.title
            val still = layer.still
            when {
                title != null -> titleKeyFor(engine, scene, title)?.let { Ready(layer, titleKey = it) }
                still != null -> stillKeyFor(engine, scene, still)?.let { Ready(layer, titleKey = it, hlg = it in hlgStills) }
                else -> Ready(layer, titleKey = 0)
            }
        }
        ensureLuts(engine, scene)
        for (key in titleKeys.drain()) engine.releaseTitle(key)
        for (key in stillKeys.drain()) {
            uploadedStills -= key
            hlgStills -= key
            loadingStills -= key
            engine.releaseTitle(key)
        }
        return ready
    }

    /** A layer that can be drawn now; [titleKey] is the uploaded raster of a title layer, else 0. */
    private data class Ready(val request: PreviewRequest, val titleKey: Int, val hlg: Boolean = false) {
        fun toLayer(withEnd: Boolean): PreviewLayer =
            if (titleKey != 0) {
                PreviewLayer(0, 0, request.transform.toPlacement(), titleKey = titleKey, fx = request.fx, sourceOverride = if (hlg) HLG_SOURCE else -1)
            } else {
                PreviewLayer(
                    request.assetKey,
                    request.sourceFrame,
                    request.transform.toPlacement(),
                    if (withEnd) request.endFrame else null,
                    reverse = request.reverse,
                    fx = request.fx,
                    sourceOverride = request.sourceOverride,
                    mix = request.mix,
                    mixTowardsPrevious = request.reverse,
                    level = request.level,
                )
            }
    }

    /** Key of the uploaded raster of [title] on this canvas, drawing and uploading it the first time. */
    private fun titleKeyFor(engine: PreviewEngine, scene: PreviewScene, title: TitleContent): Int? {
        val (key, fresh) = titleKeys.keyFor(title, scene.canvasWidth, scene.canvasHeight)
        if (fresh) {
            try {
                val bitmap = rasterizer.rasterize(title, scene.canvasWidth, scene.canvasHeight)
                engine.uploadTitle(key, bitmap.width, bitmap.height, bitmap.pixels)
            } catch (e: TitleRasterException) {
                brokenTitles += key
                onError(context.getString(R.string.s5_title_not_drawn, e.message.orEmpty()))
            } catch (e: PreviewException) {
                brokenTitles += key
                onError(context.getString(R.string.s5_title_not_shown, e.message.orEmpty()))
            }
        }
        return key.takeIf { it !in brokenTitles }
    }

    /**
     * Key of the uploaded picture of [still] on this canvas, or null while it is still being decoded
     * (the scene is shown again when it is ready) or if it cannot be shown.
     */
    private fun stillKeyFor(engine: PreviewEngine, scene: PreviewScene, still: StillRef): Int? {
        val (key, fresh) = stillKeys.keyFor(still, scene.canvasWidth, scene.canvasHeight)
        if (key in brokenStills) return null
        if (fresh) {
            loadingStills += key
            scope.launch {
                val outcome = try {
                    Result.success(withContext(Dispatchers.IO) { stillRasterizer.rasterize(still, scene.canvasWidth, scene.canvasHeight) })
                } catch (e: StillRasterException) {
                    Result.failure(e)
                }
                loadingStills -= key
                // Evicted or closed while decoding: nothing to upload.
                if (!stillKeys.contains(key)) return@launch
                val bitmap = outcome.getOrNull()
                if (bitmap == null) {
                    brokenStills += key
                    onError(outcome.exceptionOrNull()?.message ?: context.getString(R.string.s5_picture_not_shown))
                } else {
                    try {
                        stillKeys.resize(key, StillFit.uploadedBytes(bitmap.width, bitmap.height))
                        engine.uploadTitle(key, bitmap.width, bitmap.height, bitmap.pixels, bitmap.displayWidth, bitmap.displayHeight)
                        stillSizes[key] = bitmap.displayWidth to bitmap.displayHeight
                        uploadedStills += key
                        if (bitmap.hlg) hlgStills += key else hlgStills -= key
                    } catch (e: PreviewException) {
                        brokenStills += key
                        onError(context.getString(R.string.s5_picture_not_shown_why, e.message.orEmpty()))
                    }
                }
                if (!following) latest?.let(::show)
            }
        }
        return key.takeIf { it in uploadedStills }
    }

    /** Starts loading and uploading the LUTs the scene's layers use that are not on the GPU yet. */
    private fun ensureLuts(engine: PreviewEngine, scene: PreviewScene) {
        for (key in scene.layers.flatMap { effectLutKeys(it.fx.effects) }) {
            if (key <= 0 || key in uploadedLuts || key in loadingLuts || key in brokenLuts) continue
            loadingLuts += key
            scope.launch {
                val lut = withContext(Dispatchers.Default) { lutLoader(key) }
                loadingLuts -= key
                if (lut == null) {
                    brokenLuts += key
                    onError(context.getString(R.string.s5_lut_missing))
                    return@launch
                }
                try {
                    engine.uploadLut(key, lut.size, lut.toDirectBuffer())
                    uploadedLuts += key
                } catch (e: PreviewException) {
                    brokenLuts += key
                    onError(context.getString(R.string.s5_lut_not_shown, e.message.orEmpty()))
                }
                if (!following) latest?.let(::show)
            }
        }
    }

    /**
     * The file behind the asset with this key (any lane of it) vanished: close its decoders, which hold a dead descriptor.
     * Nothing is drawn from it while it is missing, and it gets a new key when it is readable again.
     */
    fun release(assetKey: Long) {
        val engine = engine ?: return
        val gone = open.filter { it.toLong() % LANE_STRIDE == assetKey }
        for (key in gone) {
            open -= key
            openUris -= key
            engine.closeAsset(key)
        }
        if (!following) latest?.let(::show)
    }

    /**
     * The decoder of [key] gave up (it broke, or the system took the codec back for another app while the editor was in the
     * background) and never decodes again: close it, so the other layers are drawn without it, and open a fresh one. Left open it kept
     * the whole preview black, because the scene waits for a picture of every layer. Returns true when the restart needs no message:
     * false for a decoder that stopped again shortly after a restart (the next one waits longer).
     */
    private fun restartDecoder(key: Int): Boolean {
        val engine = engine ?: return true
        if (key in opening) {
            stoppedWhileOpening += key
            return true
        }
        if (key !in open) return true  // closed meanwhile
        val now = SystemClock.uptimeMillis()
        val again = openRetry.stopped(key, now)
        open -= key
        openUris -= key
        engine.closeAsset(key)
        scheduleRetry(now)
        // While following, the next tick opens it.
        if (!following) latest?.let(::show)
        return !again
    }

    private fun scheduleRetry(nowMs: Long) {
        val wait = openRetry.nextRetryInMs(nowMs) ?: return
        main.removeCallbacks(retryOpen)
        main.postDelayed(retryOpen, wait)
    }

    /** Marks [key] as the most recently shown asset. */
    private fun touch(key: Int) {
        open -= key
        open += key
    }

    private fun reportSkipped(skipped: List<Int>) {
        val set = skipped.toSet()
        if (set == reportedSkipped) return
        reportedSkipped = set
        if (set.isNotEmpty()) {
            onError(context.resources.getQuantityString(R.plurals.s5_layers_hidden, maxDecoders, maxDecoders, set.size))
        }
    }

    private fun openThen(engine: PreviewEngine, request: PreviewRequest) {
        val key = request.assetKey
        opening += key
        scope.launch {
            var softwareInfo: com.alforjadigital.ultimatevideoeditor.engine.preview.AssetInfo? = null
            val error = try {
                withContext(Dispatchers.IO) {
                    val descriptor = context.contentResolver.openMediaFd(request.uri, "a media file")
                    engine.openAsset(key, descriptor, request.fpsNum, request.fpsDen)
                }.let { info ->
                    if (info.software) softwareInfo = info
                    val turned = info.rotationDegrees % 180 != 0
                    assetSizes[key] = if (turned) info.height to info.width else info.width to info.height
                }
                null
            } catch (e: MediaImportException) {
                context.getString(R.string.s5_preview_file_unreadable, e.message.orEmpty())
            } catch (e: PreviewException) {
                context.getString(R.string.s5_clip_not_previewable, e.message.orEmpty())
            }
            opening -= key
            val stopped = stoppedWhileOpening.remove(key)
            if (error != null) {
                val proxyOf = request.proxyAssetId
                if (proxyOf != null) {
                    // Only the stand-in failed: not a failure of the media. The owner stops offering the proxy,
                    // which re-sends the scene with the original.
                    onProxyFailed(proxyOf)
                } else {
                    if (openRetry.failed(key, SystemClock.uptimeMillis())) onError(error)
                    scheduleRetry(SystemClock.uptimeMillis())
                }
                if (!following) latest?.let(::show)  // lower layers may now be shown without it
                return@launch
            }
            open += key
            openRetry.opened(key)
            softwareInfo?.let { onSoftwareDecoding(it.proxyAdvised) }
            openUris[key] = request.uri
            if (stopped) {
                restartDecoder(key)
                return@launch
            }
            // The playhead may have moved while the asset was opening. While following, the next
            // tick sees the changed set of ready layers and re-anchors by itself.
            if (!following) latest?.let(::show)
        }
    }

    override fun close() {
        context.applicationContext.unregisterComponentCallbacks(trimCallbacks)
        main.removeCallbacks(restoreBudget)
        main.removeCallbacks(pressureCheck)
        main.removeCallbacks(retryOpen)
        engine?.close()
    }

    /** Running drift statistics (heard frame minus where the native clock is), logged every few seconds. */
    private class SyncStats {
        private var samples = 0L
        private var sum = 0L
        private var maxAbs = 0L
        private var reanchors = 0L
        private var windowStart = 0L

        fun record(heardFrame: Long, expected: Long?, reanchor: Boolean, nowNanos: Long) {
            if (windowStart == 0L) windowStart = nowNanos
            if (reanchor) reanchors++
            if (expected != null) {
                val drift = heardFrame - expected
                samples++
                sum += drift
                maxAbs = maxOf(maxAbs, kotlin.math.abs(drift))
            }
            if (nowNanos - windowStart >= LOG_INTERVAL_NANOS) {
                val mean = if (samples > 0) sum.toDouble() / samples else 0.0
                Log.d(SYNC_TAG, "t=${nowNanos / 1_000_000} samples=$samples meanDriftFrames=$mean maxAbsDriftFrames=$maxAbs reanchors=$reanchors")
                samples = 0
                sum = 0
                maxAbs = 0
                reanchors = 0
                windowStart = nowNanos
            }
        }
    }

    private companion object {
        /** The native index of an HLG source (`SourceColorSpace.HLG.transferIndex`), which an HDR photo is read as. */
        const val HLG_SOURCE = 1

        /** The native and audio clocks agree to well under this, so a re-anchor means a real discontinuity. */
        const val DRIFT_THRESHOLD_FRAMES = 2L
        const val BUDGET_RESTORE_MS = 60_000L
        const val PRESSURE_CHECK_MS = 3_000L
        const val SYNC_TAG = "UVSync"
        const val LOG_INTERVAL_NANOS = 5_000_000_000L
    }
}
