package com.alforjadigital.ultimatevideoeditor.ui.editor.tray

import com.alforjadigital.ultimatevideoeditor.R
import com.alforjadigital.ultimatevideoeditor.domain.DropKind
import com.alforjadigital.ultimatevideoeditor.ui.editor.TrayDropLabel
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** What the editor does with a carried tile: it knows the timeline, the tray does not. All positions are root coordinates. */
interface TrayDragSink {
    /** A tile was picked up. */
    fun begin(assetId: String)

    /** Several picked tiles were picked up together, [assetIds] in the order they were picked; they land in a row. */
    fun beginGroup(assetIds: List<String>) = begin(assetIds.first())

    /**
     * A file of a linked folder was picked up: it is not in the project yet, so it is known by its [uri] and its [kind]. It is added
     * when it is released over the timeline, the way a file dragged in from another app is.
     */
    fun beginFile(uri: String, kind: AssetKind) = Unit

    /** The finger moved (also called when the timeline scrolled under a still finger). */
    fun move(x: Float, y: Float)

    /** The finger lifted at [x], [y]; returns true when the asset was released over the timeline and is placed. */
    fun drop(x: Float, y: Float): Boolean

    /** The drag ended without placing anything. */
    fun cancel()

    /** One animation frame while a tile is carried; the timeline scrolls here when the finger is near its edge. */
    fun frame(nowMs: Long)
}

/** The tile being carried, for the ghost. */
@Stable
class TrayCarry(
    val assetId: String,
    val name: String,
    val duration: String,
    val kind: AssetKind,
    val thumbnail: ImageBitmap?,
    /** Root position of the finger; the ghost follows it. */
    val position: Offset,
    /** Root position of the tile's centre, where the ghost flies back to on a cancel. */
    val home: Offset,
    val returning: Boolean = false,
    /** Set when the tile is a file of a linked folder (then [assetId] is the same URI): it is not in the library, so it cannot be reordered. */
    val fileUri: String? = null,
    /** Every asset carried, in order, when several picked tiles are carried together; [assetId] (the grabbed one) is among them. */
    val group: List<String> = listOf(assetId),
) {
    /** A copy that follows the finger to [to], or flies back home when [returning]. */
    fun moved(to: Offset, returning: Boolean = false): TrayCarry =
        TrayCarry(assetId, name, duration, kind, thumbnail, to, home, returning, fileUri, group)
}

/** One pointer of an event as the root observer sees it, in root coordinates. [newDown] is true on the event it landed. */
data class TrayPointer(val id: Long, val x: Float, val y: Float, val pressed: Boolean, val newDown: Boolean)

/**
 * Own pointer tracking for dragging a media tray tile onto the timeline (LumaFusion style), instead of the platform drag
 * and drop: see DECISIONS.md "Tray drag". The tile's gesture ([detectTrayDrag]) keeps receiving the finger's events after it
 * leaves the tile, so the drag can run anywhere on screen; [TrayDragGhost] draws what is carried above everything; the
 * [TrayDragSink] (the editor) does the timeline side. Created once per editor screen.
 */
@Stable
class TrayDragController {
    /** The tile in hand, or null. Read by the ghost and by the tray (which fades while a tile is carried). */
    var carry: TrayCarry? by mutableStateOf(null)
        private set

    /** The drag is active: a tile is picked up and not yet dropped or cancelled. */
    val isCarrying: Boolean get() = carry?.returning == false

    /** Set by the editor. */
    var sink: TrayDragSink? = null

    /** Moves an asset to the place of another in the library (a drop on a tile of the tray). */
    var onReorder: (assetId: String, toIndex: Int) -> Unit = { _, _ -> }

    /** Index of an asset in the library, for [onReorder]. */
    var indexOf: (assetId: String) -> Int = { -1 }

    /** Several picked tiles were released over the timeline: the tray leaves its pick mode, as after Add. */
    var onGroupPlaced: () -> Unit = {}

    private val tiles = HashMap<String, LayoutCoordinates>()

    /** Registers where a tile is (for drops on the tray) and returns the unregister function. */
    fun registerTile(assetId: String, coordinates: LayoutCoordinates) {
        tiles[assetId] = coordinates
    }

