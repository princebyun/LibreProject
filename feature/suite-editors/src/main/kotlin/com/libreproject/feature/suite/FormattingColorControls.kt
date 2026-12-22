package com.libreproject.feature.suite

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FormatLineSpacing
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.LineSpacing
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand

/** A palette entry; [rgb] is `0xRRGGBB`, the name is what TalkBack reads. */
internal data class ColorSwatch(val rgb: Int, @StringRes val nameRes: Int)

internal object ColorPalettes {
    val TEXT = listOf(
        ColorSwatch(0x000000, R.string.suite_color_black),
        ColorSwatch(0x595959, R.string.suite_color_dark_gray),
        ColorSwatch(0xA6A6A6, R.string.suite_color_gray),
        ColorSwatch(0xFFFFFF, R.string.suite_color_white),
        ColorSwatch(0xC00000, R.string.suite_color_dark_red),
        ColorSwatch(0xFF0000, R.string.suite_color_red),
        ColorSwatch(0xF57C00, R.string.suite_color_orange),
        ColorSwatch(0xFFC000, R.string.suite_color_gold),
        ColorSwatch(0x00B050, R.string.suite_color_green),
        ColorSwatch(0x00796B, R.string.suite_color_teal),
        ColorSwatch(0x00B0F0, R.string.suite_color_sky_blue),
        ColorSwatch(0x0070C0, R.string.suite_color_blue),
        ColorSwatch(0x002060, R.string.suite_color_navy),
        ColorSwatch(0x7030A0, R.string.suite_color_purple),
        ColorSwatch(0xC2185B, R.string.suite_color_pink),
        ColorSwatch(0x795548, R.string.suite_color_brown),
    )

    /** Behind text: mostly light, so black text stays readable. */
    val BACKGROUND = listOf(
        ColorSwatch(0xFFFF00, R.string.suite_color_yellow),
        ColorSwatch(0x92D050, R.string.suite_color_light_green),
        ColorSwatch(0x00FFFF, R.string.suite_color_cyan),
        ColorSwatch(0xFFC0CB, R.string.suite_color_pink),
        ColorSwatch(0xFFF2CC, R.string.suite_color_pale_yellow),
        ColorSwatch(0xE2EFDA, R.string.suite_color_pale_green),
        ColorSwatch(0xDDEBF7, R.string.suite_color_pale_blue),
        ColorSwatch(0xFCE4D6, R.string.suite_color_pale_orange),
        ColorSwatch(0xD9D9D9, R.string.suite_color_light_gray),
        ColorSwatch(0xFFC000, R.string.suite_color_gold),
        ColorSwatch(0xFF0000, R.string.suite_color_red),
        ColorSwatch(0x0070C0, R.string.suite_color_blue),
    )

    val SHEET_TAB = listOf(
        ColorSwatch(0xD32F2F, R.string.suite_color_red),
        ColorSwatch(0xF57C00, R.string.suite_color_orange),
        ColorSwatch(0xFBC02D, R.string.suite_color_yellow),
        ColorSwatch(0x388E3C, R.string.suite_color_green),
        ColorSwatch(0x00796B, R.string.suite_color_teal),
        ColorSwatch(0x1976D2, R.string.suite_color_blue),
        ColorSwatch(0x512DA8, R.string.suite_color_purple),
        ColorSwatch(0xC2185B, R.string.suite_color_pink),
    )
}

/** The argument of the color commands, e.g. `Color.Color`; -1 is automatic / no color. */
internal fun colorArgs(command: UnoCommand, rgb: Int?): Map<String, UnoArgValue> =
    mapOf("${command.command.removePrefix(".uno:")}.Color" to UnoArgValue.Int32(rgb ?: -1))

internal fun rgbToColor(rgb: Int): Color = Color(0xFF000000.toInt() or rgb)

/** Rows of four round swatches with 48dp touch targets. */
@Composable
internal fun ColorSwatchGrid(
    swatches: List<ColorSwatch>,
    selectedRgb: Int?,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        swatches.chunked(4).forEach { row ->
            Row {
                row.forEach { swatch ->
                    val isSelected = swatch.rgb == selectedRgb
                    val name = stringResource(swatch.nameRes)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelect(swatch.rgb) },
                            )
                            .semantics { contentDescription = name },
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = rgbToColor(swatch.rgb),
                            border = BorderStroke(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                            ),
                            modifier = Modifier.size(36.dp),
                        ) {}
                    }
                }
            }
        }
    }
}

/** Toolbar button with a strip in the current color; opens [swatches] and a "no color" entry. */
@Composable
internal fun FormattingColorButton(
    command: UnoCommand,
    icon: ImageVector,
    contentDescription: String,
    noColorLabel: String,
    swatches: List<ColorSwatch>,
    currentRgb: Int?,
    enabled: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val apply: (Int?) -> Unit = { rgb ->
        menuOpen = false
        onExecuteUno(command, colorArgs(command, rgb))
    }
    Box {
        IconButton(onClick = { menuOpen = true }, enabled = enabled) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Icon(imageVector = icon, contentDescription = contentDescription, modifier = Modifier.size(20.dp))
                Box(
                    Modifier
                        .size(width = 20.dp, height = 4.dp)
                        .background(currentRgb?.let(::rgbToColor) ?: MaterialTheme.colorScheme.outlineVariant),
                )
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(noColorLabel) },
                trailingIcon = if (currentRgb == null) selectedMark else null,
                onClick = { apply(null) },
            )
            ColorSwatchGrid(
                swatches = swatches,
                selectedRgb = currentRgb,
                onSelect = apply,
                modifier = Modifier.padding(horizontal = LibreSpacing.xs),
            )
        }
    }
}

@Composable
internal fun LineSpacingButton(
    current: LineSpacing?,
    enabled: Boolean,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menuOpen = true }, enabled = enabled) {
            Icon(
                imageVector = Icons.Outlined.FormatLineSpacing,
                contentDescription = stringResource(R.string.suite_fmt_line_spacing),
            )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            LineSpacing.entries.forEach { spacing ->
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                when (spacing) {
                                    LineSpacing.SINGLE -> R.string.suite_fmt_line_spacing_1
                                    LineSpacing.ONE_AND_HALF -> R.string.suite_fmt_line_spacing_15
                                    LineSpacing.DOUBLE -> R.string.suite_fmt_line_spacing_2
                                },
                            ),
                        )
                    },
                    trailingIcon = if (spacing == current) selectedMark else null,
                    onClick = {
                        menuOpen = false
                        onExecuteUno(spacing.command, emptyMap())
                    },
                )
            }
        }
    }
}

private val selectedMark: @Composable () -> Unit = { Icon(Icons.Outlined.Check, contentDescription = null) }
