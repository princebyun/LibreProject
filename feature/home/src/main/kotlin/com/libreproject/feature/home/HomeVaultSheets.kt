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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.data.WebDavSyncResult
import com.libreproject.core.data.WebDavUploadStatus
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.LibreFormDialog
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomFontVaultSheet(
    fonts: List<CustomFontEntry>,
    onRequestImportFont: () -> Unit,
    onRemoveFont: (String) -> Unit,
    onDismiss: () -> Unit,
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
                        ListItem(
                            headlineContent = { Text(font.familyName) },
                            supportingContent = {
                                Text("${font.fileName} · ${(font.sizeBytes / 1024L).coerceAtLeast(1L)} KB")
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
) {
    var displayName by remember { mutableStateOf("") }
    var serverUrl by remember { mutableStateOf("https://") }
    var username by remember { mutableStateOf("") }
    var remoteRoot by remember { mutableStateOf("/Documents") }
    var secret by remember { mutableStateOf("") }
    var secretTarget by remember { mutableStateOf<WebDavAccount?>(null) }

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
                                    IconButton(onClick = { onRemoveAccount(account.id) }) {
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
                    }
                }
            }
        }
    }

    secretTarget?.let { target ->
        var newSecret by remember(target.id) { mutableStateOf("") }
        LibreFormDialog(
            title = stringResource(R.string.home_cloud_secret_dialog_title, target.displayName),
            confirmLabel = stringResource(R.string.home_cloud_secret_save),
            dismissLabel = stringResource(R.string.home_cloud_secret_cancel),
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

/** How the last sync with [account] went; its last success when the system no longer knows. */
@Composable
private fun UploadStatusText(account: WebDavAccount, status: WebDavUploadStatus?) {
    fun time(epochMillis: Long) =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(epochMillis))

    val text = when (status) {
        WebDavUploadStatus.Pending -> stringResource(R.string.home_cloud_upload_pending)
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

/** Password / app-token input: masked, password keyboard, never suggested or autocorrected. */
@Composable
private fun SecretField(value: String, onValueChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(stringResource(R.string.home_cloud_secret_hint)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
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
