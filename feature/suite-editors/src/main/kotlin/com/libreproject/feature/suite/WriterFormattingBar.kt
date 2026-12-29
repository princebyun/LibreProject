package com.libreproject.feature.suite

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.FormatAlignJustify
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import kotlin.math.roundToInt

/**
 * Stateless reactive Writer formatting bar driven by `LOK_CALLBACK_STATE_CHANGED`
 * ([FormattingToolbarState]). Docks above the IME on Compact phones and below the
 * TopAppBar as a desktop-class ribbon on Medium/Expanded tablets.
 */
@Composable
fun WriterFormattingBar(
    formattingState: FormattingToolbarState,
    isReadOnly: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    modifier: Modifier = Modifier,
    /** The user's imported fonts (Font vault), listed under the standard families. */
    customFontFamilies: List<String> = emptyList(),
    hasTextSelection: Boolean = false,
) {
    val editable = !isReadOnly

    ToolbarRibbon(modifier = modifier, itemSpacing = 2.dp) {
        UndoRedoButtons(formattingState, editable, onExecuteUno)

        ToolbarSectionDivider()

        FontFamilyAndSizeSelectors(
            fontName = formattingState.fontName,
            fontSizePt = formattingState.fontSizePt,
            editable = editable,
            customFontFamilies = customFontFamilies,
            onExecuteUno = onExecuteUno,
        )

        ToolbarSectionDivider()

        CharacterStyleToggles(formattingState, enabled = editable, onExecuteUno = onExecuteUno)
        FontColorButton(formattingState.fontColorRgb, enabled = editable, onExecuteUno = onExecuteUno)
        HighlightColorButton(formattingState.highlightRgb, enabled = editable && hasTextSelection, onExecuteUno = onExecuteUno)

        ToolbarSectionDivider()

        AlignmentToggles(formattingState.alignment, enabled = editable, onExecuteUno = onExecuteUno)
        FormattingToggleButton(
            checked = formattingState.alignment == TextAlignment.JUSTIFY,
            enabled = editable,
            icon = Icons.Outlined.FormatAlignJustify,
            contentDescription = stringResource(R.string.suite_fmt_align_justify),
            onToggle = { onExecuteUno(UnoCommand.JUSTIFY_PARA, emptyMap()) },
        )
        LineSpacingButton(
            current = formattingState.lineSpacing,
            enabled = editable,
            onExecuteUno = onExecuteUno,
        )

        ToolbarSectionDivider()

        // Bulleted & numbered lists
        FormattingToggleButton(
            checked = formattingState.isBulletedList,
            enabled = editable,
            icon = Icons.AutoMirrored.Outlined.FormatListBulleted,
            contentDescription = stringResource(R.string.suite_fmt_bullet_list),
            onToggle = { onExecuteUno(UnoCommand.DEFAULT_BULLET, emptyMap()) },
        )
        FormattingToggleButton(
            checked = formattingState.isNumberedList,
            enabled = editable,
            icon = Icons.Outlined.FormatListNumbered,
            contentDescription = stringResource(R.string.suite_fmt_numbered_list),
            onToggle = { onExecuteUno(UnoCommand.DEFAULT_NUMBERING, emptyMap()) },
        )
    }
}

