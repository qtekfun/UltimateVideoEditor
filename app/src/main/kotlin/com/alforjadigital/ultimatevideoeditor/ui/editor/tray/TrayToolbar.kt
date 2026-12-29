package com.alforjadigital.ultimatevideoeditor.ui.editor.tray

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import com.alforjadigital.ultimatevideoeditor.R
import com.alforjadigital.ultimatevideoeditor.ui.editor.EditorIcons
import com.alforjadigital.ultimatevideoeditor.ui.editor.ToolButton

/*
 * The media tray's one row of controls (SPECS 5.18). Everything is an icon button or a menu, plus a search field that takes the
 * room that is left, so the row is one button high whatever the tab, and the tiles below get the rest of the panel.
 */

/** One row, [TraySizing.TOOLBAR_DP] high: [content] lays out the search field (with weight) and the buttons. */
@Composable
internal fun TrayToolbar(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().height(TraySizing.TOOLBAR_DP.dp), verticalAlignment = Alignment.CenterVertically, content = content)
}

/** A compact search field: a magnifier, the text, and a clear button once something is typed. */
@Composable
internal fun RowScope.TraySearchField(query: String, onQuery: (String) -> Unit, placeholder: String) {
    // The query belongs to the editor; the field's own state follows it (the clear button, a restored tray) and reports typing back.
    val field = rememberTextFieldState(query)
    val report by rememberUpdatedState(onQuery)
    val current by rememberUpdatedState(query)
    LaunchedEffect(field, query) {
        if (field.text.toString() != query) field.setTextAndPlaceCursorAtEnd(query)
    }
    LaunchedEffect(field) {
        snapshotFlow { field.text.toString() }.collect { if (it != current) report(it) }
    }
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .weight(1f)
            .widthIn(min = 72.dp)
            .height(34.dp)
            .background(colors.surfaceContainerHighest, RoundedCornerShape(17.dp))
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(EditorIcons.Search, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Box(Modifier.weight(1f).padding(horizontal = 6.dp), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1)
            BasicTextField(
                state = field,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
            )
        }
        if (query.isNotEmpty()) {
            IconButton(onClick = { onQuery("") }, modifier = Modifier.size(34.dp)) {
                Icon(EditorIcons.Clear, contentDescription = stringResource(R.string.tray_tb_clear_search), modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** An icon button that is on or off (Select): the accent colour while on, and TalkBack hears it as selected. */
@Composable
internal fun TrayToggle(icon: ImageVector, description: String, on: Boolean, onClick: () -> Unit) {
    val tint = if (on) MaterialTheme.colorScheme.primary else LocalContentColor.current
    IconButton(onClick = onClick, modifier = Modifier.size(40.dp).semantics { selected = on }) {
        Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/** One entry of a [TrayMenu]: its text and whether it is the current choice (a check beside it). */
internal class TrayMenuOption(val label: String, val current: Boolean, val onPick: () -> Unit)

/**
 * An icon button that opens a menu of [options] (filter, order, view). [highlighted] draws the icon in the accent colour, to show
 * that something other than the default is chosen (a filter that hides files).
 */
@Composable
internal fun TrayMenu(icon: ImageVector, description: String, options: List<TrayMenuOption>, highlighted: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    Box {
        val tint = if (highlighted) MaterialTheme.colorScheme.primary else LocalContentColor.current
        IconButton(onClick = { open = true }, modifier = Modifier.size(40.dp)) {
            Icon(icon, contentDescription = description, tint = tint, modifier = Modifier.size(22.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (option in options) {
                DropdownMenuItem(
                    text = { Text(option.label) },
                    trailingIcon = if (option.current) ({ Icon(EditorIcons.SelectMany, contentDescription = null, modifier = Modifier.size(18.dp)) }) else null,
                    modifier = Modifier.semantics { selected = option.current },
                    onClick = { open = false; option.onPick() },
                )
            }
        }
    }
}

/** The view menu: small, medium or large tiles, or a list. Its icon is the current view. */
@Composable
internal fun TrayViewMenu(layout: TrayLayout, tileSize: TileSize, onLayout: (TrayLayout, TileSize) -> Unit) {
    val grid = layout == TrayLayout.GRID
    val options = TileSize.entries.map { size ->
        TrayMenuOption(stringResource(size.labelRes()), grid && size == tileSize) { onLayout(TrayLayout.GRID, size) }
    } + TrayMenuOption(stringResource(R.string.tray_view_list), !grid) { onLayout(TrayLayout.LIST, tileSize) }
    TrayMenu(if (grid) EditorIcons.GridView else EditorIcons.ListView, stringResource(R.string.tray_tb_view), options)
}

internal fun TileSize.labelRes(): Int = when (this) {
    TileSize.SMALL -> R.string.tray_view_small
    TileSize.MEDIUM -> R.string.tray_view_medium
    TileSize.LARGE -> R.string.tray_view_large
}

/** Refresh, as an icon (the folder view's path row). */
@Composable
internal fun TrayRefresh(onClick: () -> Unit) {
    ToolButton(EditorIcons.Refresh, stringResource(R.string.ed_fl_refresh), onClick = onClick)
}

/**
 * Two fingers spreading or closing on a grid step its tile size ([TileSize.afterPinch]); one finger is left alone, so scrolling,
 * tapping and holding a tile to drag it work as before. It watches the initial pass and consumes only two-finger moves, which keeps
 * the grid from scrolling under a pinch.
 */
@Composable
internal fun Modifier.pinchToResize(size: TileSize, onSize: (TileSize) -> Unit): Modifier {
    val currentSize by rememberUpdatedState(size)
    val currentOnSize by rememberUpdatedState(onSize)
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var zoom = 1f
            var stepped = currentSize
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    zoom *= event.calculateZoom()
                    stepped.afterPinch(zoom)?.let { next ->
                        if (next != stepped) currentOnSize(next)
                        stepped = next
                        zoom = 1f
                    }
                    event.changes.forEach { it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }
}