    fun unregisterTile(assetId: String) {
        tiles.remove(assetId)
    }

    /** The pointer that picked the tile up; the root observer follows only this one. */
    private var pointerId = -1L

    /** Where a failure inside the drag is logged; replaced in tests. */
    var logger: (String, Throwable) -> Unit = { message, error -> android.util.Log.e("UVTray", message, error) }

    internal fun pickUp(carry: TrayCarry, pointer: Long) {
        pointerId = pointer
        this.carry = carry
        guarded("begin") {
            val file = carry.fileUri
            when {
                file != null -> sink?.beginFile(file, carry.kind)
                carry.group.size > 1 -> sink?.beginGroup(carry.group)
                else -> sink?.begin(carry.assetId)
            }
        }
    }

    internal fun move(x: Float, y: Float) {
        val current = carry ?: return
        if (current.returning) return
        carry = current.moved(Offset(x, y))
        guarded("move") { sink?.move(x, y) }
    }

    /** The finger lifted at [x], [y]: place on the timeline, or reorder over another tile, else fly back. */
    internal fun drop(x: Float, y: Float) {
        val current = carry ?: return
        if (current.returning) return
        var placed = false
        guarded("drop") { placed = sink?.drop(x, y) == true }
        if (carry == null) return
        if (placed) {
            carry = null
            if (current.group.size > 1) guarded("group placed") { onGroupPlaced() }
            return
        }
        // A file of a linked folder is not in the library, so there is nowhere in the tray to move it to.
        val target = tileAt(x, y)?.takeIf { it != current.assetId && current.fileUri == null }
        if (target != null) {
            guarded("reorder") { onReorder(current.assetId, indexOf(target)) }
            carry = null
        } else {
            flyBack(current, notifySink = false)
        }
    }

    /** Back, a second finger, or the tile going away: forget the drag; the ghost returns to the tile. */
    fun cancel() {
        val current = carry ?: return
        if (current.returning) return
        flyBack(current, notifySink = true)
    }

    /** The ghost finished flying back (or was found stale). */
    internal fun finishReturn() {
        if (carry?.returning == true) carry = null
    }

    /** Any pointer event while a ghost is flying back and a new drag is not carried: the animation callback may have been lost; clear it. */
    internal fun finishStaleReturn() {
        val c = carry
        if (c != null && c.returning && System.nanoTime() / 1_000_000 - returningSince > RETURN_WATCHDOG_MS) carry = null
    }

    /** The editor is going away or something failed: end any drag at once, without animation. */
    fun reset() {
        val had = carry
        carry = null
        pointerId = -1L
        if (had != null && !had.returning) {
            val _ = runCatching { sink?.cancel() }
        }
    }

    /**
     * Feeds one pointer event, seen from the editor's root before any child (so it does not depend on the tile that started the drag
     * still being composed), while a tile is carried. Returns true when the event must be consumed: it belongs to the drag.
     * The lift of the carrying finger drops, a missing finger or a second one cancels, any other move moves the ghost.
     */
    fun onPointerEvent(samples: List<TrayPointer>): Boolean {
        val current = carry ?: return false
        if (current.returning) return false
        if (samples.any { it.id != pointerId && it.newDown }) {
            cancel()
            return true
        }
        val mine = samples.firstOrNull { it.id == pointerId }
        when {
            mine == null -> cancel()
            !mine.pressed -> drop(mine.x, mine.y)
            else -> move(mine.x, mine.y)
        }
        return true
    }

    private var returningSince = 0L

    private fun flyBack(current: TrayCarry, notifySink: Boolean) {
        returningSince = System.nanoTime() / 1_000_000
        carry = current.moved(current.position, returning = true)
        if (notifySink) guarded("cancel") { sink?.cancel() }
    }

    /** A failure in the editor's side (the native hit-test, an intent) ends the drag cleanly instead of leaving a ghost behind. */
    private inline fun guarded(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            logger("tray drag: $what failed, ending the drag", e)
            carry = null
            pointerId = -1L
            val _ = runCatching { sink?.cancel() }
        }
    }

    private fun tileAt(x: Float, y: Float): String? = tiles.entries.firstOrNull { (_, c) ->
        c.isAttached && c.boundsInRoot().let { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
    }?.key
}

