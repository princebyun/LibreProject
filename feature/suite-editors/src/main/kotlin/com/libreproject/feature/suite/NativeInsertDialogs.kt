package com.libreproject.feature.suite

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.libreproject.core.designsystem.LibreFormDialog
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

    /** `example.com:8080/a`: the part before the colon is a host, not a scheme (`tel:1234` has no dot). */
    private val HOST_WITH_PORT = Regex("^(localhost|[^/:@?#]+\\.[^/:@?#]+):\\d{1,5}([/?#].*)?$", RegexOption.IGNORE_CASE)
    private val BLOCKED_SCHEMES = setOf("javascript", "vbscript", "data")

    /**
     * A usable link target, or null. Bare hosts get `https://`, bare e-mail addresses `mailto:`;
     * script and data URLs are refused.
     */
    fun normalizeHyperlinkUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        if (HOST_WITH_PORT.matches(trimmed)) return "https://$trimmed"
        val scheme = SCHEME.find(trimmed)?.value?.dropLast(1)?.lowercase()
        return when {
            scheme != null && scheme in BLOCKED_SCHEMES -> null
            scheme != null -> trimmed
            '@' in trimmed && '/' !in trimmed -> "mailto:$trimmed"
            trimmed.startsWith("//") -> "https:$trimmed"
            else -> "https://$trimmed"
        }
    }

    /**
     * `.uno:SetHyperlink` arguments, or null while they would not do what the user expects. Given no
     * text, the URL doubles as the text, except over selected text, which it would replace: there
     * Writer links the selected words themselves ([linksSelection]) and the others need a text.
     */
    fun hyperlinkArgs(
        text: String,
        url: String,
        hasTextSelection: Boolean = false,
        linksSelection: Boolean = false,
    ): Map<String, UnoArgValue>? {
        val target = normalizeHyperlinkUrl(url) ?: return null
        val label = text.trim().ifEmpty {
            when {
                !hasTextSelection -> url.trim()
                linksSelection -> ""
                else -> return null
            }
        }
        return mapOf(
            "Hyperlink.Text" to UnoArgValue.Str(label),
            "Hyperlink.URL" to UnoArgValue.Str(target),
        )
    }

    /** The number typed into a count field: null while it is empty or below [range], never above it. */
    fun parseCount(raw: String, range: IntRange): Int? =
        raw.filter { it.isDigit() }.take(3).toIntOrNull()?.coerceAtMost(range.last)?.takeIf { it >= range.first }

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
    var columns by rememberSaveable { mutableStateOf<Int?>(NativeInsertCommands.DEFAULT_TABLE_COLUMNS) }
    var rows by rememberSaveable { mutableStateOf<Int?>(NativeInsertCommands.DEFAULT_TABLE_ROWS) }
    LibreFormDialog(
        title = stringResource(R.string.suite_native_table_title),
        confirmLabel = stringResource(R.string.suite_native_insert),
        dismissLabel = stringResource(R.string.suite_calc_dialog_cancel),
        confirmEnabled = columns != null && rows != null,
        onConfirm = confirm@{
            val args = NativeInsertCommands.insertTableArgs(columns ?: return@confirm, rows ?: return@confirm)
            onDismiss()
            onExecuteUno(UnoCommand.INSERT_TABLE, args)
        },
        onDismiss = onDismiss,
    ) {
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
}

/** [value] is null while the field is empty, so a number can be replaced by typing another one. */
@Composable
private fun CountStepper(
    @StringRes labelRes: Int,
    value: Int?,
    range: IntRange,
    onValueChange: (Int?) -> Unit,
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
            onClick = { onValueChange(((value ?: range.first) - 1).coerceIn(range)) },
            enabled = value != null && value > range.first,
        ) {
            Icon(Icons.Outlined.Remove, contentDescription = stringResource(R.string.suite_native_decrease))
        }
        OutlinedTextField(
            value = value?.toString().orEmpty(),
            onValueChange = { raw -> onValueChange(NativeInsertCommands.parseCount(raw, range)) },
            singleLine = true,
            isError = value == null,
            textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.width(76.dp),
        )
        FilledTonalIconButton(
            onClick = { onValueChange(((value ?: 0) + 1).coerceIn(range)) },
            enabled = value == null || value < range.last,
        ) {
            Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.suite_native_increase))
        }
    }
}

/**
 * Link text + URL, sent as `.uno:SetHyperlink` (no desktop hyperlink dialog). Says what happens to
 * [hasTextSelection] text; [linksSelection] documents can link it as it is.
 */
@Composable
fun HyperlinkInsertDialog(
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onDismiss: () -> Unit,
    hasTextSelection: Boolean = false,
    linksSelection: Boolean = false,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    val args = NativeInsertCommands.hyperlinkArgs(text, url, hasTextSelection, linksSelection)
    val showUrlError = url.isNotBlank() && NativeInsertCommands.normalizeHyperlinkUrl(url) == null
    LibreFormDialog(
        title = stringResource(R.string.suite_native_hyperlink_title),
        confirmLabel = stringResource(R.string.suite_native_insert),
        dismissLabel = stringResource(R.string.suite_calc_dialog_cancel),
        confirmEnabled = args != null,
        onConfirm = {
            if (args != null) {
                onDismiss()
                onExecuteUno(UnoCommand.SET_HYPERLINK, args)
            }
        },
        onDismiss = onDismiss,
    ) {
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
            supportingText = if (hasTextSelection) {
                {
                    Text(
                        stringResource(
                            if (linksSelection) {
                                R.string.suite_native_hyperlink_keeps_selection
                            } else {
                                R.string.suite_native_hyperlink_replaces_selection
                            },
                        ),
                    )
                }
            } else {
                null
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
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
    LibreFormDialog(
        title = stringResource(R.string.suite_native_symbol_title),
        confirmLabel = stringResource(R.string.suite_native_insert),
        dismissLabel = stringResource(R.string.suite_calc_dialog_cancel),
        confirmEnabled = custom.isNotEmpty(),
        onConfirm = { insert(custom) },
        onDismiss = onDismiss,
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
    LibreFormDialog(
        title = stringResource(R.string.suite_native_bookmark_title),
        confirmLabel = stringResource(R.string.suite_native_insert),
        dismissLabel = stringResource(R.string.suite_calc_dialog_cancel),
        confirmEnabled = args != null,
        onConfirm = {
            if (args != null) {
                onDismiss()
                onExecuteUno(UnoCommand.INSERT_BOOKMARK, args)
            }
        },
        onDismiss = onDismiss,
    ) {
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
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
