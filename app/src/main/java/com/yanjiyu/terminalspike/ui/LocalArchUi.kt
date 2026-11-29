package com.yanjiyu.terminalspike.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import com.yanjiyu.terminalspike.ui.settings.SectionLabel
import com.yanjiyu.terminalspike.ui.settings.SectionDivider
import android.text.format.Formatter
import android.os.SystemClock
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import com.yanjiyu.terminalspike.ui.theme.AppDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yanjiyu.terminalspike.R
import com.yanjiyu.terminalspike.TerminalSpikeApplication
import com.yanjiyu.terminalspike.localarch.ArchEnvironmentState
import com.yanjiyu.terminalspike.localarch.ArchInstallPhase
import com.yanjiyu.terminalspike.localarch.ArchRootfsManifest
import kotlinx.coroutines.launch

@Composable
internal fun LocalArchInstallDialog(state: ArchEnvironmentState, onInstall: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("local-arch-install"),
        title = { Text(stringResource(R.string.local_arch_title)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            LocalArchStatus(state)
        } },
        confirmButton = {
            if (!state.busy && state.supported && state.checked && (!state.installed || !state.starterToolsInstalled)) Button(onClick = onInstall) {
                Text(stringResource(if (state.error == null) R.string.local_arch_install else R.string.local_arch_retry))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
internal fun ArchAction(onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier,
    content: @Composable () -> Unit) {
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.material3.LocalContentColor provides if (enabled) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
    ) {
        Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { content() }
    }
}

@Composable
internal fun LocalArchSettings() {
    val context = LocalContext.current
    val repository = remember(context) { (context.applicationContext as TerminalSpikeApplication).container.localSessionRepository }
    val agentControl = remember(context) { (context.applicationContext as TerminalSpikeApplication).container.localAgentControl }
    val agentAccess by agentControl.enabled.collectAsStateWithLifecycle()
    val connectionVisible by rememberLocalArchConnectionVisible()
    val state by repository.environment.state.collectAsStateWithLifecycle()
    val runtime by repository.runtime.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var destructive by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmation by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(repository) { repository.environment.refresh() }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionLabel(R.string.local_arch_title)
        LocalArchStatus(state, compact = true)
        Row(
            Modifier.fillMaxWidth().testTag("local-arch-show-connection").toggleable(
                value = connectionVisible, role = Role.Switch,
                onValueChange = { setLocalArchConnectionVisible(context, it) },
            ),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(stringResource(R.string.local_arch_show_connection), modifier = Modifier.weight(1f))
            Switch(checked = connectionVisible, onCheckedChange = null)
        }
        runtime.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        if (state.installed) {
            SectionDivider()
            SectionLabel(R.string.arch_access_section)
            PhoneFolderSettings()
            Row(
                Modifier.fillMaxWidth().testTag("local-agent-access").toggleable(
                    value = agentAccess, role = Role.Switch, onValueChange = agentControl::setEnabled,
                ),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.local_agent_access_title), modifier = Modifier.weight(1f))
                Switch(
                    checked = agentAccess,
                    onCheckedChange = null,
                )
            }
            Text(stringResource(R.string.local_agent_access_detail), style = MaterialTheme.typography.bodySmall)
            SectionDivider()
            SectionLabel(R.string.arch_accounts_section)
            LocalArchAccounts()
        }
        SectionDivider()
        SectionLabel(R.string.arch_environment_section)
        if (!state.installed && state.supported) {
            ArchAction(onClick = { repository.installOrReset() }, enabled = state.checked && !state.busy && !runtime.installationActive && !runtime.loginActive) {
                Text(stringResource(R.string.local_arch_install))
            }
        }
        if (state.installed) {
            ArchAction(onClick = { repository.installOrReset() }, enabled = !state.busy && !runtime.installationActive && !runtime.loginActive) {
                Text(stringResource(R.string.local_arch_install_tools))
            }
        }
        ArchAction(onClick = { scope.launch { repository.environment.refresh() } }, enabled = !state.busy) {
            Text(stringResource(R.string.local_arch_refresh))
        }
        ArchAction(onClick = { confirmation = ""; destructive = "reset" }, enabled = state.checked && !state.busy && !runtime.installationActive && !runtime.loginActive) {
            Text(stringResource(R.string.local_arch_reset))
        }
        if (state.installed) ArchAction(onClick = { confirmation = ""; destructive = "reinstall" },
            enabled = !state.busy && !runtime.installationActive && !runtime.loginActive && state.supported) {
            Text(stringResource(R.string.local_arch_reinstall))
        }
    }
    destructive?.let { action ->
        AppDialog(
            onDismissRequest = { destructive = null },
            title = { Text(stringResource(if (action == "reset") R.string.local_arch_reset else R.string.local_arch_reinstall)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.local_arch_delete_warning))
                OutlinedTextField(value = confirmation, onValueChange = { confirmation = it }, singleLine = true,
                    label = { Text(stringResource(R.string.local_arch_confirmation)) })
            } },
            confirmButton = { Button(enabled = confirmation == "DELETE ARCH", onClick = {
                destructive = null
                confirmation = ""
                repository.installOrReset(reinstall = action == "reinstall", reset = action == "reset")
            }) { Text(stringResource(if (action == "reset") R.string.local_arch_reset else R.string.local_arch_reinstall)) } },
            dismissButton = { TextButton(onClick = { destructive = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun LocalArchStatus(state: ArchEnvironmentState, compact: Boolean = false) {
    var details by rememberSaveable { mutableStateOf(false) }
    Text(stringResource(when {
        !state.supported -> R.string.local_arch_unsupported
        !state.checked && !state.busy -> R.string.local_arch_checking
        state.installed -> R.string.local_arch_installed
        else -> R.string.local_arch_not_installed
    }))
    if (compact && state.installed) TextButton(onClick = { details = true }) { Text(stringResource(R.string.local_arch_details)) }
    if (details) {
        AppDialog(
            onDismissRequest = { details = false },
            title = { Text(stringResource(R.string.local_arch_details)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { ArchMetadata(state) } },
            confirmButton = { TextButton(onClick = { details = false }) { Text(stringResource(R.string.close)) } },
        )
    } else if (!compact) ArchMetadata(state)
    if (!state.installed) Text(stringResource(R.string.local_arch_download_detail))
    if (state.busy) {
        Text(stringResource(when (state.phase) {
            ArchInstallPhase.DOWNLOADING -> R.string.local_arch_downloading
            ArchInstallPhase.EXTRACTING -> R.string.local_arch_extracting
            ArchInstallPhase.VALIDATING -> R.string.local_arch_validating
            ArchInstallPhase.INSTALLING_TOOLS -> R.string.local_arch_installing_tools
            ArchInstallPhase.REMOVING -> R.string.local_arch_removing
            else -> R.string.local_arch_checking
        }))
        LocalArchProgressIndicator(state)
    }
    state.error?.let { SelectionContainer { Text(it, color = MaterialTheme.colorScheme.error) } }
}

@Composable
private fun ArchMetadata(state: ArchEnvironmentState) {
    val context = LocalContext.current
    state.version?.let { Text(stringResource(R.string.local_arch_version, it)) }
    state.storageBytes?.let { Text(stringResource(R.string.local_arch_storage, Formatter.formatFileSize(context, it))) }
    state.toolsVersions?.let { versions ->
        Text(stringResource(R.string.local_arch_installed_versions), style = MaterialTheme.typography.titleSmall)
        SelectionContainer { Text(versions, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun LocalArchProgressIndicator(state: ArchEnvironmentState) {
    val context = LocalContext.current
    val latestBytes by rememberUpdatedState(state.downloadedBytes)
    var bytesPerSecond by remember(state.phase) { mutableStateOf<Long?>(null) }
    var elapsedSeconds by remember(state.phase) { mutableStateOf(0L) }
    LaunchedEffect(state.phase) {
        val started = SystemClock.elapsedRealtime()
        // Allow the downloader to report its resume offset before sampling throughput.
        delay(1000)
        var previousBytes = latestBytes
        var previousTime = SystemClock.elapsedRealtime()
        while (true) {
            delay(1000)
            val now = SystemClock.elapsedRealtime()
            val received = latestBytes
            bytesPerSecond = ((received - previousBytes).coerceAtLeast(0) * 1000 / (now - previousTime).coerceAtLeast(1))
            elapsedSeconds = (now - started) / 1000
            previousBytes = received
            previousTime = now
        }
    }
    if (state.phase == ArchInstallPhase.DOWNLOADING) {
        val fraction = (state.downloadedBytes.toDouble() / ArchRootfsManifest.DOWNLOAD_BYTES).coerceIn(0.0, 1.0)
        Text(
            stringResource(R.string.local_arch_download_progress,
                (fraction * 100).toInt(),
                Formatter.formatFileSize(context, state.downloadedBytes),
                Formatter.formatFileSize(context, ArchRootfsManifest.DOWNLOAD_BYTES)),
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            bytesPerSecond?.let { stringResource(R.string.local_arch_download_speed, Formatter.formatFileSize(context, it)) }
                ?: stringResource(R.string.local_arch_measuring_speed),
            style = MaterialTheme.typography.bodySmall,
        )
        LinearProgressIndicator(progress = { fraction.toFloat() }, modifier = Modifier.fillMaxWidth())
    } else {
        Text(stringResource(R.string.local_arch_stage_elapsed, elapsedSeconds), style = MaterialTheme.typography.bodySmall)
        if (state.phase == ArchInstallPhase.INSTALLING_TOOLS) state.installDetail?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 3)
        }
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

/** Application chrome only; installing never owns a modal window or terminal state. */
@Composable
internal fun LocalArchProgressStrip(state: ArchEnvironmentState, running: Boolean, error: String?, onOpen: () -> Unit,
    onDetails: () -> Unit, onDismiss: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().testTag("local-arch-progress")) {
        Column(Modifier.statusBarsPadding().displayCutoutPadding().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(when {
                    running && state.phase == ArchInstallPhase.INSTALLING_TOOLS -> R.string.local_arch_installing_tools
                    running && state.phase == ArchInstallPhase.DOWNLOADING -> R.string.local_arch_downloading
                    running && state.phase == ArchInstallPhase.EXTRACTING -> R.string.local_arch_extracting
                    running && state.phase == ArchInstallPhase.VALIDATING -> R.string.local_arch_validating
                    running -> R.string.local_arch_background
                    error != null -> R.string.local_arch_operation_failed
                    state.installed -> R.string.local_arch_ready
                    else -> R.string.local_arch_not_installed
                }), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                if (!running && error == null && state.installed) {
                    TextButton(onClick = onOpen) { Text(stringResource(R.string.local_arch_open)) }
                } else {
                    TextButton(onClick = onDetails) { Text(stringResource(R.string.local_arch_details)) }
                }
                if (!running) TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
            }
            if (running) {
                LocalArchProgressIndicator(state)
            }
        }
    }
}
