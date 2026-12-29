package com.libreproject.feature.home

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.data.AppStorageBreakdown
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.AppSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(
    settings: AppSettings,
    onChange: (AppSettings) -> Unit,
    onDismiss: () -> Unit,
    onExportAllAppDocuments: () -> Unit = {},
    onExportDiagnostics: () -> Unit = {},
    storage: AppStorageBreakdown? = null,
    onClearVersions: () -> Unit = {},
    onClearTempFiles: () -> Unit = {},
) {
    var showLicensesDialog by remember { mutableStateOf(false) }
    var confirmsClearingVersions by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        SettingsContent(
            settings = settings,
            onChange = onChange,
            onExportAllAppDocuments = onExportAllAppDocuments,
            onExportDiagnostics = onExportDiagnostics,
            onOpenLicenses = { showLicensesDialog = true },
            storage = storage,
            onClearVersions = { confirmsClearingVersions = true },
            onClearTempFiles = onClearTempFiles,
        )
    }
    if (confirmsClearingVersions) {
        ConfirmDialog(
            title = stringResource(R.string.home_storage_clear_versions_title),
            message = stringResource(R.string.home_storage_clear_versions_message),
            confirmLabel = stringResource(R.string.home_storage_clear_confirm),
            onConfirm = {
                confirmsClearingVersions = false
                onClearVersions()
            },
            onDismiss = { confirmsClearingVersions = false },
        )
    }
    if (showLicensesDialog) {
        OpenSourceLicensesDialog(onDismiss = { showLicensesDialog = false })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsContent(
    settings: AppSettings,
    onChange: (AppSettings) -> Unit,
    onExportAllAppDocuments: () -> Unit = {},
    onExportDiagnostics: () -> Unit = {},
    onOpenLicenses: () -> Unit = {},
    storage: AppStorageBreakdown? = null,
    onClearVersions: () -> Unit = {},
    onClearTempFiles: () -> Unit = {},
) {
    // Edited here: what comes back from the store is a moment behind the typing.
    var authorName by remember { mutableStateOf(settings.authorName) }
    val context = LocalContext.current
    val appVersionLabel = remember(context) { resolveAppVersionSummary(context) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = LibreSpacing.md)
            .padding(bottom = LibreSpacing.lg),
        verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        Text(stringResource(R.string.home_settings_title), style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            value = authorName,
            onValueChange = {
                authorName = it.take(AppSettings.AUTHOR_NAME_MAX_LENGTH)
                onChange(settings.copy(authorName = authorName))
            },
            label = { Text(stringResource(R.string.home_settings_author)) },
            supportingText = { Text(stringResource(R.string.home_settings_author_hint)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Choice(
            titleRes = R.string.home_settings_theme,
            options = listOf(null, false, true),
            selected = settings.darkTheme,
            onSelect = { onChange(settings.copy(authorName = authorName, darkTheme = it)) },
        ) { dark ->
            stringResource(
                when (dark) {
                    null -> R.string.home_settings_theme_system
                    false -> R.string.home_settings_theme_light
                    true -> R.string.home_settings_theme_dark
                },
            )
        }
        Choice(
            titleRes = R.string.home_settings_auto_save,
            hintRes = R.string.home_settings_auto_save_hint,
            options = AppSettings.AUTO_SAVE_SECONDS,
            selected = settings.autoSaveSeconds,
            onSelect = { onChange(settings.copy(authorName = authorName, autoSaveSeconds = it)) },
        ) { stringResource(R.string.home_settings_seconds, it) }
        Choice(
            titleRes = R.string.home_settings_zoom,
            hintRes = R.string.home_settings_zoom_hint,
            options = AppSettings.OPEN_ZOOM_MILLI,
            selected = settings.openZoomMilli,
            onSelect = { onChange(settings.copy(authorName = authorName, openZoomMilli = it)) },
        ) { milli ->
            if (milli == null) stringResource(R.string.home_settings_zoom_fit) else stringResource(R.string.home_settings_percent, milli / 10)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = settings.openInReadOnlyMode,
                    role = Role.Switch,
                    onValueChange = { onChange(settings.copy(authorName = authorName, openInReadOnlyMode = it)) },
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.home_settings_view_mode), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.home_settings_view_mode_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = settings.openInReadOnlyMode, onCheckedChange = null)
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))

        StorageSection(storage = storage, onClearVersions = onClearVersions, onClearTempFiles = onClearTempFiles)

        HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))

        Text(stringResource(R.string.home_settings_backup_section), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.home_settings_backup_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onExportAllAppDocuments, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.home_settings_export_all_docs))
        }
        OutlinedButton(onClick = onExportDiagnostics, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.home_settings_export_diagnostics))
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))

        Text(stringResource(R.string.home_settings_about_section), style = MaterialTheme.typography.titleSmall)
        Text(
            text = stringResource(R.string.home_settings_app_version, appVersionLabel),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = onOpenLicenses, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.home_settings_open_source_licenses))
        }
    }
}

