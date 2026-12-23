package com.libreproject.feature.home

import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentVersion
import com.libreproject.core.model.KeptCopy
import com.libreproject.core.model.KeptCopyKind
import java.text.DateFormat
import java.util.Date

/** Tells that copies wait for a decision; shown only while there are any. */
@Composable
internal fun KeptCopiesNotice(count: Int, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(LibreSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            Icon(Icons.Outlined.Inventory2, contentDescription = null)
            Column {
                Text(stringResource(R.string.home_kept_notice_title, count), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(R.string.home_kept_notice_message), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun KeptCopiesSheet(
    copies: List<KeptCopy>,
    onOpen: (KeptCopy) -> Unit,
    onMoveToDevice: (KeptCopy) -> Unit,
    onDelete: (KeptCopy) -> Unit,
    onDismiss: () -> Unit,
) {
    var pendingDelete by remember { mutableStateOf<KeptCopy?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        SheetColumn(title = stringResource(R.string.home_kept_title)) {
            if (copies.isEmpty()) {
                SheetNote(stringResource(R.string.home_kept_empty))
            } else {
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    items(copies, key = { it.uri.raw }) { copy ->
                        ListItem(
                            leadingContent = copy.family?.let { { DocumentFamilyBadge(family = it) } },
                            headlineContent = { Text(copy.originalName, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            overlineContent = { Text(stringResource(copy.kind.labelRes)) },
                            supportingContent = { Text(savedAtAndSize(copy.savedAtEpochMillis, copy.sizeBytes)) },
                            trailingContent = {
                                OverflowMenu(stringResource(R.string.home_action_more, copy.originalName)) {
                                    Item(R.string.home_kept_move) { onMoveToDevice(copy) }
                                    Item(R.string.home_kept_delete) { pendingDelete = copy }
                                }
                            },
                            modifier = Modifier.clickable(enabled = copy.family != null) { onOpen(copy) },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    pendingDelete?.let { copy ->
        ConfirmDialog(
            title = stringResource(R.string.home_kept_delete_title),
            message = stringResource(R.string.home_kept_delete_message, copy.originalName),
            confirmLabel = stringResource(R.string.home_kept_delete),
            onConfirm = {
                pendingDelete = null
                onDelete(copy)
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DocumentHistorySheet(
    history: DocumentHistory,
    onOpenAsCopy: (DocumentVersion) -> Unit,
    onRestore: (DocumentVersion) -> Unit,
    onDismiss: () -> Unit,
) {
    var pendingRestore by remember { mutableStateOf<DocumentVersion?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        SheetColumn(title = stringResource(R.string.home_history_title, history.document.displayName)) {
            SheetNote(stringResource(R.string.home_history_subtitle))
            val versions = history.versions
            when {
                versions == null -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                versions.isEmpty() -> SheetNote(stringResource(R.string.home_history_empty))
                // A handful at most, but a landscape phone is lower than that.
                else -> LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                    items(versions, key = { it.savedAtEpochMillis }) { version ->
                        ListItem(
                            headlineContent = { Text(formatDateTime(version.savedAtEpochMillis)) },
                            supportingContent = {
                                Text(stringResource(R.string.home_kept_details, fileSize(version.sizeBytes), stringResource(R.string.home_history_open_copy)))
                            },
                            trailingContent = {
                                TextButton(onClick = { pendingRestore = version }) {
                                    Text(stringResource(R.string.home_history_restore))
                                }
                            },
                            modifier = Modifier.clickable { onOpenAsCopy(version) },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
    pendingRestore?.let { version ->
        ConfirmDialog(
            title = stringResource(R.string.home_history_restore_title),
            message = stringResource(R.string.home_history_restore_message, formatDateTime(version.savedAtEpochMillis)),
            confirmLabel = stringResource(R.string.home_history_restore),
            onConfirm = {
                pendingRestore = null
                onRestore(version)
            },
            onDismiss = { pendingRestore = null },
        )
    }
}

/** A "more" button with the menu [items] make. */
@Composable
internal fun OverflowMenu(contentDescription: String, items: @Composable OverflowMenuScope.() -> Unit) {
    var isOpen by remember { mutableStateOf(false) }
    val scope = remember { OverflowMenuScope(close = { isOpen = false }) }
    Box {
        IconButton(onClick = { isOpen = true }) {
            Icon(
                Icons.Outlined.MoreVert,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = scope.close) { scope.items() }
    }
}

internal class OverflowMenuScope(val close: () -> Unit) {
    /** Closes the menu, then runs [onClick]. */
    @Composable
    fun Item(@StringRes labelRes: Int, onClick: () -> Unit) {
        DropdownMenuItem(
            text = { Text(stringResource(labelRes)) },
            onClick = {
                close()
                onClick()
            },
        )
    }
}

@Composable
private fun SheetColumn(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LibreSpacing.md)
            .padding(bottom = LibreSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        content()
    }
}

@Composable
private fun SheetNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.home_new_doc_cancel)) } },
    )
}

@Composable
private fun savedAtAndSize(epochMillis: Long, sizeBytes: Long): String =
    stringResource(R.string.home_kept_details, formatDateTime(epochMillis), fileSize(sizeBytes))

/** A file size in the unit that suits it, as Android's own screens write it. */
@Composable
internal fun fileSize(sizeBytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, sizeBytes)

private fun formatDateTime(epochMillis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMillis))

private val KeptCopyKind.labelRes: Int
    get() = when (this) {
        KeptCopyKind.CONFLICT -> R.string.home_kept_kind_conflict
        KeptCopyKind.RECOVERY -> R.string.home_kept_kind_recovery
        KeptCopyKind.PREVIOUS_ORIGINAL -> R.string.home_kept_kind_previous
        KeptCopyKind.OLDER_VERSION -> R.string.home_kept_kind_version
        KeptCopyKind.DAMAGED_DRAFT -> R.string.home_kept_kind_damaged
    }

@Preview(showBackground = true)
@Composable
private fun KeptCopiesNoticePreview() {
    LibreTheme { KeptCopiesNotice(count = 2, onClick = {}) }
}
