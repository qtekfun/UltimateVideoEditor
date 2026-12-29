package com.alforjadigital.ultimatevideoeditor.ui.editor.title

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import com.alforjadigital.ultimatevideoeditor.domain.ShapeLayer
import com.alforjadigital.ultimatevideoeditor.ui.editor.EditorState
import com.alforjadigital.ultimatevideoeditor.ui.editor.PlacedLayer
import com.alforjadigital.ultimatevideoeditor.ui.editor.PreviewGeometry
import com.alforjadigital.ultimatevideoeditor.ui.editor.PreviewLayers

/**
 * Marks the selected layer of a multilayer title on the preview: a ring and cross at its centre, plus
 * its outline when it is a shape. The preview's drag, pinch and twist gestures move that layer while it
 * is selected, so this is what the user is holding. Draws nothing when no layer is selected.
 */
@Composable
fun LayerHandleOverlay(state: EditorState, modifier: Modifier = Modifier) {
    val index = state.selectedTitleLayer ?: return
    val clip = state.selectedClip ?: return
    val layer = clip.title?.layers?.getOrNull(index) ?: return
    val pose = state.selectedPose ?: clip.transform
    val canvasWidth = state.canvasWidth
    val canvasHeight = state.canvasHeight
    Canvas(modifier = modifier) {
        val rect = PreviewGeometry.canvasRect(canvasWidth, canvasHeight, size.width, size.height)
        if (rect.isEmpty) return@Canvas
        val viewScale = PreviewGeometry.viewScale(rect, canvasWidth)
        // The title is centred on the canvas, then moved and scaled by the clip's pose; the layer sits inside it.
        val cx = rect.x + rect.width / 2f + ((pose.positionX + layer.placement.offsetX * canvasWidth * pose.scaleX) * viewScale).toFloat()
        val cy = rect.y + rect.height / 2f + ((pose.positionY + layer.placement.offsetY * canvasHeight * pose.scaleY) * viewScale).toFloat()
        val center = Offset(cx, cy)
        val ring = 14.dp.toPx()
        val stroke = Stroke(width = 2.dp.toPx())
        val color = Color(HANDLE_COLOR)
        drawCircle(color = color, radius = ring, center = center, style = stroke)
        drawLine(color, Offset(cx - ring * 1.6f, cy), Offset(cx + ring * 1.6f, cy), strokeWidth = stroke.width)
        drawLine(color, Offset(cx, cy - ring * 1.6f), Offset(cx, cy + ring * 1.6f), strokeWidth = stroke.width)
        if (layer is ShapeLayer) {
            val w = (layer.widthFraction * canvasWidth * layer.placement.scale * pose.scaleX * viewScale).toFloat()
            val h = (layer.heightFraction * canvasHeight * layer.placement.scale * pose.scaleY * viewScale).toFloat()
            rotate(degrees = (layer.placement.rotationDegrees + pose.rotationDegrees).toFloat(), pivot = center) {
                drawRect(color = color, topLeft = Offset(cx - w / 2f, cy - h / 2f), size = Size(w, h), style = stroke)
            }
        }
    }
}

private const val HANDLE_COLOR = 0xFF00E5FF

/**
 * Marks the selected clip while the preview's Transform mode is on: the same ring and cross, at the clip's centre (its position
 * on the canvas), so the picture shows what drag, pinch and twist hold. Draws nothing otherwise, or when a title layer is
 * selected (that layer has its own mark).
 */
@Composable
fun ClipHandleOverlay(state: EditorState, placed: List<PlacedLayer>, modifier: Modifier = Modifier) {
    if (!state.previewTransformOn || state.selectedTitleLayer != null) return
    val pose = state.selectedPose ?: return
    // The clip's own outline as drawn (size from the preview, pose from the state so it follows a drag at once).
    val layer = placed.lastOrNull { it.clipId == state.selectedClipId }?.copy(transform = pose)
    val canvasWidth = state.canvasWidth
    val canvasHeight = state.canvasHeight
    Canvas(modifier = modifier) {
        val rect = PreviewGeometry.canvasRect(canvasWidth, canvasHeight, size.width, size.height)
        if (rect.isEmpty) return@Canvas
        val viewScale = PreviewGeometry.viewScale(rect, canvasWidth)
        val cx = rect.x + rect.width / 2f + (pose.positionX * viewScale).toFloat()
        val cy = rect.y + rect.height / 2f + (pose.positionY * viewScale).toFloat()
        val ring = 14.dp.toPx()
        val stroke = Stroke(width = 2.dp.toPx())
        val color = Color(HANDLE_COLOR)
        if (layer != null) {
            val corners = PreviewLayers.corners(layer, canvasWidth, canvasHeight)
                .map { Offset(rect.x + (it.x * viewScale).toFloat(), rect.y + (it.y * viewScale).toFloat()) }
            if (corners.size == 4) {
                val outline = Path().apply {
                    moveTo(corners[0].x, corners[0].y)
                    for (i in 1 until 4) lineTo(corners[i].x, corners[i].y)
                    close()
                }
                drawPath(outline, color = color, style = Stroke(width = 3.dp.toPx()))
                for (corner in corners) drawCircle(color = color, radius = 5.dp.toPx(), center = corner)
            }
        }
        drawCircle(color = color, radius = ring, center = Offset(cx, cy), style = stroke)
        drawLine(color, Offset(cx - ring * 1.6f, cy), Offset(cx + ring * 1.6f, cy), strokeWidth = stroke.width)
        drawLine(color, Offset(cx, cy - ring * 1.6f), Offset(cx, cy + ring * 1.6f), strokeWidth = stroke.width)
        // The canvas edge, so it is plain that the picture is in edit mode and where the frame ends.
        drawRect(color = color.copy(alpha = 0.6f), topLeft = Offset(rect.x, rect.y), size = Size(rect.width, rect.height), style = stroke)
    }
}

