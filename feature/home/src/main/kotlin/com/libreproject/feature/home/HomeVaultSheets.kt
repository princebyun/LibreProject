package com.libreproject.feature.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.data.WebDavDocumentSyncItem
import com.libreproject.core.data.WebDavLinkedDocument
import com.libreproject.core.data.WebDavSyncPreview
import com.libreproject.core.data.WebDavSyncResult
import com.libreproject.core.data.WebDavTransferDirection
import com.libreproject.core.data.WebDavUploadStatus
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibrePasswordField
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CustomFontEntry
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentTemplateItem
import com.libreproject.core.model.WebDavAccount
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TemplatesGallerySheet(
    templates: List<DocumentTemplateItem>,
    onCreateFromTemplate: (DocumentTemplateItem) -> Unit,
    onRequestImportTemplate: () -> Unit,
    onDeleteTemplate: (String) -> Unit,
    onDismiss: () -> Unit,
    pendingRemovals: Set<String> = emptySet(),
    onUndoRemoval: (String) -> Unit = {},
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.md)
                .padding(bottom = LibreSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.home_templates_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(onClick = onRequestImportTemplate) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                    Text(
                        text = stringResource(R.string.home_templates_import),
                        modifier = Modifier.padding(start = LibreSpacing.xxs),
                    )
                }
            }
            HorizontalDivider()
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
            ) {
                items(templates, key = { it.id }) { tpl ->
                    if (tpl.id in pendingRemovals) {
                        PendingRemovalRow(name = tpl.displayName, onUndo = { onUndoRemoval(tpl.id) })
                        return@items
                    }
                    ListItem(
                        leadingContent = { DocumentFamilyBadge(family = tpl.family) },
                        headlineContent = { Text(tpl.displayName) },
                        supportingContent = {
                            val tag = if (tpl.isBuiltIn) {
                                "${tpl.extension.uppercase()} · ${stringResource(R.string.home_templates_builtin_badge)}"
                            } else {
                                tpl.extension.uppercase()
                            }
                            Text(tag)
                        },
                        trailingContent = if (!tpl.isBuiltIn) {
                            {
                                IconButton(onClick = { onDeleteTemplate(tpl.id) }) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = stringResource(R.string.home_templates_delete, tpl.displayName),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        modifier = Modifier.clickable {
                            onDismiss()
                            onCreateFromTemplate(tpl)
                        },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

/** Stands for a template or font that is deleted once the sheet is closed. */
@Composable
private fun PendingRemovalRow(name: String, onUndo: () -> Unit) {
    ListItem(
        headlineContent = { Text(text = name, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        supportingContent = { Text(stringResource(R.string.home_vault_pending_removal)) },
        trailingContent = { TextButton(onClick = onUndo) { Text(stringResource(R.string.home_undo)) } },
    )
    HorizontalDivider()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomFontVaultSheet(
    fonts: List<CustomFontEntry>,
    onRequestImportFont: () -> Unit,
    onRemoveFont: (String) -> Unit,
    onDismiss: () -> Unit,
    pendingRemovals: Set<String> = emptySet(),
    onUndoRemoval: (String) -> Unit = {},
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.md)
                .padding(bottom = LibreSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.home_fonts_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                FilledTonalButton(onClick = onRequestImportFont) {
                    Icon(Icons.Outlined.Add, contentDescription = null)
                    Text(
                        text = stringResource(R.string.home_fonts_import),
                        modifier = Modifier.padding(start = LibreSpacing.xxs),
                    )
                }
            }
            Text(
                text = stringResource(R.string.home_fonts_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HorizontalDivider()
            if (fonts.isEmpty()) {
                Text(
                    text = stringResource(R.string.home_fonts_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                ) {
                    items(fonts, key = { it.id }) { font ->
                        if (font.id in pendingRemovals) {
                            PendingRemovalRow(name = font.familyName, onUndo = { onUndoRemoval(font.id) })
                            return@items
                        }
                        ListItem(
                            headlineContent = { Text(font.familyName) },
                            supportingContent = {
                                Text("${font.fileName} · ${fileSize(font.sizeBytes)}")
                            },
                            trailingContent = {
                                IconButton(onClick = { onRemoveFont(font.id) }) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = stringResource(R.string.home_fonts_delete, font.familyName),
                                    )
                                }
                            },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebDavAccountsSheet(
    accounts: List<WebDavAccount>,
    accountsWithSecret: Set<String>,
    uploads: Map<String, WebDavUploadStatus>,
    onAddAccount: (displayName: String, serverUrl: String, username: String, remoteRoot: String, secret: String) -> Unit,
    onSetSecret: (accountId: String, secret: String) -> Unit,
    onRemoveAccount: (String) -> Unit,
    onScheduleSync: (WebDavAccount) -> Unit,
    onBrowse: (WebDavAccount) -> Unit,
    onDismiss: () -> Unit,
    documentStatuses: Map<String, List<WebDavDocumentSyncItem>> = emptyMap(),
    linkedDocuments: Map<String, List<WebDavLinkedDocument>> = emptyMap(),
    onCancelSync: (accountId: String, remoteUrl: String) -> Unit = { _, _ -> },
    onUnlinkDocument: (accountId: String, remoteUrl: String) -> Unit = { _, _ -> },
) {
    var displayName by remember { mutableStateOf("") }
    var serverUrl by remember { mutableStateOf("https://") }
    var username by remember { mutableStateOf("") }
    var remoteRoot by remember { mutableStateOf("/Documents") }
    var secret by remember { mutableStateOf("") }
    var secretTarget by remember { mutableStateOf<WebDavAccount?>(null) }
    var removalTarget by remember { mutableStateOf<WebDavAccount?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        // One list for the form and the accounts: with the keyboard up the form alone fills a phone.
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(start = LibreSpacing.md, end = LibreSpacing.md, bottom = LibreSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm)) {
                    Text(
                        text = stringResource(R.string.home_cloud_title),
                        style = MaterialTheme.typography.titleMedium,
                    )

                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(LibreSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                        ) {
                            OutlinedTextField(
                                value = displayName,
                                onValueChange = { displayName = it },
                                placeholder = { Text(stringResource(R.string.home_cloud_name_hint)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = serverUrl,
                                onValueChange = { serverUrl = it },
                                placeholder = { Text(stringResource(R.string.home_cloud_url_hint)) },
                                supportingText = { Text(stringResource(R.string.home_cloud_url_https_only)) },
                                isError = serverUrl.isNotBlank() && !"https://".startsWith(serverUrl.trim()) && !isWebDavServerUrl(serverUrl),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                            ) {
                                OutlinedTextField(
                                    value = username,
                                    onValueChange = { username = it },
                                    placeholder = { Text(stringResource(R.string.home_cloud_user_hint)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = remoteRoot,
                                    onValueChange = { remoteRoot = it },
                                    placeholder = { Text(stringResource(R.string.home_cloud_root_hint)) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            SecretField(value = secret, onValueChange = { secret = it })
                            Button(
                                onClick = {
                                    onAddAccount(displayName.trim(), serverUrl.trim(), username.trim(), remoteRoot.trim(), secret)
                                    displayName = ""
                                    serverUrl = "https://"
                                    username = ""
                                    secret = ""
                                },
                                enabled = displayName.isNotBlank() && isWebDavServerUrl(serverUrl),
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(stringResource(R.string.home_cloud_add_account)) }
                            Text(
                                text = stringResource(R.string.home_cloud_notify_rationale),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    HorizontalDivider()
                }
            }

            if (accounts.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.home_cloud_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(accounts, key = { it.id }) { account ->
                    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                        ListItem(
                            headlineContent = { Text(account.displayName) },
                            supportingContent = {
                                Column {
                                    Text("${account.serverBaseUrl}${account.remoteRootPath}")
                                    Text(
                                        text = stringResource(
                                            if (account.id in accountsWithSecret) {
                                                R.string.home_cloud_secret_saved
                                            } else {
                                                R.string.home_cloud_secret_missing
                                            },
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (account.id in accountsWithSecret) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                    UploadStatusText(account, uploads[account.id])
                                }
                            },
                            trailingContent = {
                                Row {
                                    IconButton(onClick = { secretTarget = account }) {
                                        Icon(
                                            Icons.Outlined.Key,
                                            contentDescription = stringResource(R.string.home_cloud_set_secret),
                                        )
                                    }
                                    IconButton(onClick = { onScheduleSync(account) }) {
                                        Icon(
                                            Icons.Outlined.CloudSync,
                                            contentDescription = stringResource(R.string.home_cloud_sync_now),
                                        )
                                    }
                                    IconButton(onClick = { removalTarget = account }) {
                                        Icon(
                                            Icons.Outlined.DeleteOutline,
                                            contentDescription = stringResource(R.string.home_cloud_remove_account),
                                        )
                                    }
                                }
                            },
                        )
                        FilledTonalButton(
                            onClick = { onBrowse(account) },
                            modifier = Modifier.padding(start = LibreSpacing.md, bottom = LibreSpacing.sm),
                        ) { Text(stringResource(R.string.home_cloud_browse)) }
                        val docs = linkedDocuments[account.id].orEmpty()
                        val docStatusByUrl = documentStatuses[account.id].orEmpty().associateBy { it.remoteUrl }
                        if (docs.isNotEmpty() || docStatusByUrl.isNotEmpty()) {
                            HorizontalDivider()
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.home_cloud_linked_docs_title, maxOf(docs.size, docStatusByUrl.size)),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                val mergedRows = linkedMapOf<String, Pair<String, WebDavUploadStatus?>>()
                                docs.forEach { d -> mergedRows[d.remoteUrl] = d.displayName to docStatusByUrl[d.remoteUrl]?.status }
                                docStatusByUrl.forEach { (url, item) ->
                                    mergedRows.putIfAbsent(url, item.documentName to item.status)
                                }
                                mergedRows.forEach { (remoteUrl, pair) ->
                                    val (docName, docStatus) = pair
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(text = docName, style = MaterialTheme.typography.bodySmall)
                                            docStatus?.let { st ->
                                                Text(
                                                    text = when (st) {
                                                        WebDavUploadStatus.Pending -> stringResource(R.string.home_cloud_doc_status_pending)
                                                        is WebDavUploadStatus.Running -> runningTransferLabel(st)
                                                        is WebDavUploadStatus.Failed -> stringResource(R.string.home_cloud_doc_status_failed)
                                                        is WebDavUploadStatus.Done -> if (st.result == WebDavSyncResult.CONFLICT_COPY) {
                                                            stringResource(R.string.home_cloud_doc_status_conflict)
                                                        } else {
                                                            stringResource(R.string.home_cloud_doc_status_done)
                                                        }
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = if (st is WebDavUploadStatus.Failed) {
                                                        MaterialTheme.colorScheme.error
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                )
                                                if (st is WebDavUploadStatus.Running) {
                                                    val pct = st.progressPercent
                                                    if (pct != null) {
                                                        LinearProgressIndicator(
                                                            progress = { pct / 100f },
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(top = 2.dp, end = LibreSpacing.xs),
                                                        )
                                                    } else {
                                                        LinearProgressIndicator(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .padding(top = 2.dp, end = LibreSpacing.xs),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (docStatus?.isActive == true) {
                                            IconButton(onClick = { onCancelSync(account.id, remoteUrl) }) {
                                                Icon(
                                                    Icons.Outlined.Cancel,
                                                    contentDescription = stringResource(R.string.home_cloud_cancel_sync),
                                                )
                                            }
                                        }
                                        IconButton(onClick = { onUnlinkDocument(account.id, remoteUrl) }) {
                                            Icon(
                                                Icons.Outlined.LinkOff,
                                                contentDescription = stringResource(R.string.home_cloud_unlink_doc),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    removalTarget?.let { target ->
        ConfirmDialog(
            title = stringResource(R.string.home_cloud_remove_title),
            message = stringResource(
                R.string.home_cloud_remove_message,
                target.displayName,
                linkedDocuments[target.id].orEmpty().size,
            ),
            confirmLabel = stringResource(R.string.home_cloud_remove_account),
            onConfirm = {
                removalTarget = null
                onRemoveAccount(target.id)
            },
            onDismiss = { removalTarget = null },
        )
    }

    secretTarget?.let { target ->
        var newSecret by remember(target.id) { mutableStateOf("") }
        LibreFormDialog(
            title = stringResource(R.string.home_cloud_secret_dialog_title, target.displayName),
            confirmLabel = stringResource(R.string.home_cloud_secret_save),
            dismissLabel = stringResource(R.string.home_cloud_secret_cancel),
            // Prevent blank submit from accidentally deleting an existing stored password (#49).
            confirmEnabled = newSecret.isNotBlank(),
            onConfirm = {
                onSetSecret(target.id, newSecret)
                secretTarget = null
            },
            onDismiss = { secretTarget = null },
        ) {
            SecretField(value = newSecret, onValueChange = { newSecret = it })
        }
    }
}

@Composable
internal fun WebDavConfirmNewUploadDialog(
    account: WebDavAccount,
    preview: WebDavSyncPreview,
    onUploadWithNew: () -> Unit,
    onUploadLinkedOnly: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_cloud_confirm_new_upload_title)) },
        text = {
            Text(
                stringResource(
                    R.string.home_cloud_confirm_new_upload_message,
                    preview.unlinkedRecentName.orEmpty(),
                    account.displayName,
                ),
            )
        },
        confirmButton = {
            Button(onClick = onUploadWithNew) {
                Text(stringResource(R.string.home_cloud_confirm_upload_with_new))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                if (preview.linkedCount > 0) {
                    TextButton(onClick = onUploadLinkedOnly) {
                        Text(stringResource(R.string.home_cloud_confirm_upload_linked_only))
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.home_cloud_secret_cancel))
                }
            }
        },
    )
}

/** How the last sync with [account] went; its last success when the system no longer knows. */
@Composable
private fun UploadStatusText(account: WebDavAccount, status: WebDavUploadStatus?) {
    fun time(epochMillis: Long) =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMillis))

    val text = when (status) {
        WebDavUploadStatus.Pending -> stringResource(R.string.home_cloud_upload_pending)
        is WebDavUploadStatus.Running -> withDocumentName(status.documentName, runningTransferLabel(status))
        is WebDavUploadStatus.Failed -> stringResource(
            R.string.home_cloud_upload_failed,
            withDocumentName(status.documentName, webDavFailureText(status.failure, status.httpStatus)),
        )
        is WebDavUploadStatus.Done, null -> {
            val done = status as? WebDavUploadStatus.Done
            val at = listOfNotNull(done?.finishedAtMillis, account.lastSyncEpochMillis).maxOrNull() ?: return
            when (done?.result) {
                WebDavSyncResult.CONFLICT_COPY -> withDocumentName(
                    done.documentName,
                    stringResource(R.string.home_cloud_upload_conflict, time(done.finishedAtMillis)),
                )
                WebDavSyncResult.DOCUMENT_OPEN ->
                    withDocumentName(done.documentName, stringResource(R.string.home_cloud_sync_document_open))
                WebDavSyncResult.REMOTE_MISSING ->
                    withDocumentName(done.documentName, stringResource(R.string.home_cloud_sync_remote_missing))
                else -> stringResource(R.string.home_cloud_last_sync, time(at))
            }
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = if (status is WebDavUploadStatus.Failed) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    )
}

private fun withDocumentName(name: String?, text: String) = if (name == null) text else "$name — $text"

@Composable
private fun runningTransferLabel(status: WebDavUploadStatus.Running): String {
    val pct = status.progressPercent
    return when {
        status.direction == WebDavTransferDirection.UPLOAD && pct != null ->
            stringResource(R.string.home_cloud_doc_status_uploading_percent, pct)
        status.direction == WebDavTransferDirection.DOWNLOAD && pct != null ->
            stringResource(R.string.home_cloud_doc_status_downloading_percent, pct)
        status.direction == WebDavTransferDirection.UPLOAD ->
            stringResource(R.string.home_cloud_doc_status_uploading)
        status.direction == WebDavTransferDirection.DOWNLOAD ->
            stringResource(R.string.home_cloud_doc_status_downloading)
        else -> stringResource(R.string.home_cloud_doc_status_running)
    }
}

/** Password / app-token input: masked, password keyboard, visibility toggle, never autocorrected. */
@Composable
private fun SecretField(value: String, onValueChange: (String) -> Unit) {
    LibrePasswordField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(stringResource(R.string.home_cloud_secret_hint)) },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Preview(showBackground = true)
@Composable
private fun VaultModelsPreview() {
    LibreTheme {
        Column(modifier = Modifier.padding(LibreSpacing.md)) {
            val tpl = DocumentTemplateItem("t1", "Business Report", DocumentFamily.WRITER, "ott", "/tmp/r.ott", true)
            Text(text = "${tpl.displayName} (.${tpl.extension})")
        }
    }
}
