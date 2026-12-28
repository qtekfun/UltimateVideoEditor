package com.alforjadigital.ultimatevideoeditor.ui.editor

import com.alforjadigital.ultimatevideoeditor.ui.templates.sampleText
import com.alforjadigital.ultimatevideoeditor.ui.templates.nameText
import com.alforjadigital.ultimatevideoeditor.ui.text.asString
import com.alforjadigital.ultimatevideoeditor.ui.text.resolve
import androidx.compose.ui.platform.LocalContext
import com.alforjadigital.ultimatevideoeditor.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.alforjadigital.ultimatevideoeditor.domain.MarkerKind
import com.alforjadigital.ultimatevideoeditor.domain.TextTemplate
import com.alforjadigital.ultimatevideoeditor.domain.TextTemplates

/**
 * The marker button. One tap drops a marker at the playhead (the hint chip over the timeline offers Edit);
 * a long press opens the rest: previous and next marker, the beat tools and marker snapping.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MarkerMenu(state: EditorState, onIntent: (EditorIntent) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val markers = state.timeline.markers
    val beatCount = markers.count { it.kind == MarkerKind.BEAT }
    val description = stringResource(R.string.ed_2a_add_a_marker_at_the, markers.size - beatCount, beatCount)
    Box {
        // Not a ToolButton: its tooltip also listens for a long press and would fight the menu.
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.ed_2a_add_a_marker_at_the_2),
                    onLongClickLabel = stringResource(R.string.ed_2a_open_marker_and_beat_tools),
                    onClick = { onIntent(MarkerIntent.AddAtPlayhead) },
                    onLongClick = { open = true },
                )
                .semantics { contentDescription = description },
            contentAlignment = Alignment.Center,
        ) {
            Icon(imageVector = EditorIcons.Flag, contentDescription = null, modifier = Modifier.size(22.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ed_2a_previous_marker)) },
                enabled = markers.isNotEmpty(),
                onClick = { open = false; onIntent(MarkerIntent.SeekPrevious) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ed_2a_next_marker)) },
                enabled = markers.isNotEmpty(),
                onClick = { open = false; onIntent(MarkerIntent.SeekNext) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.flags_menu_list)) },
                onClick = { open = false; onIntent(MarkerIntent.OpenList) },
            )
            DropdownMenuItem(
                text = { Text(if (state.isAnalyzingBeats) stringResource(R.string.ed_2a_finding_beats) else stringResource(R.string.ed_2a_find_beats_in_the_selected)) },
                enabled = state.selectedClipId != null && !state.isAnalyzingBeats,
                onClick = { open = false; onIntent(EditorIntent.AnalyzeBeats) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ed_2a_cut_to_beat_from_the)) },
                enabled = state.selectedClipOnBase && markers.isNotEmpty(),
                onClick = { open = false; onIntent(EditorIntent.CutToBeatFromSelected) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ed_2a_clear_detected_beats)) },
                enabled = beatCount > 0,
                onClick = { open = false; onIntent(EditorIntent.ClearBeatMarkers) },
            )
            DropdownMenuItem(
                text = { Text(if (state.snapToMarkers) stringResource(R.string.ed_2a_snap_to_markers_on) else stringResource(R.string.ed_2a_snap_to_markers_off)) },
                onClick = { open = false; onIntent(EditorIntent.ToggleMarkerSnap) },
            )
        }
    }
}

/**
 * The one place titles are added: a plain title first, then the animated text templates and the user's presets. Each lands at
 * the playhead with the text typed here (or its own sample text when the field is empty) and is selected for editing in the
 * inspector. Shown as the Titles tab of the media tray, which the toolbar's Titles button opens.
 */
@Composable
internal fun TextTemplateChooser(
    onApply: (templateId: String, text: String) -> Unit,
    onAddPlain: (text: String) -> Unit,
    modifier: Modifier = Modifier,
    /** Presets the user saved or imported, listed after the built-in templates. */
    userPresets: List<TextTemplate> = emptyList(),
    onApplyPreset: (TextTemplate, text: String) -> Unit = { _, _ -> },
) {
    var text by remember { mutableStateOf("") }
    val context = LocalContext.current
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text(stringResource(R.string.ed_2a_text_optional)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        PlainTitleRow { onAddPlain(text) }
        for (template in TextTemplates.all) {
            TemplateRow(template) { onApply(template.id, text.ifBlank { template.sampleText().resolve(context) }) }
        }
        if (userPresets.isNotEmpty()) {
            Text(stringResource(R.string.ed_2a_my_presets), style = MaterialTheme.typography.titleSmall)
            for (preset in userPresets) {
                TemplateRow(preset) { onApplyPreset(preset, text.ifBlank { preset.sampleText().resolve(context) }) }
            }
        }
    }
}

@Composable
private fun PlainTitleRow(onClick: () -> Unit) {
    val name = stringResource(R.string.tt_plain_title)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.ed_2a_add, name), onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.tt_plain_title_meta), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TemplateRow(template: TextTemplate, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.ed_2a_add, template.nameText().asString()), onClick = onClick)
            .padding(vertical = 8.dp),
    ) {
        Text(template.nameText().asString(), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(R.string.tt_row_meta, template.defaultSeconds.toInt(), template.sampleText().asString()),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
