package com.alforjadigital.ultimatevideoeditor.ui.editor

import com.alforjadigital.ultimatevideoeditor.domain.ClipTransform
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * A clip as the preview draws it, so a touch on the picture can find it and an outline can mark it. The compositor
 * (`render/layout_math.h`) fits a video frame of [displayWidth] x [displayHeight] (rotation applied) "contain" into the
 * canvas; a photo or sticker arrives already at its size in canvas pixels ([fitted] false). Then the clip's [transform]
 * scales it about its centre, turns it clockwise and moves its centre (canvas pixels, +y down).
 */
data class PlacedLayer(
    val clipId: String,
    val displayWidth: Int,
    val displayHeight: Int,
    val transform: ClipTransform,
    val fitted: Boolean,
)

/** A point in canvas pixels (+y down). */
data class CanvasPoint(val x: Double, val y: Double)

object PreviewLayers {
    /** The four corners of [layer] on a [canvasWidth] x [canvasHeight] canvas, clockwise from the top left; empty when degenerate. */
    fun corners(layer: PlacedLayer, canvasWidth: Int, canvasHeight: Int): List<CanvasPoint> {
        val half = halfSize(layer, canvasWidth, canvasHeight) ?: return emptyList()
        val (hx, hy) = half
        val t = layer.transform
        val rad = Math.toRadians(t.rotationDegrees)
        val cs = cos(rad)
        val sn = sin(rad)
        val cx = canvasWidth / 2.0 + t.positionX
        val cy = canvasHeight / 2.0 + t.positionY
        return listOf(-hx to -hy, hx to -hy, hx to hy, -hx to hy).map { (u, v) ->
            CanvasPoint(cx + cs * u - sn * v, cy + sn * u + cs * v)
        }
    }

    /** True when the canvas point ([x], [y]) is on [layer]'s picture. */
    fun contains(layer: PlacedLayer, canvasWidth: Int, canvasHeight: Int, x: Double, y: Double): Boolean {
        val (hx, hy) = halfSize(layer, canvasWidth, canvasHeight) ?: return false
        val t = layer.transform
        val rad = Math.toRadians(t.rotationDegrees)
        val dx = x - (canvasWidth / 2.0 + t.positionX)
        val dy = y - (canvasHeight / 2.0 + t.positionY)
        // Undo the clockwise turn to get the point in the picture's own axes.
        val u = cos(rad) * dx + sin(rad) * dy
        val v = -sin(rad) * dx + cos(rad) * dy
        return abs(u) <= hx && abs(v) <= hy
    }

    /**
     * The clip under the canvas point ([x], [y]): the topmost of [bottomFirst] whose picture covers it. Invisible layers
     * (opacity 0) are passed over, so a faded-out clip never hides the one under it.
     */
    fun hit(bottomFirst: List<PlacedLayer>, canvasWidth: Int, canvasHeight: Int, x: Double, y: Double): String? =
        bottomFirst.lastOrNull { it.transform.opacity > 0.0 && contains(it, canvasWidth, canvasHeight, x, y) }?.clipId

    private fun halfSize(layer: PlacedLayer, canvasWidth: Int, canvasHeight: Int): Pair<Double, Double>? {
        if (canvasWidth <= 0 || canvasHeight <= 0 || layer.displayWidth <= 0 || layer.displayHeight <= 0) return null
        val fit = if (layer.fitted) {
            min(canvasWidth.toDouble() / layer.displayWidth, canvasHeight.toDouble() / layer.displayHeight)
        } else {
            1.0
        }
        val t = layer.transform
        return layer.displayWidth * fit * abs(t.scaleX) / 2.0 to layer.displayHeight * fit * abs(t.scaleY) / 2.0
    }
}
