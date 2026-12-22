package com.libreproject.feature.suite.draw

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.BorderColor
import androidx.compose.material.icons.outlined.FormatColorText
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.ImpressDrawState
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.ColorPalettes
import com.libreproject.feature.suite.FormattingColorButton
import com.libreproject.feature.suite.LineSpacingButton
import com.libreproject.feature.suite.R
import com.libreproject.feature.suite.impress.toggleLabelRes

/**
 * Impress & Draw vector tools ribbon covering shapes, Bezier curves & point edit mode,
 * connectors, alignment/distribution, grouping, z-order, OLE insertion, Master view, and Slideshow launch.
 */
@Composable
fun DrawShapeToolbarStrip(
    family: DocumentFamily,
    formattingState: FormattingToolbarState,
    impressDrawState: ImpressDrawState,
    isReadOnly: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onToggleBezierMode: () -> Unit,
    onToggleMasterView: () -> Unit,
    onStartSlideshow: () -> Unit,
    modifier: Modifier = Modifier,
    isGraphicRotateMode: Boolean = false,
    onToggleRotateMode: () -> Unit = {},
    /** A shape or its text is selected, so text attributes have something to apply to. */
    canFormatText: Boolean = false,
) {
    var alignMenuOpen by remember { mutableStateOf(false) }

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
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
        ) {
            if (family == DocumentFamily.IMPRESS) {
                FilledTonalButton(onClick = onStartSlideshow) {
                    Icon(
                        imageVector = Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.suite_impress_start_slideshow),
                        modifier = Modifier.padding(start = LibreSpacing.xxs),
                    )
                }
            }

            IconButton(
                onClick = { onExecuteUno(UnoCommand.UNDO, emptyMap()) },
                enabled = !isReadOnly && formattingState.canUndo,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = stringResource(R.string.suite_fmt_undo))
            }
            IconButton(
                onClick = { onExecuteUno(UnoCommand.REDO, emptyMap()) },
                enabled = !isReadOnly && formattingState.canRedo,
            ) {
                Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = stringResource(R.string.suite_fmt_redo))
            }

            FormattingColorButton(
                command = UnoCommand.CHAR_COLOR,
                icon = Icons.Outlined.FormatColorText,
                contentDescription = stringResource(R.string.suite_fmt_font_color),
                noColorLabel = stringResource(R.string.suite_fmt_font_color_auto),
                swatches = ColorPalettes.TEXT,
                currentRgb = formattingState.fontColorRgb,
                enabled = !isReadOnly && canFormatText,
                onExecuteUno = onExecuteUno,
            )
            FormattingColorButton(
                command = UnoCommand.CHAR_BACK_COLOR,
                icon = Icons.Outlined.BorderColor,
                contentDescription = stringResource(R.string.suite_fmt_highlight),
                noColorLabel = stringResource(R.string.suite_fmt_color_none),
                swatches = ColorPalettes.BACKGROUND,
                currentRgb = formattingState.highlightRgb,
                enabled = !isReadOnly && canFormatText,
                onExecuteUno = onExecuteUno,
            )
            LineSpacingButton(
                current = formattingState.lineSpacing,
                enabled = !isReadOnly && canFormatText,
                onExecuteUno = onExecuteUno,
            )

            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_RECT, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_rect)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_ELLIPSE, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_ellipse)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_TEXT_BOX, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_text)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_ARROW, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_arrow)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_CONNECTOR, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_connector)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.DRAW_INSERT_BEZIER, emptyMap()) },
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_shape_bezier)) },
            )
            FilterChip(
                selected = impressDrawState.isBezierEditMode,
                onClick = onToggleBezierMode,
                enabled = !isReadOnly,
                label = { Text(stringResource(R.string.suite_draw_bezier_points)) },
            )
            FilterChip(
                selected = isGraphicRotateMode,
                onClick = onToggleRotateMode,
                enabled = !isReadOnly,
                leadingIcon = { Icon(Icons.Outlined.RotateRight, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text(stringResource(R.string.suite_draw_rotate_mode)) },
            )

            Box {
                AssistChip(
                    onClick = { alignMenuOpen = true },
                    enabled = !isReadOnly,
                    label = { Text(stringResource(R.string.suite_draw_align_btn)) },
                )
                DropdownMenu(
                    expanded = alignMenuOpen,
                    onDismissRequest = { alignMenuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_left)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_LEFT, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_center)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_CENTER, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_right)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_RIGHT, emptyMap()) },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_top)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_TOP, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_middle)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_MIDDLE, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_align_bottom)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_ALIGN_BOTTOM, emptyMap()) },
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_distribute_horizontal)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_DISTRIBUTE_HORIZONTAL, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_distribute_vertical)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_DISTRIBUTE_VERTICAL, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_group)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_GROUP, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_ungroup)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_UNGROUP, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_front)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_BRING_TO_FRONT, emptyMap()) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.suite_draw_back)) },
                        onClick = { alignMenuOpen = false; onExecuteUno(UnoCommand.DRAW_SEND_TO_BACK, emptyMap()) },
                    )
                }
            }

            AssistChip(
                onClick = { onExecuteUno(UnoCommand.IMPRESS_INSERT_MATH, emptyMap()) },
                enabled = !isReadOnly,
                leadingIcon = { Icon(Icons.Outlined.Functions, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text(stringResource(R.string.suite_ole_insert_math)) },
            )
            AssistChip(
                onClick = { onExecuteUno(UnoCommand.INSERT_OBJECT_CHART, emptyMap()) },
                enabled = !isReadOnly,
                leadingIcon = { Icon(Icons.Outlined.BarChart, contentDescription = null, modifier = Modifier.size(16.dp)) },
                label = { Text(stringResource(R.string.suite_ole_insert_chart)) },
            )

            if (family == DocumentFamily.IMPRESS) {
                FilterChip(
                    selected = impressDrawState.viewMode != SlideViewMode.NORMAL,
                    onClick = onToggleMasterView,
                    leadingIcon = { Icon(Icons.Outlined.Layers, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(impressDrawState.viewMode.toggleLabelRes)) },
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 720)
@Composable
private fun DrawShapeToolbarStripPreview() {
    LibreTheme {
        DrawShapeToolbarStrip(
            family = DocumentFamily.IMPRESS,
            formattingState = FormattingToolbarState(canUndo = true),
            impressDrawState = ImpressDrawState(isBezierEditMode = true),
            isReadOnly = false,
            onExecuteUno = { _, _ -> },
            onToggleBezierMode = {},
            onToggleMasterView = {},
            onStartSlideshow = {},
        )
    }
}
