package com.alforjadigital.ultimatevideoeditor.ui.editor

import androidx.compose.foundation.verticalScroll
import com.alforjadigital.ultimatevideoeditor.ui.ValueSlider
import com.alforjadigital.ultimatevideoeditor.ui.text.asString
import com.alforjadigital.ultimatevideoeditor.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.alforjadigital.ultimatevideoeditor.domain.Effect
import com.alforjadigital.ultimatevideoeditor.domain.EffectType
import com.alforjadigital.ultimatevideoeditor.domain.GradeCurve
import com.alforjadigital.ultimatevideoeditor.domain.GradeCurves
import com.alforjadigital.ultimatevideoeditor.domain.ParamIds
import kotlin.math.roundToInt

/** What the colour section needs from the look library; null where no library is provided (looks are hidden). */
internal data class LookActions(
    val state: LookLibraryState,
    val save: (String, Effect) -> Unit,
    val delete: (String) -> Unit,
    val copy: (Effect) -> Unit,
    val clearError: () -> Unit,
)

internal val LocalLookActions = staticCompositionLocalOf<LookActions?> { null }

private val GRADE_DEFAULTS = EffectType.COLOR_GRADE.defaults

// Indices into the colour grade's values; see render/grade_math.h.
private const val LIFT = 0
private const val GAMMA = 4
private const val GAIN = 8
private const val OFFSET = 12

/**
 * The editor of a colour grade effect: looks, lift / gamma / gain wheels with master sliders, the primary
 * sliders and the tone curves. Every drag is shown live and committed as one undo step when released
 * (`EndFxEdit`), like the other effect sliders.
 */
@Composable
internal fun ColorGradeEditor(effect: Effect, onIntent: (EditorIntent) -> Unit) {
    val finish = EditorIntent.EndFxEdit(commit = true)
    fun change(index: Int, value: Double) {
        onIntent(EditorIntent.UpdateGrade(effect.id, effect.values.toMutableList().also { it[index] = value }, effect.curves))
    }
    LookRow(effect, onIntent)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        ColorWheel(stringResource(R.string.ed_2b_lift), effect, LIFT, onIntent, Modifier.weight(1f))
        ColorWheel(stringResource(R.string.ed_2b_gamma), effect, GAMMA, onIntent, Modifier.weight(1f))
        ColorWheel(stringResource(R.string.ed_2b_gain), effect, GAIN, onIntent, Modifier.weight(1f))
    }
    for (channel in 0 until 3) {
        val index = OFFSET + channel
        val param = EffectType.COLOR_GRADE.params[index]
        GradeSlider(effectParamName(param.name), effect.values[index], param.min, param.max, onIntent, finish, ParamIds.fx(effect.id, index)) { change(index, it) }
    }
    for (index in 15..20) {
        val param = EffectType.COLOR_GRADE.params[index]
        GradeSlider(effectParamName(param.name), effect.values[index], param.min, param.max, onIntent, finish, ParamIds.fx(effect.id, index)) { change(index, it) }
    }
    CurvesEditor(effect, onIntent)
    TextButton(
        onClick = {
            onIntent(EditorIntent.UpdateGrade(effect.id, GRADE_DEFAULTS, null))
            onIntent(finish)
        },
        enabled = effect.values != GRADE_DEFAULTS || effect.curves != null,
    ) { Text(stringResource(R.string.ed_2b_reset_colour_grade)) }
}

@Composable
private fun GradeSlider(
    label: String,
    value: Double,
    min: Double,
    max: Double,
    onIntent: (EditorIntent) -> Unit,
    finish: EditorIntent,
    paramId: String,
    onChange: (Double) -> Unit,
) {
    InspectorSlider(
        label = label,
        value = value.toFloat(),
        range = min.toFloat()..max.toFloat(),
        readout = readout(value, max - min),
        onIntent = onIntent,
        finish = finish,
        paramId = paramId,
    ) { onChange(it.toDouble()) }
}

