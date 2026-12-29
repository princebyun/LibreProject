package com.libreproject.feature.editorshell

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.libreproject.core.model.SyncBadgeState

/**
 * The same bar on every width for saving, exporting, sharing, printing, signing and whatever long step
 * the engine reports. It lies over the top edge of the page: taking its own room, it would move the
 * page each time it comes and goes.
 */
@Composable
internal fun EditorProgressBar(uiState: EditorUiState, modifier: Modifier = Modifier) {
    val labelRes = progressLabel(uiState) ?: return
    val label = stringResource(labelRes)
    val barModifier = modifier.fillMaxWidth().semantics { contentDescription = label }
    val percent = uiState.engineProgress?.percent
    if (percent != null && percent > 0) {
        LinearProgressIndicator(progress = { percent / 100f }, modifier = barModifier)
    } else {
        LinearProgressIndicator(modifier = barModifier)
    }
}

/** What goes on right now, `null` for nothing. */
internal fun progressLabel(uiState: EditorUiState): Int? = when {
    uiState.isPrinting -> R.string.editor_progress_printing
    uiState.isSigning -> R.string.editor_progress_signing
    uiState.isExporting -> R.string.editor_progress_exporting
    uiState.syncStatus == SyncBadgeState.SYNCING -> R.string.editor_sync_syncing
    uiState.engineProgress != null ->
        if (uiState.session == null) R.string.editor_loading_document else R.string.editor_progress_engine
    else -> null
}

/** One call has kept the engine busy for long: every window waits for it, saving included. */
@Composable
internal fun EngineStalledDialog(onKeepWaiting: () -> Unit, onRestartApp: () -> Unit) {
    AlertDialog(
        onDismissRequest = onKeepWaiting,
        title = { Text(stringResource(R.string.editor_engine_stalled_title)) },
        text = { Text(stringResource(R.string.editor_engine_stalled_message)) },
        confirmButton = { Button(onClick = onKeepWaiting) { Text(stringResource(R.string.editor_engine_stalled_wait)) } },
        dismissButton = {
            TextButton(onClick = onRestartApp) { Text(stringResource(R.string.editor_engine_stalled_restart)) }
        },
    )
}
