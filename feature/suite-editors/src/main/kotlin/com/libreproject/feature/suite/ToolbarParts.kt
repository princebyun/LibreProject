package com.libreproject.feature.suite

import androidx.annotation.StringRes
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatAlignLeft
import androidx.compose.material.icons.automirrored.outlined.FormatAlignRight
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.FormatAlignCenter
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatColorText
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatStrikethrough
import androidx.compose.material.icons.outlined.FormatUnderlined
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand

/** The formatting ribbon of a document family: one row that scrolls sideways when it does not fit. */
@Composable
internal fun ToolbarRibbon(
    modifier: Modifier = Modifier,
    itemSpacing: Dp = LibreSpacing.xxs,
    content: @Composable RowScope.() -> Unit,
) {
    ToolbarRow(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        elevation = 1.dp,
        horizontalPadding = LibreSpacing.xs,
        verticalPadding = LibreSpacing.xxs,
        itemSpacing = itemSpacing,
        modifier = modifier,
        content = content,
    )
}

/** The bar for what is selected or edited in place (chart, table, picture), in its own [color]. */
@Composable
internal fun ContextualToolbar(
    color: Color,
    modifier: Modifier = Modifier,
    itemSpacing: Dp = LibreSpacing.xs,
    content: @Composable RowScope.() -> Unit,
) {
    ToolbarRow(
        color = color,
        elevation = 2.dp,
        horizontalPadding = LibreSpacing.sm,
        verticalPadding = LibreSpacing.xs,
        itemSpacing = itemSpacing,
        modifier = modifier,
        content = content,
    )
}

@Composable
private fun ToolbarRow(
    color: Color,
    elevation: Dp,
    horizontalPadding: Dp,
    verticalPadding: Dp,
    itemSpacing: Dp,
    modifier: Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Surface(modifier = modifier.fillMaxWidth(), color = color, tonalElevation = elevation) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = horizontalPadding, vertical = verticalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(itemSpacing),
            content = content,
        )
    }
}

/** Shown while a chart is edited in place. Its type and data dialogs have no bundled layout, so it only leads out. */
@Composable
internal fun ChartEditingBar(@StringRes exitLabelRes: Int, onExit: () -> Unit, modifier: Modifier = Modifier) {
    ContextualToolbar(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = modifier) {
        Icon(
            imageVector = Icons.Outlined.BarChart,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onTertiaryContainer,
        )
        Text(
            text = stringResource(R.string.suite_calc_chart_mode_badge),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
        TextButton(onClick = onExit) { Text(stringResource(exitLabelRes)) }
    }
}

@Composable
internal fun UndoRedoButtons(
    formattingState: FormattingToolbarState,
    editable: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
) {
    IconButton(
        onClick = { onExecuteUno(UnoCommand.UNDO, emptyMap()) },
        enabled = editable && formattingState.canUndo,
    ) {
        Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = stringResource(R.string.suite_fmt_undo))
    }
    IconButton(
        onClick = { onExecuteUno(UnoCommand.REDO, emptyMap()) },
        enabled = editable && formattingState.canRedo,
    ) {
        Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = stringResource(R.string.suite_fmt_redo))
    }
}

/** Bold, italic, underline and strikethrough. */
@Composable
internal fun CharacterStyleToggles(
    formattingState: FormattingToolbarState,
    enabled: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
) {
    FormattingToggleButton(
        checked = formattingState.isBold,
        enabled = enabled,
        icon = Icons.Outlined.FormatBold,
        contentDescription = stringResource(R.string.suite_fmt_bold),
        onToggle = { onExecuteUno(UnoCommand.BOLD, emptyMap()) },
    )
    FormattingToggleButton(
        checked = formattingState.isItalic,
        enabled = enabled,
        icon = Icons.Outlined.FormatItalic,
        contentDescription = stringResource(R.string.suite_fmt_italic),
        onToggle = { onExecuteUno(UnoCommand.ITALIC, emptyMap()) },
    )
    FormattingToggleButton(
        checked = formattingState.isUnderline,
        enabled = enabled,
        icon = Icons.Outlined.FormatUnderlined,
        contentDescription = stringResource(R.string.suite_fmt_underline),
        onToggle = { onExecuteUno(UnoCommand.UNDERLINE, emptyMap()) },
    )
    FormattingToggleButton(
        checked = formattingState.isStrikeout,
        enabled = enabled,
        icon = Icons.Outlined.FormatStrikethrough,
        contentDescription = stringResource(R.string.suite_fmt_strikeout),
        onToggle = { onExecuteUno(UnoCommand.STRIKEOUT, emptyMap()) },
    )
}

