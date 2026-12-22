package com.libreproject.feature.suite

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.FormatAlignRight
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.outlined.FormatAlignJustify
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatColorText
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.FormatStrikethrough
import androidx.compose.material.icons.outlined.FormatUnderlined
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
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

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            IconButton(
                onClick = { onExecuteUno(UnoCommand.UNDO, emptyMap()) },
                enabled = editable && formattingState.canUndo,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Undo,
                    contentDescription = stringResource(R.string.suite_fmt_undo),
                )
            }
            IconButton(
                onClick = { onExecuteUno(UnoCommand.REDO, emptyMap()) },
                enabled = editable && formattingState.canRedo,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Redo,
                    contentDescription = stringResource(R.string.suite_fmt_redo),
                )
            }

            ToolbarSectionDivider()

            FontFamilyAndSizeSelectors(
                fontName = formattingState.fontName,
                fontSizePt = formattingState.fontSizePt,
                editable = editable,
                customFontFamilies = customFontFamilies,
                onExecuteUno = onExecuteUno,
            )

            ToolbarSectionDivider()

            // Inline character formatting toggles
            FormattingToggleButton(
                checked = formattingState.isBold,
                enabled = editable,
                icon = Icons.Outlined.FormatBold,
                contentDescription = stringResource(R.string.suite_fmt_bold),
                onToggle = { onExecuteUno(UnoCommand.BOLD, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.isItalic,
                enabled = editable,
                icon = Icons.Outlined.FormatItalic,
                contentDescription = stringResource(R.string.suite_fmt_italic),
                onToggle = { onExecuteUno(UnoCommand.ITALIC, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.isUnderline,
                enabled = editable,
                icon = Icons.Outlined.FormatUnderlined,
                contentDescription = stringResource(R.string.suite_fmt_underline),
                onToggle = { onExecuteUno(UnoCommand.UNDERLINE, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.isStrikeout,
                enabled = editable,
                icon = Icons.Outlined.FormatStrikethrough,
                contentDescription = stringResource(R.string.suite_fmt_strikeout),
                onToggle = { onExecuteUno(UnoCommand.STRIKEOUT, emptyMap()) },
            )
            FormattingColorButton(
                command = UnoCommand.CHAR_COLOR,
                icon = Icons.Outlined.FormatColorText,
                contentDescription = stringResource(R.string.suite_fmt_font_color),
                noColorLabel = stringResource(R.string.suite_fmt_font_color_auto),
                swatches = ColorPalettes.TEXT,
                currentRgb = formattingState.fontColorRgb,
                enabled = editable,
                onExecuteUno = onExecuteUno,
            )
            // Only with a selection: see UnoCommand.CHAR_BACK_COLOR.
            FormattingColorButton(
                command = UnoCommand.CHAR_BACK_COLOR,
                icon = Icons.Outlined.BorderColor,
                contentDescription = stringResource(R.string.suite_fmt_highlight),
                noColorLabel = stringResource(R.string.suite_fmt_color_none),
                swatches = ColorPalettes.BACKGROUND,
                currentRgb = formattingState.highlightRgb,
                enabled = editable && hasTextSelection,
                onExecuteUno = onExecuteUno,
            )

            ToolbarSectionDivider()

            // Paragraph alignment toggles
            FormattingToggleButton(
                checked = formattingState.alignment == TextAlignment.LEFT,
                enabled = editable,
                icon = Icons.AutoMirrored.Outlined.FormatAlignLeft,
                contentDescription = stringResource(R.string.suite_fmt_align_left),
                onToggle = { onExecuteUno(UnoCommand.LEFT_PARA, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.alignment == TextAlignment.CENTER,
                enabled = editable,
                icon = Icons.Outlined.FormatAlignCenter,
                contentDescription = stringResource(R.string.suite_fmt_align_center),
                onToggle = { onExecuteUno(UnoCommand.CENTER_PARA, emptyMap()) },
            )
            FormattingToggleButton(
                checked = formattingState.alignment == TextAlignment.RIGHT,
                enabled = editable,
                icon = Icons.AutoMirrored.Outlined.FormatAlignRight,
                contentDescription = stringResource(R.string.suite_fmt_align_right),
                onToggle = { onExecuteUno(UnoCommand.RIGHT_PARA, emptyMap()) },
            )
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
            STANDARD_FONT_SIZES_PT.forEach { sizePt ->
                DropdownMenuItem(
                    text = {
                        Text(text = stringResource(R.string.suite_fmt_font_size_pt, sizePt.toString()))
                    },
                    onClick = {
                        showSizeMenu = false
                        onExecuteUno(
                            UnoCommand.FONT_HEIGHT,
                            mapOf("FontHeight.Height" to UnoArgValue.Float64(sizePt.toDouble())),
                        )
                    },
                )
            }
        }
    }
}

@Composable
internal fun FormattingToggleButton(
    checked: Boolean,
    enabled: Boolean,
    icon: ImageVector,
    contentDescription: String,
    onToggle: () -> Unit,
) {
    IconToggleButton(
        checked = checked,
        onCheckedChange = { onToggle() },
        enabled = enabled,
        colors = IconButtonDefaults.iconToggleButtonColors(
            checkedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            checkedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription)
    }
}

@Composable
internal fun ToolbarSectionDivider() {
    VerticalDivider(
        modifier = Modifier
            .height(24.dp)
            .padding(horizontal = LibreSpacing.xxs),
    )
}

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