@Composable
internal fun FontFamilyAndSizeSelectors(
    fontName: String,
    fontSizePt: Float,
    editable: Boolean,
    customFontFamilies: List<String>,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
) {
    var showFontMenu by remember { mutableStateOf(false) }
    var showSizeMenu by remember { mutableStateOf(false) }
    var showSizeInput by remember { mutableStateOf(false) }
    val applySize: (Double) -> Unit = { size ->
        onExecuteUno(UnoCommand.FONT_HEIGHT, mapOf("FontHeight.Height" to UnoArgValue.Float64(size)))
    }
    if (showSizeInput) {
        FontSizeDialog(initialPt = fontSizePt, onConfirm = applySize, onDismiss = { showSizeInput = false })
    }

    Box {
        OutlinedButton(
            onClick = { showFontMenu = true },
            enabled = editable,
            contentPadding = PaddingValues(horizontal = LibreSpacing.xs, vertical = 0.dp),
            modifier = Modifier
                .height(36.dp)
                .widthIn(min = 104.dp, max = 148.dp),
        ) {
            Text(
                text = fontName,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = Icons.Outlined.ArrowDropDown,
                contentDescription = stringResource(R.string.suite_fmt_font_family),
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(
            expanded = showFontMenu,
            onDismissRequest = { showFontMenu = false },
        ) {
            val selectFont: (String) -> Unit = { font ->
                showFontMenu = false
                onExecuteUno(
                    UnoCommand.CHAR_FONT_NAME,
                    mapOf("CharFontName.FamilyName" to UnoArgValue.Str(font)),
                )
            }
            STANDARD_FONT_FAMILIES.forEach { font ->
                DropdownMenuItem(text = { Text(text = font) }, onClick = { selectFont(font) })
            }
            val customOnly = customFontFamilies.filterNot { it in STANDARD_FONT_FAMILIES }
            if (customOnly.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = stringResource(R.string.suite_fmt_custom_fonts),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xxs),
                )
                customOnly.forEach { font ->
                    DropdownMenuItem(text = { Text(text = font) }, onClick = { selectFont(font) })
                }
            }
        }
    }

    Box {
        val formattedSize = formatFontSize(fontSizePt)
        OutlinedButton(
            onClick = { showSizeMenu = true },
            enabled = editable,
            contentPadding = PaddingValues(horizontal = LibreSpacing.xs, vertical = 0.dp),
            modifier = Modifier.height(36.dp),
        ) {
            Text(
                text = stringResource(R.string.suite_fmt_font_size_pt, formattedSize),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
            )
            Icon(
                imageVector = Icons.Outlined.ArrowDropDown,
                contentDescription = stringResource(R.string.suite_fmt_font_size),
                modifier = Modifier.size(18.dp),
            )
        }
        DropdownMenu(
            expanded = showSizeMenu,
            onDismissRequest = { showSizeMenu = false },
        ) {
            DropdownMenuItem(
                text = { Text(text = stringResource(R.string.suite_fmt_font_size_custom)) },
                onClick = {
                    showSizeMenu = false
                    showSizeInput = true
                },
            )
            HorizontalDivider()
            STANDARD_FONT_SIZES_PT.forEach { sizePt ->
                DropdownMenuItem(
                    text = {
                        Text(text = stringResource(R.string.suite_fmt_font_size_pt, sizePt.toString()))
                    },
                    onClick = {
                        showSizeMenu = false
                        applySize(sizePt.toDouble())
                    },
                )
            }
        }
    }
}

@Composable
private fun FontSizeDialog(initialPt: Float, onConfirm: (Double) -> Unit, onDismiss: () -> Unit) {
    var input by remember { mutableStateOf(formatFontSize(initialPt)) }
    val size = parseFontSize(input)
    LibreFormDialog(
        title = stringResource(R.string.suite_fmt_font_size),
        confirmLabel = stringResource(R.string.suite_calc_dialog_confirm),
        dismissLabel = stringResource(R.string.suite_calc_dialog_cancel),
        confirmEnabled = size != null,
        onConfirm = {
            size?.let(onConfirm)
            onDismiss()
        },
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text(stringResource(R.string.suite_fmt_font_size_hint)) },
            isError = input.isNotBlank() && size == null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
    }
}

/** A size the engine can use, in its steps of a tenth of a point; `null` for anything else. */
internal fun parseFontSize(input: String): Double? {
    val points = input.trim().replace(',', '.').toDoubleOrNull() ?: return null
    if (points.isNaN()) return null
    return ((points * 10).roundToInt() / 10.0).takeIf { it in FONT_SIZE_RANGE_PT }
}

private val FONT_SIZE_RANGE_PT = 1.0..999.9

private fun formatFontSize(pt: Float): String {
    val rounded = pt.roundToInt()
    return if (kotlin.math.abs(pt - rounded) < 0.05f) {
        rounded.toString()
    } else {
        String.format(java.util.Locale.US, "%.1f", pt)
    }
}

private val STANDARD_FONT_FAMILIES = listOf(
    "Liberation Sans",
    "Liberation Serif",
    "Carlito",
    "Caladea",
    "Noto Sans KR",
    "Noto Serif KR",
    "NanumGothic",
)

private val STANDARD_FONT_SIZES_PT = listOf(8, 9, 10, 11, 12, 14, 16, 18, 20, 24, 28, 36, 48)

@Preview(showBackground = true, widthDp = 420)
@Composable
private fun WriterFormattingBarPreview() {
    LibreTheme {
        WriterFormattingBar(
            formattingState = FormattingToolbarState(
                isBold = true,
                isItalic = false,
                isUnderline = true,
                canUndo = true,
                canRedo = false,
                fontName = "Noto Sans KR",
                fontSizePt = 12f,
                alignment = TextAlignment.CENTER,
                isBulletedList = true,
            ),
            isReadOnly = false,
            onExecuteUno = { _, _ -> },
        )
    }
}