/** Left, center and right; Writer adds its own justify button. */
@Composable
internal fun AlignmentToggles(
    alignment: TextAlignment?,
    enabled: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
) {
    FormattingToggleButton(
        checked = alignment == TextAlignment.LEFT,
        enabled = enabled,
        icon = Icons.AutoMirrored.Outlined.FormatAlignLeft,
        contentDescription = stringResource(R.string.suite_fmt_align_left),
        onToggle = { onExecuteUno(UnoCommand.LEFT_PARA, emptyMap()) },
    )
    FormattingToggleButton(
        checked = alignment == TextAlignment.CENTER,
        enabled = enabled,
        icon = Icons.Outlined.FormatAlignCenter,
        contentDescription = stringResource(R.string.suite_fmt_align_center),
        onToggle = { onExecuteUno(UnoCommand.CENTER_PARA, emptyMap()) },
    )
    FormattingToggleButton(
        checked = alignment == TextAlignment.RIGHT,
        enabled = enabled,
        icon = Icons.AutoMirrored.Outlined.FormatAlignRight,
        contentDescription = stringResource(R.string.suite_fmt_align_right),
        onToggle = { onExecuteUno(UnoCommand.RIGHT_PARA, emptyMap()) },
    )
}

@Composable
internal fun FontColorButton(
    currentRgb: Int?,
    enabled: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
) {
    FormattingColorButton(
        command = UnoCommand.CHAR_COLOR,
        icon = Icons.Outlined.FormatColorText,
        contentDescription = stringResource(R.string.suite_fmt_font_color),
        noColorLabel = stringResource(R.string.suite_fmt_font_color_auto),
        swatches = ColorPalettes.TEXT,
        currentRgb = currentRgb,
        enabled = enabled,
        onExecuteUno = onExecuteUno,
    )
}

/** Only [enabled] with something selected: see [UnoCommand.CHAR_BACK_COLOR]. */
@Composable
internal fun HighlightColorButton(
    currentRgb: Int?,
    enabled: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
) {
    FormattingColorButton(
        command = UnoCommand.CHAR_BACK_COLOR,
        icon = Icons.Outlined.BorderColor,
        contentDescription = stringResource(R.string.suite_fmt_highlight),
        noColorLabel = stringResource(R.string.suite_fmt_color_none),
        swatches = ColorPalettes.BACKGROUND,
        currentRgb = currentRgb,
        enabled = enabled,
        onExecuteUno = onExecuteUno,
    )
}

/** A chip that sends [command]. [description] is for labels that are only a symbol, such as "%". */
@Composable
internal fun CommandChip(
    command: UnoCommand,
    label: String,
    enabled: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    description: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
) {
    AssistChip(
        onClick = { onExecuteUno(command, emptyMap()) },
        enabled = enabled,
        leadingIcon = leadingIcon,
        label = {
            Text(
                text = label,
                modifier = if (description == null) Modifier else Modifier.semantics { contentDescription = description },
            )
        },
    )
}

/** A button ([anchor] gets the action that opens the menu) and the drop-down menu below it. */
@Composable
internal fun ToolbarMenu(
    anchor: @Composable (open: () -> Unit) -> Unit,
    items: @Composable ToolbarMenuScope.() -> Unit,
) {
    var isOpen by remember { mutableStateOf(false) }
    val scope = remember { ToolbarMenuScope(close = { isOpen = false }) }
    Box {
        anchor { isOpen = true }
        DropdownMenu(expanded = isOpen, onDismissRequest = scope.close) { scope.items() }
    }
}

internal class ToolbarMenuScope(val close: () -> Unit) {
    /** Closes the menu, then runs [onClick]. */
    @Composable
    fun Item(@StringRes labelRes: Int, enabled: Boolean = true, onClick: () -> Unit) {
        DropdownMenuItem(
            text = { Text(stringResource(labelRes)) },
            enabled = enabled,
            onClick = {
                close()
                onClick()
            },
        )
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

@Preview(showBackground = true, widthDp = 420)
@Composable
private fun ToolbarPartsPreview() {
    LibreTheme {
        ToolbarRibbon {
            UndoRedoButtons(FormattingToolbarState(canUndo = true), editable = true, onExecuteUno = { _, _ -> })
            ToolbarSectionDivider()
            CharacterStyleToggles(FormattingToolbarState(isBold = true), enabled = true, onExecuteUno = { _, _ -> })
        }
    }
}