/** What the app keeps on this device, and what of it can go without losing a document (G18). */
@Composable
private fun StorageSection(storage: AppStorageBreakdown?, onClearVersions: () -> Unit, onClearTempFiles: () -> Unit) {
    Text(stringResource(R.string.home_storage_title), style = MaterialTheme.typography.titleSmall)
    if (storage == null) {
        Text(stringResource(R.string.home_storage_measuring), style = MaterialTheme.typography.bodySmall)
        return
    }
    Column {
        listOf(
            R.string.home_storage_documents to storage.appDocumentsBytes,
            R.string.home_storage_versions to storage.versionsBytes,
            R.string.home_storage_kept_copies to storage.keptCopiesBytes,
            R.string.home_storage_fonts to storage.customFontsBytes,
            R.string.home_storage_temp to storage.tempCachesBytes,
            R.string.home_storage_free to storage.usableDiskBytes,
        ).forEach { (labelRes, bytes) ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(labelRes), style = MaterialTheme.typography.bodyMedium)
                Text(fileSize(bytes), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    OutlinedButton(onClick = onClearVersions, enabled = storage.versionsBytes > 0L, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.home_storage_clear_versions))
    }
    OutlinedButton(onClick = onClearTempFiles, enabled = storage.tempCachesBytes > 0L, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.home_storage_clear_temp))
    }
}

@Composable
private fun OpenSourceLicensesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val licenseText = remember(context) {
        runCatching {
            context.assets.open("OPEN_SOURCE_LICENSES.txt").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrElse {
            context.getString(R.string.home_settings_licenses_fallback)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.home_settings_open_source_licenses)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Text(
                    text = licenseText,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.home_settings_close))
            }
        },
    )
}

internal fun resolveAppVersionSummary(context: Context): String {
    val pkgInfo = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    val versionName = pkgInfo?.versionName ?: "1.0.0"
    val versionCode = pkgInfo?.let {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
    } ?: 1L
    val gitResId = context.resources.getIdentifier("app_build_git_commit", "string", context.packageName)
    val gitCommit = if (gitResId != 0) runCatching { context.getString(gitResId) }.getOrNull() else null
    return if (!gitCommit.isNullOrBlank()) "$versionName ($versionCode · $gitCommit)" else "$versionName ($versionCode)"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choice(
    @StringRes titleRes: Int,
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    @StringRes hintRes: Int? = null,
    label: @Composable (T) -> String,
) {
    Column {
        Text(stringResource(titleRes), style = MaterialTheme.typography.titleSmall)
        if (hintRes != null) {
            Text(
                stringResource(hintRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
            options.forEach { option ->
                FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option)) })
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun SettingsPreview() {
    LibreTheme { SettingsContent(AppSettings(authorName = "김하나", openZoomMilli = 1000), onChange = {}, storage = AppStorageBreakdown(versionsBytes = 4_096L)) }
}
