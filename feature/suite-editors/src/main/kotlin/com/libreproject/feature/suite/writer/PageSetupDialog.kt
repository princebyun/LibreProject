package com.libreproject.feature.suite.writer

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.R

/** Portrait dimensions in 1/100 mm, the unit the engine takes them in. */
enum class PaperSize(@StringRes val labelRes: Int, val width: Int, val height: Int) {
    A3(R.string.suite_page_size_a3, 29_700, 42_000),
    A4(R.string.suite_page_size_a4, 21_000, 29_700),
    A5(R.string.suite_page_size_a5, 14_800, 21_000),
    B4(R.string.suite_page_size_b4, 25_700, 36_400),
    B5(R.string.suite_page_size_b5, 18_200, 25_700),
    LETTER(R.string.suite_page_size_letter, 21_590, 27_940),
    LEGAL(R.string.suite_page_size_legal, 21_590, 35_560),
}

/** In 1/100 mm. */
data class PageMargins(val top: Int, val bottom: Int, val left: Int, val right: Int) {
    constructor(all: Int) : this(all, all, all, all)
}

/** Writer page setup. Every command changes the page style at the cursor, so all pages of that style. */
object PageSetupCommands {
    /** What must stay free between two opposite margins. */
    private const val MIN_BODY = 1_000

    val NARROW = PageMargins(1_270)
    val NORMAL = PageMargins(2_000)
    val WIDE = PageMargins(3_000)

    /** Millimetres as typed (`12.7` or `12,7`) in 1/100 mm, or `null` when that is no margin. */
    fun parseMillimetres(raw: String): Int? {
        val millimetres = raw.trim().replace(',', '.').toFloatOrNull() ?: return null
        return Math.round(millimetres * 100).takeIf { millimetres.isFinite() && millimetres in 0f..200f }
    }

    /**
     * Whether text still fits between [margins]. The engine reports no page size, so while the paper
     * stays as it is ([size] null) the margins have to fit the smallest one offered.
     */
    fun fits(margins: PageMargins, size: PaperSize?, landscape: Boolean): Boolean {
        val paper = size ?: PaperSize.A5
        val turned = landscape && size != null
        val width = if (turned) paper.height else paper.width
        val height = if (turned) paper.width else paper.height
        return margins.left + margins.right <= width - MIN_BODY && margins.top + margins.bottom <= height - MIN_BODY
    }

    /** In the order to run them: turning the page swaps its sides, so the size comes after it. `null` = leave as it is. */
    fun commands(
        landscape: Boolean?,
        currentLandscape: Boolean?,
        size: PaperSize?,
        margins: PageMargins?,
    ): List<Pair<UnoCommand, Map<String, UnoArgValue>>> = buildList {
        if (landscape != null && landscape != currentLandscape) {
            add(UnoCommand.PAGE_ORIENTATION to mapOf("isLandscape" to UnoArgValue.Bool(landscape)))
        }
        if (size != null) {
            val turned = landscape ?: currentLandscape ?: false
            add(
                UnoCommand.PAGE_SIZE to mapOf(
                    "AttributePageSize.Width" to UnoArgValue.Int32(if (turned) size.height else size.width),
                    "AttributePageSize.Height" to UnoArgValue.Int32(if (turned) size.width else size.height),
                ),
            )
        }
        if (margins != null) {
            // The engine takes a missing side as 0, so both always go together.
            add(
                UnoCommand.PAGE_LEFT_RIGHT_MARGIN to mapOf(
                    "Page.Left" to UnoArgValue.Int32(margins.left),
                    "Page.Right" to UnoArgValue.Int32(margins.right),
                ),
            )
            add(
                UnoCommand.PAGE_TOP_BOTTOM_MARGIN to mapOf(
                    "Page.Upper" to UnoArgValue.Int32(margins.top),
                    "Page.Lower" to UnoArgValue.Int32(margins.bottom),
                ),
            )
        }
    }
}

