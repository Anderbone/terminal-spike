package com.yanjiyu.terminalspike.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.provider.DocumentsContract
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.yanjiyu.terminalspike.R
import com.yanjiyu.terminalspike.TerminalSpikeApplication

@Composable
internal fun PhoneFolderSettings() {
    val app = LocalContext.current.applicationContext as TerminalSpikeApplication
    val files = app.container.phoneFiles
    var folders by remember { mutableStateOf(files.folders()) }
    var failed by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            failed = runCatching { files.grant(uri) }.isFailure
            folders = files.folders()
        }
    }
    if (Build.VERSION.SDK_INT >= 30) {
        var granted by remember { mutableStateOf(Environment.isExternalStorageManager()) }
        LifecycleResumeEffect(Unit) {
            granted = Environment.isExternalStorageManager()
            onPauseOrDispose { }
        }
        val context = LocalContext.current

        ArchAction(onClick = {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.fromParts("package", context.packageName, null))
            try {
                context.startActivity(intent)
            } catch (_: android.content.ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }) { androidx.compose.foundation.layout.Column {
            Text(stringResource(R.string.arch_all_files_button))
            Text(stringResource(if (granted) R.string.arch_all_files_enabled else R.string.arch_all_files_detail),
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        } }
    }

    ArchAction(onClick = { picker.launch(null) }) {
        androidx.compose.foundation.layout.Column {
            Text(stringResource(R.string.arch_folder_add))
            Text(stringResource(R.string.arch_folder_detail),
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        }
    }
    for (folder in folders) {
        TextButton(onClick = {
            failed = runCatching { files.revoke(folder) }.isFailure
            folders = files.folders()
        }) { Text(stringResource(R.string.arch_folder_remove, DocumentsContract.getTreeDocumentId(folder))) }
    }
    if (failed) Text(stringResource(R.string.arch_folder_error))
}
