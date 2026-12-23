package com.libreproject.feature.home

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.data.WebDavFolderEntry
import com.libreproject.core.data.WebDavUploadFailure
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.WebDavAccount
import java.text.DateFormat
import java.util.Date

/** The server folder being looked at. */
@Immutable
data class WebDavBrowser(
    val account: WebDavAccount,
    /** From the account's own folder down to the one shown. */
    val folders: List<WebDavFolderEntry>,
    /** `null` while they are being read, or when that failed. */
    val entries: List<WebDavFolderEntry>? = null,
    /** The file being downloaded. */
    val opening: WebDavFolderEntry? = null,
    val failure: WebDavFailure? = null,
)

@Immutable
data class WebDavFailure(val reason: WebDavUploadFailure, val httpStatus: Int?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebDavFolderSheet(
    browser: WebDavBrowser,
    onOpen: (WebDavFolderEntry) -> Unit,
    onUp: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        WebDavFolderContent(browser, onOpen, onUp, onRetry)
    }
}

@Composable
private fun WebDavFolderContent(
    browser: WebDavBrowser,
    onOpen: (WebDavFolderEntry) -> Unit,
    onUp: () -> Unit,
    onRetry: () -> Unit,
) {
    val isBusy = browser.opening != null || (browser.entries == null && browser.failure == null)
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = LibreSpacing.md, end = LibreSpacing.md, bottom = LibreSpacing.lg),
    ) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                Text(text = browser.account.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = browser.account.remoteRootPath.trimEnd('/') + "/" +
                        browser.folders.drop(1).joinToString("") { "${it.name}/" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isBusy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                browser.opening?.let {
                    Text(
                        text = stringResource(R.string.home_cloud_folder_downloading, it.name),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                browser.failure?.let { failure ->
                    Text(
                        text = webDavFailureText(failure.reason, failure.httpStatus),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    if (browser.entries == null) {
                        FilledTonalButton(onClick = onRetry) { Text(stringResource(R.string.home_cloud_folder_retry)) }
                    }
                }
            }
        }
        if (browser.folders.size > 1) {
            item(key = "up") {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.home_cloud_folder_up)) },
                    leadingContent = { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null) },
                    modifier = Modifier.clickable(onClick = onUp),
                )
            }
        }
        val entries = browser.entries.orEmpty()
        if (browser.entries != null && entries.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(R.string.home_cloud_folder_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = LibreSpacing.md),
                )
            }
        }
        items(entries, key = { "entry:${it.url}" }) { entry ->
            FolderEntryRow(entry = entry, enabled = browser.opening == null, onClick = { onOpen(entry) })
        }
    }
}

@Composable
private fun FolderEntryRow(entry: WebDavFolderEntry, enabled: Boolean, onClick: () -> Unit) {
    val family = entry.family
    val canOpen = entry.isFolder || family != null
    val context = LocalContext.current
    val details = when {
        entry.isFolder -> null
        !canOpen -> stringResource(R.string.home_cloud_folder_unsupported)
        else -> listOfNotNull(
            entry.sizeBytes?.let { Formatter.formatShortFileSize(context, it) },
            entry.lastModifiedMillis?.let {
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(it))
            },
        ).joinToString(" · ").ifEmpty { null }
    }
    ListItem(
        headlineContent = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = details?.let { { Text(it) } },
        leadingContent = {
            when {
                entry.isFolder -> Icon(
                    Icons.Outlined.Folder,
                    contentDescription = stringResource(R.string.home_cloud_folder_icon),
                )
                family != null -> DocumentFamilyBadge(family)
                else -> Icon(Icons.AutoMirrored.Outlined.InsertDriveFile, contentDescription = null)
            }
        },
        modifier = Modifier
            .clickable(enabled = enabled && canOpen, onClick = onClick)
            .alpha(if (canOpen) 1f else UNSUPPORTED_ALPHA),
    )
}

private const val UNSUPPORTED_ALPHA = 0.5f

/** Why a transfer from or to a WebDAV server was given up. */
@Composable
internal fun webDavFailureText(reason: WebDavUploadFailure, httpStatus: Int?): String = when (reason) {
    WebDavUploadFailure.AUTHENTICATION -> stringResource(R.string.home_cloud_failure_authentication)
    WebDavUploadFailure.INSECURE_ADDRESS -> stringResource(R.string.home_cloud_failure_insecure)
    WebDavUploadFailure.REJECTED -> stringResource(R.string.home_cloud_failure_rejected, httpStatus ?: 0)
    WebDavUploadFailure.UNREACHABLE -> stringResource(R.string.home_cloud_failure_unreachable)
    WebDavUploadFailure.FILE_MISSING -> stringResource(R.string.home_cloud_failure_file_missing)
    WebDavUploadFailure.DEVICE_STORAGE_FULL -> stringResource(R.string.home_cloud_failure_storage_full)
}

@Preview(showBackground = true)
@Composable
private fun WebDavFolderPreview() {
    val root = WebDavFolderEntry("", "https://cloud.example.com/dav/Documents", isFolder = true)
    LibreTheme {
        WebDavFolderContent(
            browser = WebDavBrowser(
                account = WebDavAccount("a", "회사 Nextcloud", "https://cloud.example.com/dav", "user"),
                folders = listOf(root, WebDavFolderEntry("2026", "${root.url}/2026", isFolder = true)),
                entries = listOf(
                    WebDavFolderEntry("회의", "${root.url}/2026/a", isFolder = true),
                    WebDavFolderEntry("보고서.docx", "${root.url}/2026/b", isFolder = false, sizeBytes = 48_000L),
                    WebDavFolderEntry("사진.zip", "${root.url}/2026/c", isFolder = false, sizeBytes = 9_000_000L),
                ),
            ),
            onOpen = {},
            onUp = {},
            onRetry = {},
        )
    }
}