private enum class MarginChoice(@StringRes val labelRes: Int, val margins: PageMargins?) {
    KEEP(R.string.suite_page_keep, null),
    NARROW(R.string.suite_page_margin_narrow, PageSetupCommands.NARROW),
    NORMAL(R.string.suite_page_margin_normal, PageSetupCommands.NORMAL),
    WIDE(R.string.suite_page_margin_wide, PageSetupCommands.WIDE),
    CUSTOM(R.string.suite_page_margin_custom, null),
}

/** [currentLandscape] is `null` until the engine reported the orientation of the page. */
@Composable
fun PageSetupDialog(
    currentLandscape: Boolean?,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onDismiss: () -> Unit,
) {
    var landscape by remember { mutableStateOf(currentLandscape) }
    var size by remember { mutableStateOf<PaperSize?>(null) }
    var marginChoice by remember { mutableStateOf(MarginChoice.KEEP) }
    val typed = remember { mutableStateListOf("20", "20", "20", "20") }

    val margins = if (marginChoice == MarginChoice.CUSTOM) {
        val sides = typed.mapNotNull(PageSetupCommands::parseMillimetres)
        if (sides.size == typed.size) PageMargins(sides[0], sides[1], sides[2], sides[3]) else null
    } else {
        marginChoice.margins
    }
    val marginsFit = when {
        marginChoice == MarginChoice.KEEP -> true
        margins == null -> false
        else -> PageSetupCommands.fits(margins, size, landscape ?: false)
    }
    val commands = PageSetupCommands.commands(landscape, currentLandscape, size, margins)

    LibreFormDialog(
        title = stringResource(R.string.suite_page_title),
        confirmLabel = stringResource(R.string.suite_page_apply),
        dismissLabel = stringResource(R.string.suite_calc_dialog_cancel),
        confirmEnabled = marginsFit && commands.isNotEmpty(),
        onConfirm = {
            onDismiss()
            commands.forEach { (command, args) -> onExecuteUno(command, args) }
        },
        onDismiss = onDismiss,
    ) {
        Text(stringResource(R.string.suite_page_scope), style = MaterialTheme.typography.bodyMedium)

        ChoiceGroup(R.string.suite_page_orientation) {
            Choice(R.string.suite_page_portrait, landscape == false) { landscape = false }
            Choice(R.string.suite_page_landscape, landscape == true) { landscape = true }
        }
        ChoiceGroup(R.string.suite_page_size) {
            Choice(R.string.suite_page_keep, size == null) { size = null }
            PaperSize.entries.forEach { paper -> Choice(paper.labelRes, size == paper) { size = paper } }
        }
        ChoiceGroup(R.string.suite_page_margins) {
            MarginChoice.entries.forEach { choice -> Choice(choice.labelRes, marginChoice == choice) { marginChoice = choice } }
        }
        if (marginChoice == MarginChoice.CUSTOM) {
            MARGIN_LABELS.chunked(2).forEachIndexed { row, labels ->
                Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                    labels.forEachIndexed { column, labelRes ->
                        val index = row * 2 + column
                        OutlinedTextField(
                            value = typed[index],
                            onValueChange = { typed[index] = it.take(6) },
                            label = { Text(stringResource(labelRes)) },
                            isError = PageSetupCommands.parseMillimetres(typed[index]) == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
        if (!marginsFit) {
            Text(
                text = stringResource(R.string.suite_page_margins_too_wide),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private val MARGIN_LABELS = listOf(
    R.string.suite_page_margin_top,
    R.string.suite_page_margin_bottom,
    R.string.suite_page_margin_left,
    R.string.suite_page_margin_right,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceGroup(@StringRes labelRes: Int, choices: @Composable () -> Unit) {
    Text(stringResource(labelRes), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) { choices() }
}

@Composable
private fun Choice(@StringRes labelRes: Int, selected: Boolean, onSelect: () -> Unit) {
    FilterChip(selected = selected, onClick = onSelect, label = { Text(stringResource(labelRes)) })
}

@Preview
@Composable
private fun PageSetupDialogPreview() {
    LibreTheme { PageSetupDialog(currentLandscape = false, onExecuteUno = { _, _ -> }, onDismiss = {}) }
}
