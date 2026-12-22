package com.libreproject.feature.suite.draw

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import com.libreproject.feature.suite.CommandChip
import com.libreproject.feature.suite.FontColorButton
import com.libreproject.feature.suite.HighlightColorButton
import com.libreproject.feature.suite.LineSpacingButton
import com.libreproject.feature.suite.R
import com.libreproject.feature.suite.ToolbarMenu
import com.libreproject.feature.suite.ToolbarRibbon
import com.libreproject.feature.suite.UndoRedoButtons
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
    val editable = !isReadOnly

    ToolbarRibbon(modifier = modifier) {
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

        UndoRedoButtons(formattingState, editable, onExecuteUno)

        FontColorButton(formattingState.fontColorRgb, enabled = editable && canFormatText, onExecuteUno = onExecuteUno)
        HighlightColorButton(formattingState.highlightRgb, enabled = editable && canFormatText, onExecuteUno = onExecuteUno)
        LineSpacingButton(
            current = formattingState.lineSpacing,
            enabled = editable && canFormatText,
            onExecuteUno = onExecuteUno,
        )

        CommandChip(
            command = UnoCommand.DRAW_INSERT_RECT,
            label = stringResource(R.string.suite_draw_shape_rect),
            enabled = editable,
            onExecuteUno = onExecuteUno,
        )
        CommandChip(
            command = UnoCommand.DRAW_INSERT_ELLIPSE,
            label = stringResource(R.string.suite_draw_shape_ellipse),
            enabled = editable,
            onExecuteUno = onExecuteUno,
        )
        CommandChip(
            command = UnoCommand.DRAW_INSERT_TEXT_BOX,
            label = stringResource(R.string.suite_draw_shape_text),
            enabled = editable,
            onExecuteUno = onExecuteUno,
        )
        CommandChip(
            command = UnoCommand.DRAW_INSERT_ARROW,
            label = stringResource(R.string.suite_draw_shape_arrow),
            enabled = editable,
            onExecuteUno = onExecuteUno,
        )
        CommandChip(
            command = UnoCommand.DRAW_INSERT_CONNECTOR,
            label = stringResource(R.string.suite_draw_shape_connector),
            enabled = editable,
            onExecuteUno = onExecuteUno,
        )
        CommandChip(
            command = UnoCommand.DRAW_INSERT_BEZIER,
            label = stringResource(R.string.suite_draw_shape_bezier),
            enabled = editable,
            onExecuteUno = onExecuteUno,
        )
        FilterChip(
            selected = impressDrawState.isBezierEditMode,
            onClick = onToggleBezierMode,
            enabled = editable,
            label = { Text(stringResource(R.string.suite_draw_bezier_points)) },
        )
        FilterChip(
            selected = isGraphicRotateMode,
            onClick = onToggleRotateMode,
            enabled = editable,
            leadingIcon = { Icon(Icons.Outlined.RotateRight, contentDescription = null, modifier = Modifier.size(16.dp)) },
            label = { Text(stringResource(R.string.suite_draw_rotate_mode)) },
        )

        ToolbarMenu(
            anchor = { open ->
                AssistChip(
                    onClick = open,
                    enabled = editable,
                    label = { Text(stringResource(R.string.suite_draw_align_btn)) },
                )
            },
            items = {
                Item(R.string.suite_draw_align_left) { onExecuteUno(UnoCommand.DRAW_ALIGN_LEFT, emptyMap()) }
                Item(R.string.suite_draw_align_center) { onExecuteUno(UnoCommand.DRAW_ALIGN_CENTER, emptyMap()) }
                Item(R.string.suite_draw_align_right) { onExecuteUno(UnoCommand.DRAW_ALIGN_RIGHT, emptyMap()) }
                HorizontalDivider()
                Item(R.string.suite_draw_align_top) { onExecuteUno(UnoCommand.DRAW_ALIGN_TOP, emptyMap()) }
                Item(R.string.suite_draw_align_middle) { onExecuteUno(UnoCommand.DRAW_ALIGN_MIDDLE, emptyMap()) }
                Item(R.string.suite_draw_align_bottom) { onExecuteUno(UnoCommand.DRAW_ALIGN_BOTTOM, emptyMap()) }
                HorizontalDivider()
                Item(R.string.suite_draw_distribute_horizontal) { onExecuteUno(UnoCommand.DRAW_DISTRIBUTE_HORIZONTAL, emptyMap()) }
                Item(R.string.suite_draw_distribute_vertical) { onExecuteUno(UnoCommand.DRAW_DISTRIBUTE_VERTICAL, emptyMap()) }
                Item(R.string.suite_draw_group) { onExecuteUno(UnoCommand.DRAW_GROUP, emptyMap()) }
                Item(R.string.suite_draw_ungroup) { onExecuteUno(UnoCommand.DRAW_UNGROUP, emptyMap()) }
                Item(R.string.suite_draw_front) { onExecuteUno(UnoCommand.DRAW_BRING_TO_FRONT, emptyMap()) }
                Item(R.string.suite_draw_back) { onExecuteUno(UnoCommand.DRAW_SEND_TO_BACK, emptyMap()) }
            },
        )

        CommandChip(
            command = UnoCommand.IMPRESS_INSERT_MATH,
            label = stringResource(R.string.suite_ole_insert_math),
            enabled = editable,
            onExecuteUno = onExecuteUno,
            leadingIcon = { Icon(Icons.Outlined.Functions, contentDescription = null, modifier = Modifier.size(16.dp)) },
        )
        CommandChip(
            command = UnoCommand.INSERT_OBJECT_CHART,
            label = stringResource(R.string.suite_ole_insert_chart),
            enabled = editable,
            onExecuteUno = onExecuteUno,
            leadingIcon = { Icon(Icons.Outlined.BarChart, contentDescription = null, modifier = Modifier.size(16.dp)) },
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
