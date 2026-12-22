package com.libreproject.feature.suite

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand

/**
 * Argument builders for UNO commands that run directly with arguments. The bundled engine has no
 * layout for the matching desktop dialogs (see `UnoCommandPolicy`), so the app collects the values
 * in its own Compose dialogs and sends the finished command.
 */
object NativeInsertCommands {
    const val MAX_TABLE_COLUMNS = 63
    const val MAX_TABLE_ROWS = 500
    const val DEFAULT_TABLE_COLUMNS = 3
    const val DEFAULT_TABLE_ROWS = 3

    /** `.uno:InsertTable` with `Columns`/`Rows`, clamped to what Writer accepts. */
    fun insertTableArgs(columns: Int, rows: Int): Map<String, UnoArgValue> = mapOf(
        "Columns" to UnoArgValue.Int32(columns.coerceIn(1, MAX_TABLE_COLUMNS)),
        "Rows" to UnoArgValue.Int32(rows.coerceIn(1, MAX_TABLE_ROWS)),
    )

    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val BLOCKED_SCHEMES = setOf("javascript", "vbscript", "data")

    /**
     * A usable link target, or null. Bare hosts get `https://`, bare e-mail addresses `mailto:`;
     * script and data URLs are refused.
     */
    fun normalizeHyperlinkUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        val scheme = SCHEME.find(trimmed)?.value?.dropLast(1)?.lowercase()
        return when {
            scheme != null && scheme in BLOCKED_SCHEMES -> null
            scheme != null -> trimmed
            '@' in trimmed && '/' !in trimmed -> "mailto:$trimmed"
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> "https://$trimmed"
        }
    }

    /** `.uno:SetHyperlink` arguments; the URL doubles as the text when none is given. */
    fun hyperlinkArgs(text: String, url: String): Map<String, UnoArgValue>? {
        val target = normalizeHyperlinkUrl(url) ?: return null
        val label = text.trim().ifEmpty { url.trim() }
        return mapOf(
            "Hyperlink.Text" to UnoArgValue.Str(label),
            "Hyperlink.URL" to UnoArgValue.Str(target),
        )
    }

    /** `.uno:InsertSymbol` with `Symbols`. */
    fun symbolArgs(symbols: String): Map<String, UnoArgValue>? =
        symbols.takeIf { it.isNotEmpty() }?.let { mapOf("Symbols" to UnoArgValue.Str(it)) }

    /** Characters Writer refuses in bookmark names. */
    const val FORBIDDEN_BOOKMARK_CHARS = "/\\@:*?\";,.#"

    fun isValidBookmarkName(name: String): Boolean {
        val trimmed = name.trim()
        return trimmed.isNotEmpty() && trimmed.none { it in FORBIDDEN_BOOKMARK_CHARS }
    }

    /** `.uno:InsertBookmark` with `Bookmark`, or null for an empty / forbidden name. */
    fun bookmarkArgs(name: String): Map<String, UnoArgValue>? =
        name.trim().takeIf { isValidBookmarkName(it) }?.let { mapOf("Bookmark" to UnoArgValue.Str(it)) }

    /** Impress AutoLayout ids accepted by `.uno:AssignLayout` (`WhatLayout`), with their labels. */
    val SLIDE_LAYOUTS: List<Pair<Int, Int>> = listOf(
        R.string.suite_native_layout_title_slide to 0,
        R.string.suite_native_layout_title_content to 1,
        R.string.suite_native_layout_title_2content to 3,
        R.string.suite_native_layout_title_only to 19,
        R.string.suite_native_layout_centered_text to 32,
        R.string.suite_native_layout_blank to 20,
    )

    /** `.uno:AssignLayout` with `WhatLayout` (no layouts sidebar deck). */
    fun slideLayoutArgs(autoLayoutId: Int): Map<String, UnoArgValue> =
        mapOf("WhatLayout" to UnoArgValue.Int32(autoLayoutId))

    /** Character groups offered by the special character picker. */
    val SYMBOL_GROUPS: List<Pair<Int, String>> = listOf(
        R.string.suite_native_symbol_group_common to "©®™§¶†‡•…‰′″°±×÷·",
        R.string.suite_native_symbol_group_math to "≠≈≡≤≥∞√∑∏∫∂∆∇∈∉∩∪⊂⊃∀∃¬∧∨",
        R.string.suite_native_symbol_group_arrows to "←→↑↓↔↕⇐⇒⇔⇑⇓↵↩↪",
        R.string.suite_native_symbol_group_currency to "₩$€£¥¢₹₽₺₿",
        R.string.suite_native_symbol_group_greek to "αβγδεζηθικλμνξπρστυφχψωΓΔΘΛΞΠΣΦΨΩ",
        R.string.suite_native_symbol_group_shapes to "★☆●○■□▲△▼▽◆◇♠♣♥♦✓✔✗※〒",
        R.string.suite_native_symbol_group_numbers to "①②③④⑤⑥⑦⑧⑨⑩ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩ½⅓¼¾",
    )
}

