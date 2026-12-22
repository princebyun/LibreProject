package com.libreproject.feature.suite

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme

/**
 * Compact contextual strip shown in Writer and Calc whenever an image, shape, or OLE object
 * is selected so users can enter LibreOffice's native `.uno:ToggleObjectRotateMode` and drag
 * corner handles to rotate around the engine's pivot.
 */
@Composable
fun GraphicSelectionContextualBar(
    isRotateMode: Boolean,
    isReadOnly: Boolean,
    onToggleRotateMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ContextualToolbar(
        color = if (isRotateMode) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.secondaryContainer
        },
        modifier = modifier,
        itemSpacing = LibreSpacing.sm,
    ) {
        val contentColor = if (isRotateMode) {
            MaterialTheme.colorScheme.onTertiaryContainer
        } else {
            MaterialTheme.colorScheme.onSecondaryContainer
        }
        Text(
            text = stringResource(
                if (isRotateMode) R.string.suite_graphic_rotate_hint else R.string.suite_graphic_selected_badge,
            ),
            style = MaterialTheme.typography.labelLarge,
            color = contentColor,
        )
        FilterChip(
            selected = isRotateMode,
            onClick = onToggleRotateMode,
            enabled = !isReadOnly,
            leadingIcon = {
                Icon(
                    imageVector = Icons.Outlined.RotateRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            },
            label = { Text(stringResource(R.string.suite_draw_rotate_mode)) },
        )
    }
}

@Preview(showBackground = true, widthDp = 420)
@Composable
private fun GraphicSelectionContextualBarPreview() {
    LibreTheme {
        GraphicSelectionContextualBar(
            isRotateMode = true,
            isReadOnly = false,
            onToggleRotateMode = {},
        )
    }
}
