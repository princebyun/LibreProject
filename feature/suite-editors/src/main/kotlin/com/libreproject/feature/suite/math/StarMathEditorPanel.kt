package com.libreproject.feature.suite.math

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.StarMathState
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.R

enum class StarMathSymbolCategory(val labelRes: Int) {
    OPERATORS(R.string.suite_math_cat_ops),
    RELATIONS(R.string.suite_math_cat_rel),
    FRACTIONS_POWERS(R.string.suite_math_cat_frac),
    CALCULUS(R.string.suite_math_cat_calc),
    GREEK(R.string.suite_math_cat_greek),
    MATRICES(R.string.suite_math_cat_matrix),
}

data class StarMathSymbolItem(
    val glyph: String,
    val markupToken: String,
    val category: StarMathSymbolCategory,
)

val STARMATH_SYMBOL_CATALOG: List<StarMathSymbolItem> = listOf(
    StarMathSymbolItem("±", "+-", StarMathSymbolCategory.OPERATORS),
    StarMathSymbolItem("·", "cdot", StarMathSymbolCategory.OPERATORS),
    StarMathSymbolItem("×", "times", StarMathSymbolCategory.OPERATORS),
    StarMathSymbolItem("÷", "div", StarMathSymbolCategory.OPERATORS),
    StarMathSymbolItem("∘", "circ", StarMathSymbolCategory.OPERATORS),
    StarMathSymbolItem("=", "=", StarMathSymbolCategory.RELATIONS),
    StarMathSymbolItem("≠", "<>", StarMathSymbolCategory.RELATIONS),
    StarMathSymbolItem("≤", "<=", StarMathSymbolCategory.RELATIONS),
    StarMathSymbolItem("≥", ">=", StarMathSymbolCategory.RELATIONS),
    StarMathSymbolItem("≈", "approx", StarMathSymbolCategory.RELATIONS),
    StarMathSymbolItem("≡", "equiv", StarMathSymbolCategory.RELATIONS),
    StarMathSymbolItem("∈", "in", StarMathSymbolCategory.RELATIONS),
    StarMathSymbolItem("a/b", "{a} over {b}", StarMathSymbolCategory.FRACTIONS_POWERS),
    StarMathSymbolItem("xⁿ", "{x}^{n}", StarMathSymbolCategory.FRACTIONS_POWERS),
    StarMathSymbolItem("xᵢ", "{x}_{i}", StarMathSymbolCategory.FRACTIONS_POWERS),
    StarMathSymbolItem("√x", "sqrt {x}", StarMathSymbolCategory.FRACTIONS_POWERS),
    StarMathSymbolItem("ⁿ√x", "nroot {n} {x}", StarMathSymbolCategory.FRACTIONS_POWERS),
    StarMathSymbolItem("∑", "sum from {i=1} to {n} x_i", StarMathSymbolCategory.CALCULUS),
    StarMathSymbolItem("∏", "prod from {i=1} to {n} x_i", StarMathSymbolCategory.CALCULUS),
    StarMathSymbolItem("∫", "int from {0} to {infinity} f(x) dx", StarMathSymbolCategory.CALCULUS),
    StarMathSymbolItem("lim", "lim from {x -> 0} f(x)", StarMathSymbolCategory.CALCULUS),
    StarMathSymbolItem("∂", "partial", StarMathSymbolCategory.CALCULUS),
    StarMathSymbolItem("∞", "infinity", StarMathSymbolCategory.CALCULUS),
    StarMathSymbolItem("α", "%alpha", StarMathSymbolCategory.GREEK),
    StarMathSymbolItem("β", "%beta", StarMathSymbolCategory.GREEK),
    StarMathSymbolItem("γ", "%gamma", StarMathSymbolCategory.GREEK),
    StarMathSymbolItem("Δ", "%DELTA", StarMathSymbolCategory.GREEK),
    StarMathSymbolItem("θ", "%theta", StarMathSymbolCategory.GREEK),
    StarMathSymbolItem("λ", "%lambda", StarMathSymbolCategory.GREEK),
    StarMathSymbolItem("π", "%pi", StarMathSymbolCategory.GREEK),
    StarMathSymbolItem("σ", "%sigma", StarMathSymbolCategory.GREEK),
    StarMathSymbolItem("Ω", "%OMEGA", StarMathSymbolCategory.GREEK),
    StarMathSymbolItem("[2×2]", "left [ matrix { a # b ## c # d } right ]", StarMathSymbolCategory.MATRICES),
    StarMathSymbolItem("(n k)", "binom {n} {k}", StarMathSymbolCategory.MATRICES),
    StarMathSymbolItem("(…)", "left ( {x} right )", StarMathSymbolCategory.MATRICES),
    StarMathSymbolItem("|x|", "abs {x}", StarMathSymbolCategory.MATRICES),
)

/**
 * Inserts a StarMath markup [token] at [cursorPos] with clean spacing and returns the
 * updated markup text paired with the new cursor index.
 */
fun insertStarMathToken(
    currentMarkup: String,
    cursorPos: Int,
    token: String,
): Pair<String, Int> {
    val cleanToken = token.trim()
    if (cleanToken.isEmpty()) return currentMarkup to cursorPos.coerceIn(0, currentMarkup.length)
    val safeCursor = cursorPos.coerceIn(0, currentMarkup.length)
    val prefix = currentMarkup.substring(0, safeCursor)
    val suffix = currentMarkup.substring(safeCursor)
    val leadSpace = if (prefix.isNotEmpty() && !prefix.last().isWhitespace()) " " else ""
    val trailSpace = if (suffix.isNotEmpty() && !suffix.first().isWhitespace()) " " else ""
    val inserted = "$leadSpace$cleanToken$trailSpace"
    val nextText = prefix + inserted + suffix
    val nextCursor = prefix.length + inserted.length
    return nextText to nextCursor
}