/**
 * The gesture of a tile, armed phase only: a press held for [TrayDragMachine.DEFAULT_HOLD_MS] picks the tile up (with [onPickedUp]
 * for the haptic tick). Before the hold nothing is consumed, so a tap still clicks and a swipe still scrolls the tray. After the
 * pick up the tile is done: [TrayDragRoot] follows the finger (see [TrayDragController.onPointerEvent]).
 *
 * The lift is read from [androidx.compose.ui.input.pointer.PointerInputChange.pressed], never from `changedToUp()` after
 * consuming: `changedToUp()` is false for a consumed change, which is what left the ghost stuck in 0.3.9.
 */
internal suspend fun PointerInputScope.detectTrayDrag(
    controller: TrayDragController,
    enabled: Boolean,
    carryAt: (Offset) -> TrayCarry,
    rootOf: (Offset) -> Offset,
    onPickedUp: () -> Unit,
) {
    val slop = viewConfiguration.touchSlop
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (!enabled || controller.carry != null) return@awaitEachGesture
        val machine = TrayDragMachine(slopPx = slop)
        val id = down.id.value
        val start = rootOf(down.position)
        machine.down(id, start.x, start.y, SystemClock.uptimeMillis())
        try {
            // Armed: watch only. The hold may run out while the finger rests, so each wait is capped by what is left of it.
            while (machine.phase == TrayDragPhase.ARMED) {
                val event = withTimeoutOrNull(machine.remainingHoldMs(SystemClock.uptimeMillis()).coerceAtLeast(1)) { awaitPointerEvent() }
                val step = if (event == null) {
                    machine.holdElapsed()
                } else {
                    if (event.changes.any { it.id != down.id && it.changedToDown() }) {
                        machine.secondPointer()
                    } else {
                        val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                        val p = rootOf(change.position)
                        when {
                            change.isConsumed -> machine.interrupt()
                            !change.pressed -> machine.up(id, p.x, p.y)
                            else -> machine.move(id, p.x, p.y, SystemClock.uptimeMillis())
                        }
                    }
                }
                when (step) {
                    is TrayDragStep.PickedUp -> {
                        onPickedUp()
                        controller.pickUp(carryAt(Offset(step.x, step.y)), id)
                        return@awaitEachGesture
                    }
                    is TrayDragStep.Cancelled, TrayDragStep.Tapped -> return@awaitEachGesture
                    else -> Unit
                }
            }
        } finally {
            // Nothing to undo: once the tile is picked up the editor's root observer owns the finger (a disposed tile cannot kill the drag).
        }
    }
}

private const val RETURN_WATCHDOG_MS = 400L
private val GhostSize = 96.dp
private val GhostLift = 56.dp
private val DropLabelHeight = 24.dp

/**
 * The tile in hand, drawn above the whole editor at the finger: its picture with name and duration, a little larger than the tile,
 * with a soft shadow. It takes no touches. After a cancel it flies back to its tile and fades.
 */
