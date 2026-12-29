package com.libreproject.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Draw
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.libreproject.core.model.DocumentFamily

fun DocumentFamily.iconVector(): ImageVector = when (this) {
    DocumentFamily.WRITER -> Icons.Outlined.Description
    DocumentFamily.CALC -> Icons.Outlined.TableChart
    DocumentFamily.IMPRESS -> Icons.Outlined.Slideshow
    DocumentFamily.DRAW -> Icons.Outlined.Draw
    DocumentFamily.MATH -> Icons.Outlined.Functions
    DocumentFamily.BASE -> Icons.Outlined.Storage
}

@Composable
fun DocumentFamily.displayLabel(): String = when (this) {
    DocumentFamily.WRITER -> stringResource(R.string.ds_family_writer)
    DocumentFamily.CALC -> stringResource(R.string.ds_family_calc)
    DocumentFamily.IMPRESS -> stringResource(R.string.ds_family_impress)
    DocumentFamily.DRAW -> stringResource(R.string.ds_family_draw)
    DocumentFamily.MATH -> stringResource(R.string.ds_family_math)
    DocumentFamily.BASE -> stringResource(R.string.ds_family_base)
}

@Composable
fun DocumentFamilyBadge(
    family: DocumentFamily,
    modifier: Modifier = Modifier,
) {
    val container = DocumentFamilyTokens.accentColor(family).copy(alpha = 0.14f)
        .compositeOver(MaterialTheme.colorScheme.surface)
    val accent = DocumentFamilyTokens.readableAccent(family, container)
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = container,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs),
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = family.iconVector(),
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = family.displayLabel(),
                style = MaterialTheme.typography.labelMedium,
                color = accent,
            )
        }
    }
}

/**
 * A dialog with input fields. The body scrolls, so the last field stays reachable when the keyboard,
 * a landscape phone or a large font leaves less room than the fields need. [content] is measured with
 * no height limit: a lazy list does not belong in it.
 */
@Composable
fun LibreFormDialog(
    title: String,
    confirmLabel: String,
    dismissLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    confirmEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = modifier
            .widthIn(min = 280.dp, max = 560.dp)
            .padding(horizontal = LibreSpacing.md),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
                content = content,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = confirmEnabled) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(dismissLabel) }
        },
    )
}

/**
 * Password / secret input shared across the app: enforces password keyboard with autocorrect and
 * suggestions disabled, and includes a show/hide visibility toggle.
 */
@Composable
fun LibrePasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        singleLine = true,
        isError = isError,
        label = label,
        placeholder = placeholder,
        supportingText = supportingText,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
        ),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }, enabled = enabled) {
                Icon(
                    imageVector = if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = stringResource(
                        if (visible) R.string.ds_password_hide else R.string.ds_password_show,
                    ),
                )
            }
        },
    )
}

@Composable
fun LibreLoadingState(
    message: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.md),
        ) {
            CircularProgressIndicator()
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun LibreErrorState(
    title: String,
    detail: String,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(LibreSpacing.lg),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(40.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onRetry != null) {
                Button(onClick = onRetry) {
                    Text(text = stringResource(R.string.ds_action_retry))
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun DocumentFamilyBadgePreview() {
    LibreTheme {
        Row(
            modifier = Modifier.padding(LibreSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            DocumentFamilyBadge(DocumentFamily.WRITER)
            DocumentFamilyBadge(DocumentFamily.CALC)
            DocumentFamilyBadge(DocumentFamily.IMPRESS)
        }
    }
}
