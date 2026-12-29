package com.libreproject.feature.suite.calc

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.R

/** One sort criterion as typed: [column] letters, blank = unused. */
data class CalcSortKey(val column: String = "", val ascending: Boolean = true)

/** `.uno:DataSort` arguments. The engine takes at most three keys this way. */
object CalcSortCommands {
    const val MAX_KEYS = 3

    private val ADDRESS = Regex("""\$?([A-Za-z]{1,3})\$?\d*(?::\$?([A-Za-z]{1,3})\$?\d*)?""")

    /** 0-based index of the column named [letters], or `null` when there is no such column. */
    fun columnIndex(letters: String): Int? {
        val name = letters.trim().uppercase()
        if (name.length !in 1..3 || name.any { it !in 'A'..'Z' }) return null
        val index = name.fold(0) { value, letter -> value * 26 + (letter - 'A' + 1) } - 1
        return index.takeIf { it <= CalcSpreadsheetState.LAST_COLUMN_INDEX }
    }

    /** Columns of the selected range [address], or `null` for a single cell: the engine then finds the table around it. */
    fun selectedColumns(address: String): IntRange? {
        if (':' !in address) return null
        val (first, last) = ADDRESS.matchEntire(address.trim())?.destructured ?: return null
        val from = columnIndex(first) ?: return null
        val to = columnIndex(last) ?: return null
        return minOf(from, to)..maxOf(from, to)
    }

    /** The column of the first cell of [address], as letters. */
    fun firstColumn(address: String): String = ADDRESS.matchEntire(address.trim())?.groupValues?.get(1)?.uppercase().orEmpty()

    /**
     * `null` while [keys] name no column, one twice, or one outside [columns] (which the engine would
     * read beyond the sorted cells for). `Col1`… count from column A of the sheet, not of the selection.
     */
    fun args(keys: List<CalcSortKey>, hasHeader: Boolean?, columns: IntRange?): Map<String, UnoArgValue>? {
        val used = keys.filter { it.column.isNotBlank() }.map { (columnIndex(it.column) ?: return null) to it.ascending }
        if (used.isEmpty() || used.size > MAX_KEYS) return null
        if (used.distinctBy { it.first }.size != used.size) return null
        if (columns != null && used.any { it.first !in columns }) return null
        return buildMap {
            put("ByRows", UnoArgValue.Bool(true))
            if (hasHeader != null) put("HasHeader", UnoArgValue.Bool(hasHeader))
            used.forEachIndexed { index, (column, ascending) ->
                put("Col${index + 1}", UnoArgValue.Int32(column + 1))
                put("Ascending${index + 1}", UnoArgValue.Bool(ascending))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalcSortDialog(
    selectedAddress: String,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onDismiss: () -> Unit,
) {
    val columns = remember(selectedAddress) { CalcSortCommands.selectedColumns(selectedAddress) }
    val keys = remember {
        mutableStateListOf(CalcSortKey(CalcSortCommands.firstColumn(selectedAddress)), CalcSortKey(), CalcSortKey())
    }
    var hasHeader by remember { mutableStateOf<Boolean?>(null) }
    val args = CalcSortCommands.args(keys, hasHeader, columns)

    LibreFormDialog(
        title = stringResource(R.string.suite_calc_sort_title),
        confirmLabel = stringResource(R.string.suite_calc_sort_confirm),
        dismissLabel = stringResource(R.string.suite_calc_dialog_cancel),
        confirmEnabled = args != null,
        onConfirm = confirm@{
            val sortArgs = args ?: return@confirm
            onDismiss()
            onExecuteUno(UnoCommand.CALC_DATA_SORT, sortArgs)
        },
        onDismiss = onDismiss,
    ) {
        Text(
            text = if (columns == null) {
                stringResource(R.string.suite_calc_sort_area_table)
            } else {
                stringResource(R.string.suite_calc_sort_area_range, selectedAddress)
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        keys.forEachIndexed { index, key ->
            SortKeyRow(SORT_KEY_LABELS[index], key, columns, onChange = { keys[index] = it })
        }
        Text(stringResource(R.string.suite_calc_sort_header), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
            HEADER_OPTIONS.forEach { (labelRes, value) ->
                FilterChip(selected = hasHeader == value, onClick = { hasHeader = value }, label = { Text(stringResource(labelRes)) })
            }
        }
    }
}

@Composable
private fun SortKeyRow(@StringRes labelRes: Int, key: CalcSortKey, columns: IntRange?, onChange: (CalcSortKey) -> Unit) {
    val index = CalcSortCommands.columnIndex(key.column)
    val field: @Composable (Modifier) -> Unit = { modifier ->
        OutlinedTextField(
            value = key.column,
            onValueChange = { onChange(key.copy(column = it.trim().take(3).uppercase())) },
            label = { Text(stringResource(labelRes)) },
            isError = key.column.isNotBlank() && (index == null || (columns != null && index !in columns)),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            singleLine = true,
            modifier = modifier,
        )
    }
    val directions: @Composable () -> Unit = {
        FilterChip(
            selected = key.ascending,
            onClick = { onChange(key.copy(ascending = true)) },
            label = { Text(stringResource(R.string.suite_calc_sort_ascending_short)) },
        )
        FilterChip(
            selected = !key.ascending,
            onClick = { onChange(key.copy(ascending = false)) },
            label = { Text(stringResource(R.string.suite_calc_sort_descending_short)) },
        )
    }
    if (LocalDensity.current.fontScale >= LARGE_TEXT_SCALE) {
        // Beside the field, chips this large would leave it no room.
        Column(modifier = Modifier.fillMaxWidth()) {
            field(Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) { directions() }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            field(Modifier.weight(1f))
            directions()
        }
    }
}

private const val LARGE_TEXT_SCALE = 1.3f

private val SORT_KEY_LABELS =
    listOf(R.string.suite_calc_sort_key_first, R.string.suite_calc_sort_key_second, R.string.suite_calc_sort_key_third)

private val HEADER_OPTIONS = listOf(
    R.string.suite_calc_sort_header_auto to null,
    R.string.suite_calc_sort_header_yes to true,
    R.string.suite_calc_sort_header_no to false,
)

@Preview
@Composable
private fun CalcSortDialogPreview() {
    LibreTheme { CalcSortDialog(selectedAddress = "B2:E20", onExecuteUno = { _, _ -> }, onDismiss = {}) }
}