@Composable
fun TrayDragGhost(controller: TrayDragController, modifier: Modifier = Modifier, dropLabel: String? = null) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    Box(modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        val carry = controller.carry ?: return@Box
        val density = LocalDensity.current
        val sizePx = with(density) { GhostSize.toPx() }
        val liftPx = with(density) { GhostLift.toPx() }
        val target = if (carry.returning) carry.home else Offset(carry.position.x, carry.position.y - liftPx)
        val centre by animateOffsetAsState(target, if (carry.returning) tween(220) else snap(), label = "ghost") // i18n-ok: animation name
        val alpha by animateFloatAsState(if (carry.returning) 0f else 1f, tween(220), label = "ghostAlpha") // i18n-ok: animation name
        val scale by animateFloatAsState(if (carry.returning) 1f else 1.08f, tween(120), label = "ghostScale") // i18n-ok: animation name
        LaunchedEffect(carry.returning) {
            if (carry.returning) {
                kotlinx.coroutines.delay(240)
                controller.finishReturn()
            }
        }
        // Frames drive the timeline's edge scrolling while the tile is carried.
        LaunchedEffect(carry.assetId, carry.returning) {
            if (!carry.returning) {
                while (true) withFrameMillis { controller.sink?.frame(SystemClock.uptimeMillis()) }
            }
        }
        // What letting go here does ("V2 · Overwrite", "New lane"), just above the tile so the finger does not cover it.
        if (dropLabel != null && !carry.returning) {
            val labelHeightPx = with(density) { DropLabelHeight.toPx() }
            Box(
                Modifier
                    .offset {
                        IntOffset(
                            (centre.x - origin.x - sizePx).roundToInt(),
                            (centre.y - origin.y - sizePx * scale / 2 - labelHeightPx - with(density) { 6.dp.toPx() }).roundToInt(),
                        )
                    }
                    .width(GhostSize * 2)
                    .height(DropLabelHeight)
                    .clearAndSetSemantics { },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    dropLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                    color = Color.White,
                    modifier = Modifier
                        .shadow(6.dp, RoundedCornerShape(12.dp))
                        .background(Color(0xE61B1F2A), RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }
        Box(
            Modifier
                .offset { IntOffset((centre.x - origin.x - sizePx / 2).roundToInt(), (centre.y - origin.y - sizePx / 2).roundToInt()) }
                .size(GhostSize)
                .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
                .shadow(12.dp, RoundedCornerShape(10.dp))
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF1B1F2A))
                .clearAndSetSemantics { },
        ) {
            if (carry.thumbnail != null) {
                Image(carry.thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(
                    when (carry.kind) { AssetKind.AUDIO -> "♪"; AssetKind.PHOTO -> "▣"; AssetKind.VIDEO -> "▶" },
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center),
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
            Text(
                carry.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 10.sp,
                color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 4.dp),
            )
            if (carry.group.size > 1) {
                // How many go with it: they land in a row, in the order they were picked.
                Text(
                    pluralStringResource(R.plurals.tray_carry_count, carry.group.size, carry.group.size),
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.align(Alignment.TopStart).padding(3.dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(9.dp)).padding(horizontal = 6.dp),
                )
            }
            if (carry.duration.isNotEmpty()) {
                Text(
                    carry.duration,
                    fontSize = 10.sp,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(3.dp).background(Color(0xCC000000), RoundedCornerShape(3.dp)).padding(horizontal = 3.dp),
                )
            }
        }
    }
}

/**
 * The editor's root. Sees every pointer event before its children (initial pass) and, while a tile is carried, follows the finger that
 * picked it up: moves, lift (drop), a missing or second finger (cancel). It consumes those events so the tray does not scroll and no
 * click fires. Also owns the ghost, and ends any drag when the editor leaves composition.
 */
@Composable
fun TrayDragRoot(controller: TrayDragController, modifier: Modifier = Modifier, dropLabel: String? = null, content: @Composable () -> Unit) {
    var origin by remember { mutableStateOf(Offset.Zero) }
    androidx.compose.runtime.DisposableEffect(controller) { onDispose { controller.reset() } }
    Box(
        modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .pointerInput(controller) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (controller.carry == null) continue
                        val samples = event.changes.map {
                            TrayPointer(it.id.value, it.position.x + origin.x, it.position.y + origin.y, it.pressed, it.changedToDownIgnoreConsumed())
                        }
                        if (controller.onPointerEvent(samples)) event.changes.forEach { it.consume() }
                        else controller.finishStaleReturn()
                    }
                }
            },
    ) {
        content()
        TrayDragGhost(controller, Modifier.fillMaxSize(), dropLabel)
    }
}

/** The text of the label at the finger for [label], or null when the carried media is not over the timeline. */
@Composable
fun trayDropText(label: TrayDropLabel?): String? {
    label ?: return null
    val lane = label.lane
    return when {
        label.kind == DropKind.NEW_LANE -> stringResource(R.string.ed_tray_drop_new_lane)
        label.kind == DropKind.CANCEL || lane == null -> stringResource(R.string.ed_tray_drop_cancel)
        label.kind == DropKind.INSERT -> stringResource(R.string.ed_tray_drop_insert, lane)
        label.kind == DropKind.OVERWRITE -> stringResource(R.string.ed_tray_drop_overwrite, lane)
        else -> stringResource(R.string.ed_tray_drop_place, lane)
    }
}
