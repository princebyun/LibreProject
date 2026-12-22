package com.libreproject.feature.home

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.AppSettings

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(settings: AppSettings, onChange: (AppSettings) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        SettingsContent(settings, onChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingsContent(settings: AppSettings, onChange: (AppSettings) -> Unit) {
    // Edited here: what comes back from the store is a moment behind the typing.
    var authorName by remember { mutableStateOf(settings.authorName) }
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
    }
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
    LibreTheme { SettingsContent(AppSettings(authorName = "김하나", openZoomMilli = 1000), onChange = {}) }
}