/** Rows × columns picker that sends `.uno:InsertTable` with arguments (no desktop table dialog). */
@Composable
fun InsertTableDialog(
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onDismiss: () -> Unit,
) {
    var columns by rememberSaveable { mutableIntStateOf(NativeInsertCommands.DEFAULT_TABLE_COLUMNS) }
    var rows by rememberSaveable { mutableIntStateOf(NativeInsertCommands.DEFAULT_TABLE_ROWS) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.suite_native_table_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm)) {
                CountStepper(
                    labelRes = R.string.suite_native_table_columns,
                    value = columns,
                    range = 1..NativeInsertCommands.MAX_TABLE_COLUMNS,
                    onValueChange = { columns = it },
                )
                CountStepper(
                    labelRes = R.string.suite_native_table_rows,
                    value = rows,
                    range = 1..NativeInsertCommands.MAX_TABLE_ROWS,
                    onValueChange = { rows = it },
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onExecuteUno(UnoCommand.INSERT_TABLE, NativeInsertCommands.insertTableArgs(columns, rows))
                },
            ) { Text(stringResource(R.string.suite_native_insert)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.suite_calc_dialog_cancel)) }
        },
    )
}

@Composable
private fun CountStepper(
    @StringRes labelRes: Int,
    value: Int,
    range: IntRange,
    onValueChange: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        FilledTonalIconButton(
            onClick = { onValueChange((value - 1).coerceIn(range)) },
            enabled = value > range.first,
        ) {
            Icon(Icons.Outlined.Remove, contentDescription = stringResource(R.string.suite_native_decrease))
        }
        OutlinedTextField(
            value = value.toString(),
            onValueChange = { raw ->
                raw.filter { it.isDigit() }.take(3).toIntOrNull()?.let { onValueChange(it.coerceIn(range)) }
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(76.dp),
        )
        FilledTonalIconButton(
            onClick = { onValueChange((value + 1).coerceIn(range)) },
            enabled = value < range.last,
        ) {
            Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.suite_native_increase))
        }
    }
}

/** Link text + URL, sent as `.uno:SetHyperlink` (no desktop hyperlink dialog). */
@Composable
fun HyperlinkInsertDialog(
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    val args = NativeInsertCommands.hyperlinkArgs(text, url)
    val showUrlError = url.isNotBlank() && args == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.suite_native_hyperlink_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.suite_native_hyperlink_url)) },
                    placeholder = { Text("https://") },
                    singleLine = true,
                    isError = showUrlError,
                    supportingText = if (showUrlError) {
                        { Text(stringResource(R.string.suite_native_hyperlink_invalid)) }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.suite_native_hyperlink_text)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = args != null,
                onClick = {
                    val ready = args ?: return@TextButton
                    onDismiss()
                    onExecuteUno(UnoCommand.SET_HYPERLINK, ready)
                },
            ) { Text(stringResource(R.string.suite_native_insert)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.suite_calc_dialog_cancel)) }
        },
    )
}

/** Character grid + free input, sent as `.uno:InsertSymbol` with `Symbols` (no desktop charmap). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpecialCharacterDialog(
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onDismiss: () -> Unit,
) {
    var custom by rememberSaveable { mutableStateOf("") }
    val insert: (String) -> Unit = { symbols ->
        NativeInsertCommands.symbolArgs(symbols)?.let { args ->
            onDismiss()
            onExecuteUno(UnoCommand.INSERT_SYMBOL, args)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.suite_native_symbol_title)) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
            ) {
                NativeInsertCommands.SYMBOL_GROUPS.forEach { (labelRes, chars) ->
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                        verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                    ) {
                        splitSymbols(chars).forEach { symbol ->
                            SymbolCell(symbol = symbol, onClick = { insert(symbol) })
                        }
                    }
                }
                OutlinedTextField(
                    value = custom,
                    onValueChange = { custom = it.take(32) },
                    label = { Text(stringResource(R.string.suite_native_symbol_custom)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = custom.isNotEmpty(), onClick = { insert(custom) }) {
                Text(stringResource(R.string.suite_native_insert))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.suite_calc_dialog_cancel)) }
        },
    )
}

/** One string per code point, so symbols outside the BMP stay whole. */
internal fun splitSymbols(chars: String): List<String> =
    chars.codePoints().toArray().map { String(Character.toChars(it)) }

@Composable
private fun SymbolCell(symbol: String, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .size(40.dp)
            .clickable(role = Role.Button, onClickLabel = symbol, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(text = symbol, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** Bookmark name, sent as `.uno:InsertBookmark` with `Bookmark` (no desktop bookmark dialog). */
@Composable
fun BookmarkInsertDialog(
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    val args = NativeInsertCommands.bookmarkArgs(name)
    val showError = name.isNotBlank() && args == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.suite_native_bookmark_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(64) },
                label = { Text(stringResource(R.string.suite_native_bookmark_name)) },
                singleLine = true,
                isError = showError,
                supportingText = if (showError) {
                    { Text(stringResource(R.string.suite_native_bookmark_invalid)) }
                } else {
                    null
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = LibreSpacing.xxs),
            )
        },
        confirmButton = {
            TextButton(
                enabled = args != null,
                onClick = {
                    val ready = args ?: return@TextButton
                    onDismiss()
                    onExecuteUno(UnoCommand.INSERT_BOOKMARK, ready)
                },
            ) { Text(stringResource(R.string.suite_native_insert)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.suite_calc_dialog_cancel)) }
        },
    )
}
