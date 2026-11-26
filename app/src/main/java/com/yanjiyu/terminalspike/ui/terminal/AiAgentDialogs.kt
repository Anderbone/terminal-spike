package com.yanjiyu.terminalspike.ui.terminal

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.scale
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import com.yanjiyu.terminalspike.ui.connections.ConnectionsGlyph
import com.yanjiyu.terminalspike.ui.connections.ConnectionsGlyphIcon
import androidx.compose.ui.unit.dp
import com.yanjiyu.terminalspike.R
import com.yanjiyu.terminalspike.settings.AiAgent
import com.yanjiyu.terminalspike.settings.AiAgents
import com.yanjiyu.terminalspike.ui.theme.AppDialog
import com.yanjiyu.terminalspike.ui.theme.AppEditorDialog
import java.util.UUID
import kotlinx.coroutines.launch

@Composable
internal fun AiAgentPickerDialog(
    agents: AiAgents,
    onSave: suspend (AiAgents) -> Boolean,
    onEdit: () -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable(stateSaver = agentsSaver) { mutableStateOf(agents) }
    var selectedId by rememberSaveable { mutableStateOf(agents.defaultAgent?.id ?: agents.entries.firstOrNull()?.id) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dismiss = { if (!saving) onDismiss() }
    fun update(agent: AiAgent) {
        draft = draft.copy(entries = draft.entries.map { if (it.id == agent.id) agent else it })
        failed = false
    }
    // Drag-to-reorder: the dragged block follows the finger and swaps with a neighbour once it
    // passes that neighbour's midpoint.
    val blockHeights = remember { mutableStateMapOf<String, Int>() }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    fun dragBy(id: String, dy: Float) {
        dragOffset += dy
        val index = draft.entries.indexOfFirst { it.id == id }
        if (index < 0) return
        val below = draft.entries.getOrNull(index + 1)
        val above = draft.entries.getOrNull(index - 1)
        if (dragOffset > 0 && below != null) {
            val height = blockHeights[below.id] ?: return
            if (dragOffset > height / 2f) { draft = draft.moved(id, 1); dragOffset -= height; failed = false }
        } else if (dragOffset < 0 && above != null) {
            val height = blockHeights[above.id] ?: return
            if (-dragOffset > height / 2f) { draft = draft.moved(id, -1); dragOffset += height; failed = false }
        }
    }
    AppDialog(
        modifier = Modifier.testTag("ai_agent_picker"),
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.ai_agents_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (draft.entries.isEmpty()) Text(
                    stringResource(R.string.ai_agents_empty), Modifier.padding(vertical = 16.dp),
                )
                draft.entries.forEach { agent -> key(agent.id) {
                    val expanded = selectedId == agent.id
                    val dragging = draggingId == agent.id
                    Column(
                        Modifier.onSizeChanged { blockHeights[agent.id] = it.height }
                            .zIndex(if (dragging) 1f else 0f)
                            .graphicsLayer {
                                translationY = if (dragging) dragOffset else 0f
                                shadowElevation = if (dragging) 8.dp.toPx() else 0f
                            }
                            .background(
                                if (dragging) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
                                RoundedCornerShape(12.dp),
                            ),
                    ) {
                    Row(
                        Modifier.fillMaxWidth().testTag("ai_agent_run_${agent.id}")
                            .selectable(selected = expanded, enabled = !saving, role = Role.RadioButton) {
                                selectedId = agent.id; failed = false
                            }
                            .heightIn(min = 52.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = expanded, onClick = null, enabled = !saving)
                        AiProviderBadge(agent, Modifier.padding(start = 8.dp).alpha(if (agent.enabled) 1f else 0.4f), size = 28.dp)
                        Text(agent.name, Modifier.padding(start = 12.dp).weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (agent.enabled) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
                        val enableDescription = stringResource(R.string.ai_agents_enable, agent.name)
                        Switch(
                            checked = agent.enabled, enabled = !saving,
                            onCheckedChange = { update(agent.copy(enabled = it)) },
                            modifier = Modifier.scale(0.8f).testTag("ai_agent_picker_enabled_${agent.id}")
                                .semantics { contentDescription = enableDescription },
                        )
                        val reorderDescription = stringResource(R.string.ai_agents_reorder, agent.name)
                        val moveUp = stringResource(R.string.ai_agents_move_up)
                        val moveDown = stringResource(R.string.ai_agents_move_down)
                        Box(
                            Modifier.size(40.dp, 48.dp).testTag("ai_agent_reorder_${agent.id}")
                                .semantics {
                                    contentDescription = reorderDescription
                                    customActions = listOf(
                                        CustomAccessibilityAction(moveUp) { draft = draft.moved(agent.id, -1); true },
                                        CustomAccessibilityAction(moveDown) { draft = draft.moved(agent.id, 1); true },
                                    )
                                }
                                .pointerInput(agent.id, saving) {
                                    if (saving) return@pointerInput
                                    detectDragGestures(
                                        onDragStart = { draggingId = agent.id; dragOffset = 0f },
                                        onDragEnd = { draggingId = null; dragOffset = 0f },
                                        onDragCancel = { draggingId = null; dragOffset = 0f },
                                    ) { change, amount -> change.consume(); dragBy(agent.id, amount.y) }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            val handleColor = MaterialTheme.colorScheme.onSurfaceVariant
                            Canvas(Modifier.size(18.dp, 14.dp)) {
                                repeat(3) { i ->
                                    val y = size.height * (0.15f + i * 0.35f)
                                    drawLine(handleColor, Offset(0f, y), Offset(size.width, y),
                                        strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                                }
                            }
                        }
                    }
                    if (expanded) Column(
                        Modifier.padding(start = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (agent.cli != null) {
                            AiLaunchOption(
                                label = stringResource(R.string.ai_agents_model), value = agent.model,
                                options = agent.modelPresets, editable = true, enabled = !saving,
                                tag = "ai_agent_model",
                                onChange = { model ->
                                    val changed = agent.copy(model = model)
                                    update(changed.copy(effort = agent.effort.takeIf { it in changed.effortPresets }.orEmpty()))
                                },
                            )
                            if (agent.effortPresets.isNotEmpty()) AiLaunchOption(
                                label = stringResource(R.string.ai_agents_effort), value = agent.effort,
                                options = agent.effortPresets, editable = false, enabled = !saving,
                                tag = "ai_agent_effort", onChange = { update(agent.copy(effort = it)) },
                            )
                        } else Text(stringResource(R.string.ai_agents_custom_options),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Row(
                            Modifier.fillMaxWidth().toggleable(
                                value = draft.defaultId == agent.id, enabled = !saving, role = Role.Checkbox,
                            ) { checked ->
                                draft = draft.copy(defaultId = if (checked) agent.id else "")
                            }.testTag("ai_agent_picker_default"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = draft.defaultId == agent.id, onCheckedChange = null, enabled = !saving)
                            Text(stringResource(R.string.ai_agents_use_default), Modifier.padding(start = 8.dp))
                        }
                        Text(agent.launchCommand, Modifier.testTag("ai_agent_command_preview"),
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                } }
                Text(
                    stringResource(R.string.ai_agents_gestures), Modifier.padding(top = 12.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
                listOf(false to R.string.ai_agents_tap_shows_list, true to R.string.ai_agents_tap_runs_default)
                    .forEach { (tapRunsDefault, label) ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp)
                                .selectable(
                                    selected = draft.tapRunsDefault == tapRunsDefault,
                                    enabled = !saving, role = Role.RadioButton,
                                ) { draft = draft.copy(tapRunsDefault = tapRunsDefault); failed = false }
                                .testTag("ai_agent_gesture_${if (tapRunsDefault) "tap_default" else "tap_list"}"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = draft.tapRunsDefault == tapRunsDefault, onClick = null, enabled = !saving)
                            Text(stringResource(label), Modifier.padding(start = 12.dp),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                if (draft.defaultAgent == null) Text(
                    stringResource(R.string.ai_agents_gestures_no_default),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (failed) Text(stringResource(R.string.ai_agents_save_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onEdit) { Text(stringResource(R.string.ai_agents_edit)) }
        },
        confirmButton = {
            TextButton(enabled = !saving, onClick = dismiss) { Text(stringResource(R.string.ai_agents_close)) }
            TextButton(
                modifier = Modifier.testTag("ai_agent_picker_save"),
                enabled = !saving && draft.isValid(),
                onClick = {
                    saving = true
                    failed = false
                    scope.launch {
                        val success = onSave(draft)
                        saving = false
                        if (success) onDismiss() else failed = true
                    }
                },
            ) { Text(stringResource(R.string.ai_agents_save)) }
        },
    )
}

@Composable
private fun AiLaunchOption(
    label: String,
    value: String,
    options: List<String>,
    editable: Boolean,
    enabled: Boolean,
    tag: String,
    onChange: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val defaultLabel = stringResource(R.string.ai_agents_cli_default)
    Box(Modifier.fillMaxWidth()) {
        if (editable) OutlinedTextField(
            value = value, onValueChange = onChange,
            label = { Text(label) }, placeholder = { Text(defaultLabel) },
            singleLine = true, enabled = enabled,
            modifier = Modifier.fillMaxWidth().testTag(tag),
            trailingIcon = {
                IconButton(enabled = enabled, onClick = { open = true }, modifier = Modifier.testTag("${tag}_menu")) {
                    Text("▾", Modifier.semantics { contentDescription = label })
                }
            },
        ) else OutlinedButton(
            enabled = enabled, onClick = { open = true },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("${tag}_menu"),
        ) {
            Text(label, Modifier.weight(1f))
            Text("${value.ifEmpty { defaultLabel }}  ▾")
        }
        DropdownMenu(expanded = open && enabled, onDismissRequest = { open = false }) {
            (listOf("") + options + listOfNotNull(value.takeIf { it.isNotEmpty() })).distinct().forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.ifEmpty { defaultLabel }) },
                    modifier = Modifier.testTag("${tag}_option_${option.ifEmpty { "default" }}"),
                    onClick = { onChange(option); open = false },
                )
            }
        }
    }
}

private val agentsSaver = listSaver<AiAgents, String>(
    save = {
        listOf(it.defaultId, it.tapRunsDefault.toString()) +
            it.entries.flatMap { entry -> listOf(entry.id, entry.name, entry.command, entry.model, entry.effort, entry.enabled.toString()) }
    },
    restore = { values ->
        AiAgents(
            values.drop(2).chunked(6).map { AiAgent(it[0], it[1], it[2], it[3], it[4], it[5].toBooleanStrict()) },
            values[0],
            values[1].toBooleanStrict(),
        )
    },
)

/**
 * The AI key's quick list: choosing an entry runs it with its saved model and effort.
 *
 * A non-focusable popup rather than a dialog window: a dialog takes window focus, which
 * hides the keyboard, re-shows the system bars and resizes the terminal (forcing a full
 * remote redraw) on every tap of the AI key.
 */
@Composable
internal fun AiAgentRunListDialog(
    agents: AiAgents,
    onRun: (AiAgent) -> Unit,
    onConfigure: () -> Unit,
    onDismiss: () -> Unit,
) {
    Popup(
        popupPositionProvider = CenteredInVisibleWindow,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = false, dismissOnClickOutside = true),
    ) {
        Surface(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp).widthIn(max = 400.dp).fillMaxWidth()
                .testTag("ai_agent_run_list"),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            shadowElevation = 16.dp,
        ) {
            Column {
                Text(
                    stringResource(R.string.ai_agents_title),
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (agents.enabledEntries.isEmpty()) Text(
                        stringResource(R.string.ai_agents_empty), Modifier.padding(horizontal = 8.dp, vertical = 16.dp),
                    )
                    agents.enabledEntries.forEach { agent ->
                        val isDefault = agent.id == agents.defaultId
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 60.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    if (isDefault) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                                )
                                .testTag("ai_agent_quick_run_${agent.id}")
                                .clickable(role = Role.Button) { onRun(agent) }
                                .padding(horizontal = 10.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AiProviderBadge(agent)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Text(
                                    agent.name, style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    agent.launchCommand, fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isDefault) Text(
                                stringResource(R.string.ai_agents_default),
                                Modifier.padding(start = 8.dp).clip(RoundedCornerShape(50))
                                    .background(MaterialTheme.colorScheme.primary)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                ) {
                    TextButton(onClick = onConfigure, modifier = Modifier.testTag("ai_agent_run_list_configure")) {
                        Text(stringResource(R.string.ai_agents_configure))
                    }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.ai_agents_close)) }
                }
            }
        }
    }
}

/** Centres a popup in the window's visible frame, which already excludes the keyboard. */
private object CenteredInVisibleWindow : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset = IntOffset(
        ((windowSize.width - popupContentSize.width) / 2).coerceAtLeast(0),
        ((windowSize.height - popupContentSize.height) / 2).coerceAtLeast(0),
    )
}

@Composable
internal fun AiAgentEditorDialog(
    agents: AiAgents,
    onSave: suspend (AiAgents) -> Boolean,
    onDismiss: () -> Unit,
) {
    var draft by rememberSaveable(stateSaver = agentsSaver) { mutableStateOf(agents) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val dismiss = { if (!saving) onDismiss() }
    AppEditorDialog(
        modifier = Modifier.testTag("ai_agent_editor"),
        dense = true,
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.ai_agents_title)) },
        text = {
            Column {
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !saving) { draft = draft.copy(defaultId = "") },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = draft.defaultId.isEmpty(), enabled = !saving,
                        onClick = { draft = draft.copy(defaultId = "") },
                        modifier = Modifier.testTag("ai_agent_no_default"))
                    Text(stringResource(R.string.ai_agents_no_default), style = MaterialTheme.typography.bodyMedium)
                }
                draft.entries.forEach { agent ->
                    val editing = editingId == agent.id
                    Column(Modifier.testTag("ai_agent_edit_${agent.id}")) {
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val defaultDescription = "${stringResource(R.string.ai_agents_default)} ${agent.name}"
                            RadioButton(
                                selected = draft.defaultId == agent.id, enabled = !saving,
                                onClick = { draft = draft.copy(defaultId = if (draft.defaultId == agent.id) "" else agent.id) },
                                modifier = Modifier.testTag("ai_agent_default_${agent.id}")
                                    .semantics { contentDescription = defaultDescription },
                            )
                            Row(
                                Modifier.weight(1f).heightIn(min = 48.dp)
                                    .testTag("ai_agent_open_${agent.id}")
                                    .clickable(enabled = !saving) { editingId = if (editing) null else agent.id },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    agent.name.ifBlank { stringResource(R.string.ai_agents_name) },
                                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    agent.command, Modifier.widthIn(max = 110.dp),
                                    style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val enableDescription = stringResource(R.string.ai_agents_enable, agent.name)
                            Switch(
                                checked = agent.enabled, enabled = !saving,
                                onCheckedChange = { on ->
                                    draft = draft.copy(entries = draft.entries.map {
                                        if (it.id == agent.id) it.copy(enabled = on) else it
                                    })
                                },
                                modifier = Modifier.padding(start = 4.dp).scale(0.8f)
                                    .testTag("ai_agent_enabled_${agent.id}")
                                    .semantics { contentDescription = enableDescription },
                            )
                            val deleteDescription = stringResource(R.string.ai_agents_delete, agent.name)
                            IconButton(enabled = !saving, onClick = {
                                draft = draft.without(agent.id)
                                if (editing) editingId = null
                            }, modifier = Modifier.semantics { contentDescription = deleteDescription }) {
                                ConnectionsGlyphIcon(ConnectionsGlyph.DELETE, Modifier.size(18.dp), MaterialTheme.colorScheme.error)
                            }
                        }
                        AnimatedVisibility(
                            visible = editing,
                            enter = expandVertically(tween(160)) + fadeIn(tween(160)),
                            exit = shrinkVertically(tween(120)) + fadeOut(tween(120)),
                        ) {
                            Column(Modifier.padding(start = 12.dp, end = 4.dp, bottom = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = agent.name,
                                    onValueChange = { value ->
                                        draft = draft.copy(entries = draft.entries.map {
                                            if (it.id == agent.id) it.copy(name = value) else it
                                        })
                                    },
                                    label = { Text(stringResource(R.string.ai_agents_name)) },
                                    singleLine = true, enabled = !saving,
                                    modifier = Modifier.fillMaxWidth().testTag("ai_agent_name_${agent.id}"),
                                )
                                OutlinedTextField(
                                    value = agent.command,
                                    onValueChange = { value ->
                                        draft = draft.copy(entries = draft.entries.map {
                                            if (it.id == agent.id) it.copy(command = value, model = "", effort = "") else it
                                        })
                                    },
                                    label = { Text(stringResource(R.string.ai_agents_command)) },
                                    singleLine = true, enabled = !saving,
                                    modifier = Modifier.fillMaxWidth().testTag("ai_agent_command_${agent.id}"),
                                )
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    }
                }
                val addDescription = stringResource(R.string.ai_agents_add)
                IconButton(
                    enabled = !saving && draft.entries.size < AiAgents.MAX_ENTRIES,
                    onClick = {
                        val agent = AiAgent(UUID.randomUUID().toString(), "", "")
                        draft = draft.copy(entries = draft.entries + agent)
                        editingId = agent.id
                    },
                    modifier = Modifier.align(Alignment.End).testTag("ai_agent_add")
                        .semantics { contentDescription = addDescription },
                ) {
                    ConnectionsGlyphIcon(ConnectionsGlyph.ADD, Modifier.size(20.dp), MaterialTheme.colorScheme.primary)
                }
                if (!draft.isValid()) Text(stringResource(R.string.ai_agents_invalid),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (saveFailed) Text(stringResource(R.string.ai_agents_save_failed), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = dismiss) { Text(stringResource(R.string.ai_agents_cancel)) }
        },
        confirmButton = {
            TextButton(enabled = !saving && draft.isValid(), onClick = {
                saving = true
                saveFailed = false
                scope.launch {
                    val saved = onSave(draft)
                    saving = false
                    if (saved) onDismiss() else saveFailed = true
                }
            }) { Text(stringResource(R.string.ai_agents_save)) }
        },
    )
}