/**
 * Dual-mode `starmath` markup editor + categorized visual symbol palette:
 * - Full mode (`compactInline = false`): used in standalone LibreOffice Math `.odf` workspaces
 * - Inline OLE mode (`compactInline = true`): docked directly inside Writer/Calc/Impress when
 *   editing an embedded Math OLE formula (`EditingContext.EMBEDDED_MATH`) without leaving the screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StarMathEditorPanel(
    state: StarMathState,
    isReadOnly: Boolean,
    compactInline: Boolean,
    onMarkupChange: (String) -> Unit,
    onInsertSymbol: (String) -> Unit,
    onApplyMarkup: (String) -> Unit,
    onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    onExitInlineOle: (() -> Unit)? = null,
    onCursorChange: (Int) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedCategory by remember { mutableStateOf(StarMathSymbolCategory.FRACTIONS_POWERS) }
    val symbols = remember(selectedCategory) {
        STARMATH_SYMBOL_CATALOG.filter { it.category == selectedCategory }
    }
    var markupFieldValue by remember {
        mutableStateOf(
            TextFieldValue(
                text = state.markupText,
                selection = TextRange(state.cursorPosition.coerceIn(0, state.markupText.length)),
            ),
        )
    }
    if (markupFieldValue.text != state.markupText) {
        markupFieldValue = TextFieldValue(
            text = state.markupText,
            selection = TextRange(state.cursorPosition.coerceIn(0, state.markupText.length)),
        )
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = if (compactInline) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        tonalElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Functions,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = stringResource(
                            if (compactInline) R.string.suite_math_inline_badge else R.string.suite_math_editor_title,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                    if (!isReadOnly) {
                        Button(
                            onClick = { onApplyMarkup(state.markupText) },
                            enabled = state.markupText.isNotBlank(),
                        ) {
                            Icon(Icons.Outlined.Check, contentDescription = null)
                            Text(
                                text = stringResource(R.string.suite_math_apply),
                                modifier = Modifier.padding(start = LibreSpacing.xxs),
                            )
                        }
                    }
                    if (compactInline && onExitInlineOle != null) {
                        TextButton(onClick = onExitInlineOle) {
                            Text(stringResource(R.string.suite_ole_exit_edit))
                        }
                    }
                }
            }

            // Category chips
            LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                items(StarMathSymbolCategory.entries, key = { it.name }) { cat ->
                    FilterChip(
                        selected = cat == selectedCategory,
                        onClick = { selectedCategory = cat },
                        label = { Text(stringResource(cat.labelRes)) },
                    )
                }
            }

            // Visual symbol palette
            LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                items(symbols, key = { "${it.category.name}_${it.markupToken}" }) { item ->
                    AssistChip(
                        onClick = { onInsertSymbol(item.markupToken) },
                        enabled = !isReadOnly,
                        label = { Text(text = item.glyph) },
                    )
                }
            }

            // StarMath markup text input (tracks live cursor position so symbol insertion lands at caret)
            OutlinedTextField(
                value = markupFieldValue,
                onValueChange = { next ->
                    val textChanged = next.text != markupFieldValue.text
                    val cursorChanged = next.selection.end != markupFieldValue.selection.end
                    markupFieldValue = next
                    if (textChanged) {
                        onMarkupChange(next.text)
                    }
                    if (textChanged || cursorChanged) {
                        onCursorChange(next.selection.end.coerceIn(0, next.text.length))
                    }
                },
                readOnly = isReadOnly,
                placeholder = { Text(stringResource(R.string.suite_math_markup_hint)) },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                minLines = if (compactInline) 2 else 3,
                maxLines = if (compactInline) 3 else 6,
                modifier = Modifier.fillMaxWidth(),
            )

            if (!compactInline && !isReadOnly) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                ) {
                    FilledTonalButton(onClick = { onExecuteUno(UnoCommand.MATH_CHANGE_FONT, emptyMap()) }) {
                        Text(stringResource(R.string.suite_math_font))
                    }
                    OutlinedButton(onClick = { onExecuteUno(UnoCommand.MATH_CHANGE_FONT_SIZE, emptyMap()) }) {
                        Text(stringResource(R.string.suite_math_size))
                    }
                    OutlinedButton(onClick = { onExecuteUno(UnoCommand.MATH_CHANGE_DISTANCE, emptyMap()) }) {
                        Text(stringResource(R.string.suite_math_spacing))
                    }
                    OutlinedButton(onClick = { onExecuteUno(UnoCommand.MATH_CHANGE_ALIGNMENT, emptyMap()) }) {
                        Text(stringResource(R.string.suite_math_alignment))
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 440)
@Composable
private fun StarMathEditorPanelPreview() {
    LibreTheme {
        StarMathEditorPanel(
            state = StarMathState(markupText = "{-b +- sqrt {b^2 - 4 a c}} over {2 a}"),
            isReadOnly = false,
            compactInline = false,
            onMarkupChange = {},
            onInsertSymbol = {},
            onApplyMarkup = {},
            onExecuteUno = { _, _ -> },
        )
    }
}