private fun readout(value: Double, span: Double): String =
    if (span <= 2.0) "%.2f".format(value) else "${value.roundToInt()}"

// --- looks, copy and paste ---------------------------------------------------------------

@Composable
private fun LookRow(effect: Effect, onIntent: (EditorIntent) -> Unit) {
    val actions = LocalLookActions.current ?: return
    var saving by remember { mutableStateOf(false) }
    var browsing by remember { mutableStateOf(false) }
    val clipboard = actions.state.clipboard
    Row(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { browsing = true }) { Text(stringResource(R.string.ed_2b_looks, actions.state.looks.size)) }
        TextButton(onClick = { saving = true }) { Text(stringResource(R.string.ed_2b_save_look)) }
        TextButton(onClick = { actions.copy(effect) }) { Text(stringResource(R.string.ed_2b_copy_grade)) }
        TextButton(
            onClick = { clipboard?.let { onIntent(EditorIntent.ApplyGrade(it.values, it.curves)) } },
            enabled = clipboard != null,
        ) { Text(stringResource(R.string.ed_2b_paste_grade)) }
    }
    if (saving) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text(stringResource(R.string.ed_2b_save_look)) },
            text = {
                Column {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.hub_sort_name)) }, singleLine = true)
                    actions.state.error?.let { Text(it.asString(), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        actions.save(name, effect)
                        saving = false
                    },
                    enabled = name.isNotBlank(),
                ) { Text(stringResource(R.string.ed_2b_save)) }
            },
            dismissButton = { TextButton(onClick = { saving = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
    if (browsing) {
        AlertDialog(
            onDismissRequest = { browsing = false },
            title = { Text(stringResource(R.string.ed_2b_looks_2)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (actions.state.looks.isEmpty()) {
                        Text(stringResource(R.string.ed_2b_no_looks_yet_grade_a), style = MaterialTheme.typography.bodyMedium)
                    }
                    for (look in actions.state.looks) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(look.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                            TextButton(
                                onClick = {
                                    onIntent(EditorIntent.ApplyGrade(look.values, look.curves))
                                    browsing = false
                                },
                                modifier = Modifier.described(stringResource(R.string.ed_2b_apply_look, look.name)),
                            ) { Text(stringResource(R.string.ed_2a_apply)) }
                            TextButton(
                                onClick = { actions.delete(look.id) },
                                modifier = Modifier.described(stringResource(R.string.ed_2b_delete_look, look.name)),
                            ) { Text(stringResource(R.string.common_delete)) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { browsing = false }) { Text(stringResource(R.string.common_close)) } },
        )
    }
}

// --- wheels ---------------------------------------------------------------------------------

private val WHEEL_RING = listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)

@Composable
private fun ColorWheel(title: String, effect: Effect, first: Int, onIntent: (EditorIntent) -> Unit, modifier: Modifier) {
    val current by rememberUpdatedState(effect)
    val (storedX, storedY) = WheelMath.toPuck(effect.values[first], effect.values[first + 1], effect.values[first + 2])
    var dragging by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val (puckX, puckY) = dragging ?: (storedX to storedY)
    val finish = EditorIntent.EndFxEdit(commit = true)

    fun push(x: Double, y: Double) {
        val (r, g, b) = WheelMath.toRgb(x, y)
        val values = current.values.toMutableList().also {
            it[first] = r
            it[first + 1] = g
            it[first + 2] = b
        }
        onIntent(EditorIntent.UpdateGrade(current.id, values, current.curves))
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        Text(title, style = MaterialTheme.typography.labelMedium)
        val wheelDescription = stringResource(R.string.ed_2b_wheel_description, title, "%.2f".format(effect.values[first]), "%.2f".format(effect.values[first + 1]), "%.2f".format(effect.values[first + 2]))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .described(wheelDescription)
                .pointerInput(first) {
                    // Only a drag that starts on the puck moves it; a swipe elsewhere over the wheel scrolls the panel.
                    detectGrabbedDrag(
                        grabs = { o ->
                            val (px, py) = WheelMath.toPuck(current.values[first], current.values[first + 1], current.values[first + 2])
                            WheelMath.grabs(o.x, o.y, size.width.toFloat(), px, py)
                        },
                        onDrag = { at ->
                            val p = WheelMath.fromTouch(at.x, at.y, size.width.toFloat())
                            dragging = p
                            push(p.first, p.second)
                        },
                        onEnd = {
                            dragging = null
                            onIntent(finish)
                        },
                    )
                }
                .pointerInput(first) {
                    detectTapGestures(
                        onDoubleTap = {
                            push(0.0, 0.0)
                            onIntent(finish)
                        },
                        onTap = { o ->
                            val p = WheelMath.fromTouch(o.x, o.y, size.width.toFloat())
                            push(p.first, p.second)
                            onIntent(finish)
                        },
                    )
                },
        ) {
            val radius = size.minDimension / 2f
            val centre = Offset(size.width / 2f, size.height / 2f)
            drawCircle(brush = Brush.sweepGradient(WHEEL_RING, centre), radius = radius, center = centre, alpha = 0.75f)
            drawCircle(
                brush = Brush.radialGradient(listOf(Color(0xFF303030), Color.Transparent), centre, radius),
                radius = radius,
                center = centre,
            )
            drawCircle(color = Color.White.copy(alpha = 0.5f), radius = radius, center = centre, style = Stroke(width = 2f))
            val puck = Offset(centre.x + (puckX * radius).toFloat(), centre.y + (puckY * radius).toFloat())
            drawCircle(color = Color.Black, radius = 9f, center = puck)
            drawCircle(color = Color.White, radius = 7f, center = puck)
        }
        val master = effect.values[first + 3]
        ValueSlider(
            value = master.toFloat(),
            onValueChange = { v ->
                onIntent(EditorIntent.UpdateGrade(current.id, current.values.toMutableList().also { it[first + 3] = v.toDouble() }, current.curves))
            },
            onValueChangeFinished = { onIntent(finish) },
            valueRange = -1f..1f,
            modifier = Modifier.described(stringResource(R.string.ed_2b_master_description, title, "%.2f".format(master))),
        )
        TextButton(
            onClick = {
                onIntent(
                    EditorIntent.UpdateGrade(
                        current.id,
                        current.values.toMutableList().also { for (i in 0..3) it[first + i] = 0.0 },
                        current.curves,
                    ),
                )
                onIntent(finish)
            },
            enabled = (0..3).any { effect.values[first + it] != 0.0 },
            modifier = Modifier.described(stringResource(R.string.ed_2b_reset_2, title)),
        ) { Text(stringResource(R.string.ed_2b_reset)) }
    }
}

// --- curves ---------------------------------------------------------------------------------

private val CURVE_COLOURS = listOf(Color.White, Color(0xFFFF5A52), Color(0xFF4CD964), Color(0xFF4DA3FF))
private val CURVE_NAMES = listOf(R.string.ed_2b_curve_master, R.string.ed_2a_colour_red, R.string.ed_2a_colour_green, R.string.ed_2a_colour_blue)
private const val GRAB_RADIUS = 0.08
private const val DRAW_STEPS = 64

private fun GradeCurves.channel(index: Int): GradeCurve = when (index) {
    0 -> master
    1 -> red
    2 -> green
    else -> blue
}

private fun GradeCurves.with(index: Int, curve: GradeCurve): GradeCurves = when (index) {
    0 -> copy(master = curve)
    1 -> copy(red = curve)
    2 -> copy(green = curve)
    else -> copy(blue = curve)
}

@Composable
private fun CurvesEditor(effect: Effect, onIntent: (EditorIntent) -> Unit) {
    val current by rememberUpdatedState(effect)
    var channel by remember { mutableIntStateOf(0) }
    var working by remember { mutableStateOf<GradeCurve?>(null) }
    val curves = effect.curves ?: GradeCurves.IDENTITY
    val curve = working ?: curves.channel(channel)
    val finish = EditorIntent.EndFxEdit(commit = true)

    fun push(next: GradeCurve) {
        val updated = (current.curves ?: GradeCurves.IDENTITY).with(channel, next)
        onIntent(EditorIntent.UpdateGrade(current.id, current.values, updated))
    }

    Text(stringResource(R.string.ed_2b_curves), style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
        for (i in CURVE_NAMES.indices) {
            FilterChip(selected = channel == i, onClick = { channel = i }, label = { Text(stringResource(CURVE_NAMES[i])) })
        }
    }
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .padding(horizontal = 24.dp)
            .described(stringResource(R.string.ed_2b_curve_points_tap_to_add, stringResource(CURVE_NAMES[channel]), curve.points.size))
            .pointerInput(channel) {
                // Only a drag that starts on a point moves it; a swipe elsewhere over the plot scrolls the panel.
                var index: Int? = null
                detectGrabbedDrag(
                    grabs = { o ->
                        val base = current.curves?.channel(channel) ?: GradeCurve()
                        index = CurveEdit.nearest(base, o.x / size.width.toDouble(), 1.0 - o.y / size.height.toDouble(), GRAB_RADIUS)
                        if (index != null) working = base
                        index != null
                    },
                    onDrag = { at ->
                        val i = index
                        val base = working
                        if (i != null && base != null) {
                            val moved = CurveEdit.move(base, i, at.x / size.width.toDouble(), 1.0 - at.y / size.height.toDouble())
                            working = moved
                            push(moved)
                        }
                    },
                    onEnd = {
                        working = null
                        index = null
                        onIntent(finish)
                    },
                )
            }
            .pointerInput(channel) {
                detectTapGestures(
                    onTap = { o ->
                        val base = current.curves?.channel(channel) ?: GradeCurve()
                        val added = CurveEdit.add(base, o.x / size.width.toDouble(), 1.0 - o.y / size.height.toDouble())
                        if (added != null) {
                            push(added)
                            onIntent(finish)
                        }
                    },
                    onLongPress = { o ->
                        val base = current.curves?.channel(channel) ?: GradeCurve()
                        val hit = CurveEdit.nearest(base, o.x / size.width.toDouble(), 1.0 - o.y / size.height.toDouble(), GRAB_RADIUS)
                        if (hit != null) {
                            val removed = CurveEdit.remove(base, hit)
                            if (removed != base) {
                                push(removed)
                                onIntent(finish)
                            }
                        }
                    },
                )
            },
    ) {
        val w = size.width
        val h = size.height
        drawRect(Color(0xFF1B1B1B))
        for (i in 1..3) {
            val f = i / 4f
            drawLine(Color(0x33FFFFFF), Offset(w * f, 0f), Offset(w * f, h))
            drawLine(Color(0x33FFFFFF), Offset(0f, h * f), Offset(w, h * f))
        }
        drawLine(Color(0x55FFFFFF), Offset(0f, h), Offset(w, 0f))
        val line = Path()
        for (s in 0..DRAW_STEPS) {
            val x = s / DRAW_STEPS.toDouble()
            val p = Offset((x * w).toFloat(), ((1.0 - curve.valueAt(x)) * h).toFloat())
            if (s == 0) line.moveTo(p.x, p.y) else line.lineTo(p.x, p.y)
        }
        drawPath(line, CURVE_COLOURS[channel], style = Stroke(width = 4f))
        for (p in curve.points) {
            val centre = Offset((p.x * w).toFloat(), ((1.0 - p.y) * h).toFloat())
            drawCircle(Color.Black, 11f, centre)
            drawCircle(CURVE_COLOURS[channel], 8f, centre)
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = {
                push(GradeCurve())
                onIntent(finish)
            },
            enabled = !curve.isIdentity,
        ) { Text(stringResource(R.string.ed_2b_reset_curve, stringResource(CURVE_NAMES[channel]).lowercase())) }
        Box(modifier = Modifier.weight(1f))
    }
}
