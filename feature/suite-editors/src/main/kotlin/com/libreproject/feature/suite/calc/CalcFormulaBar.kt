package com.libreproject.feature.suite.calc

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Functions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreFormDialog
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.feature.suite.R

enum class CalcFunctionCategory(val labelRes: Int) {
    ALL(R.string.suite_calc_fx_cat_all),
    MATH(R.string.suite_calc_fx_cat_math),
    STATISTICAL(R.string.suite_calc_fx_cat_stats),
    LOGICAL(R.string.suite_calc_fx_cat_logical),
    LOOKUP(R.string.suite_calc_fx_cat_lookup),
    TEXT(R.string.suite_calc_fx_cat_text),
    DATE(R.string.suite_calc_fx_cat_date),
}

data class CalcFunctionSpec(
    val name: String,
    val signature: String,
    val category: CalcFunctionCategory,
    @StringRes val descriptionRes: Int,
)

val CALC_FUNCTION_CATALOG: List<CalcFunctionSpec> = listOf(
    CalcFunctionSpec("SUM", "SUM(number1; number2; ...)", CalcFunctionCategory.MATH, R.string.suite_calc_fx_desc_sum),
    CalcFunctionSpec("SUMIF", "SUMIF(range; criteria; [sum_range])", CalcFunctionCategory.MATH, R.string.suite_calc_fx_desc_sumif),
    CalcFunctionSpec("SUMIFS", "SUMIFS(sum_range; criteria_range1; criteria1; ...)", CalcFunctionCategory.MATH, R.string.suite_calc_fx_desc_sumifs),
    CalcFunctionSpec("ROUND", "ROUND(number; count)", CalcFunctionCategory.MATH, R.string.suite_calc_fx_desc_round),
    CalcFunctionSpec("PRODUCT", "PRODUCT(number1; number2; ...)", CalcFunctionCategory.MATH, R.string.suite_calc_fx_desc_product),
    CalcFunctionSpec("ABS", "ABS(number)", CalcFunctionCategory.MATH, R.string.suite_calc_fx_desc_abs),
    CalcFunctionSpec("AVERAGE", "AVERAGE(number1; number2; ...)", CalcFunctionCategory.STATISTICAL, R.string.suite_calc_fx_desc_average),
    CalcFunctionSpec("COUNT", "COUNT(value1; value2; ...)", CalcFunctionCategory.STATISTICAL, R.string.suite_calc_fx_desc_count),
    CalcFunctionSpec("COUNTA", "COUNTA(value1; value2; ...)", CalcFunctionCategory.STATISTICAL, R.string.suite_calc_fx_desc_counta),
    CalcFunctionSpec("COUNTIF", "COUNTIF(range; criteria)", CalcFunctionCategory.STATISTICAL, R.string.suite_calc_fx_desc_countif),
    CalcFunctionSpec("MIN", "MIN(number1; number2; ...)", CalcFunctionCategory.STATISTICAL, R.string.suite_calc_fx_desc_min),
    CalcFunctionSpec("MAX", "MAX(number1; number2; ...)", CalcFunctionCategory.STATISTICAL, R.string.suite_calc_fx_desc_max),
    CalcFunctionSpec("IF", "IF(test; then_value; otherwise_value)", CalcFunctionCategory.LOGICAL, R.string.suite_calc_fx_desc_if),
    CalcFunctionSpec("IFS", "IFS(test1; value1; test2; value2; ...)", CalcFunctionCategory.LOGICAL, R.string.suite_calc_fx_desc_ifs),
    CalcFunctionSpec("IFERROR", "IFERROR(value; value_if_error)", CalcFunctionCategory.LOGICAL, R.string.suite_calc_fx_desc_iferror),
    CalcFunctionSpec("AND", "AND(logical1; logical2; ...)", CalcFunctionCategory.LOGICAL, R.string.suite_calc_fx_desc_and),
    CalcFunctionSpec("OR", "OR(logical1; logical2; ...)", CalcFunctionCategory.LOGICAL, R.string.suite_calc_fx_desc_or),
    CalcFunctionSpec("VLOOKUP", "VLOOKUP(criterion; array; index; [sorted])", CalcFunctionCategory.LOOKUP, R.string.suite_calc_fx_desc_vlookup),
    CalcFunctionSpec("XLOOKUP", "XLOOKUP(criterion; search_array; result_array; [if_not_found])", CalcFunctionCategory.LOOKUP, R.string.suite_calc_fx_desc_xlookup),
    CalcFunctionSpec("INDEX", "INDEX(reference; row; [column])", CalcFunctionCategory.LOOKUP, R.string.suite_calc_fx_desc_index),
    CalcFunctionSpec("MATCH", "MATCH(criterion; lookup_array; [type])", CalcFunctionCategory.LOOKUP, R.string.suite_calc_fx_desc_match),
    CalcFunctionSpec("CONCAT", "CONCAT(text1; text2; ...)", CalcFunctionCategory.TEXT, R.string.suite_calc_fx_desc_concat),
    CalcFunctionSpec("TEXT", "TEXT(number; format)", CalcFunctionCategory.TEXT, R.string.suite_calc_fx_desc_text),
    CalcFunctionSpec("LEFT", "LEFT(text; [number])", CalcFunctionCategory.TEXT, R.string.suite_calc_fx_desc_left),
    CalcFunctionSpec("TODAY", "TODAY()", CalcFunctionCategory.DATE, R.string.suite_calc_fx_desc_today),
    CalcFunctionSpec("NOW", "NOW()", CalcFunctionCategory.DATE, R.string.suite_calc_fx_desc_now),
)

/**
 * Pure formula builder helper that inserts [functionName] cleanly into an empty
 * or in-progress Calc formula expression, at [cursor] when it stands inside a formula.
 */
fun insertFunctionIntoFormula(
    currentFormula: String,
    functionName: String,
    cursor: Int = currentFormula.length,
): String {
    val cleanName = functionName.trim().uppercase()
    if (cleanName.isEmpty()) return currentFormula
    val trimmed = currentFormula.trim()
    return when {
        trimmed.isEmpty() -> "=$cleanName("
        trimmed.startsWith("=") -> {
            // Never in front of the "=", which would no longer start a formula.
            val at = cursor.coerceIn(currentFormula.indexOf('=') + 1, currentFormula.length)
            val before = currentFormula.substring(0, at)
            val joined = if (before.trimEnd().last() in FORMULA_FUNCTION_PREFIX_CHARS) before else "${before.trimEnd()}+"
            "$joined$cleanName(${currentFormula.substring(at)}"
        }
        else -> "=$cleanName($trimmed)"
    }
}

internal val FORMULA_FUNCTION_PREFIX_CHARS = setOf(
    '=', '+', '-', '*', '/', '^', '&', '(', ';', ',', '<', '>', ':',
)

/**
 * Syncs the formula bar's [TextFieldValue] with externally mutated [stateText] (e.g. inserting a
 * template via the Function Wizard or switching cells) so the caret moves to the end of the
 * inserted text instead of staying stale at index 0. Any other new text puts it at the end.
 */
internal fun reconcileFormulaFieldValue(
    current: TextFieldValue,
    stateText: String,
    /** Where a tapped address ends; the texts alone do not tell when it replaced another. */
    pickedEnd: Int? = null,
): TextFieldValue = if (current.text == stateText) {
    current
} else {
    val kept = current.text
    val prefix = kept.commonPrefixWith(stateText).length
    val suffix = kept.drop(prefix).commonSuffixWith(stateText.drop(prefix)).length
    val isInsertion = kept.isNotEmpty() && prefix + suffix == kept.length
    val caret = pickedEnd ?: if (isInsertion) stateText.length - suffix else stateText.length
    TextFieldValue(text = stateText, selection = TextRange(caret.coerceIn(0, stateText.length)))
}

/**
 * WindowSizeClass-adaptive Calc Formula Bar (ARCHITECTURE.md Section 6.2):
 * - Compact: IME-sticky single-line strip above the soft keyboard
 * - Medium: Top-docked formula bar + fx Function Wizard + AutoSum
 * - Expanded: Top-docked multi-line expandable formula bar + interactive Name Box dropdown
 */
@Composable
fun CalcFormulaBar(
    calcState: CalcSpreadsheetState,
    isCompact: Boolean,
    isExpanded: Boolean,
    isReadOnly: Boolean,
    onFormulaInputChange: (text: String, cursor: Int) -> Unit,
    onFormulaCursorChange: (Int) -> Unit,
    onCommitFormula: (String) -> Unit,
    onCancelFormula: () -> Unit,
    onNavigateAddress: (String) -> Unit,
    onOpenFunctionWizard: (formulaCursor: Int) -> Unit,
    onAutoSum: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var multilineExpanded by rememberSaveable { mutableStateOf(false) }
    var nameBoxMenuExpanded by remember { mutableStateOf(false) }
    var showGoTo by rememberSaveable { mutableStateOf(false) }
    if (showGoTo) {
        GoToAddressDialog(onNavigateAddress = onNavigateAddress, onDismiss = { showGoTo = false })
    }
    var draftAddress by remember(calcState.activeAddressLabel) {
        mutableStateOf(calcState.activeAddressLabel)
    }
    var formulaFieldValue by remember {
        mutableStateOf(
            TextFieldValue(
                text = calcState.formulaInputText,
                selection = TextRange(calcState.formulaInputText.length),
            ),
        )
    }
    LaunchedEffect(calcState.formulaInputText) {
        formulaFieldValue = reconcileFormulaFieldValue(
            current = formulaFieldValue,
            stateText = calcState.formulaInputText,
            pickedEnd = calcState.formulaCursor.takeIf { calcState.isFormulaEditing && calcState.pickedReferenceStart != null },
        )
    }

    // Tablets use 40dp touch targets here so the bar stays one slim row under the toolbar; phones
    // keep the 48dp minimum (the bar sits on the keyboard and is used one-handed).
    val minTouchTarget = if (isCompact) LocalMinimumInteractiveComponentSize.current else 40.dp
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 2.dp,
    ) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides minTouchTarget) {
            Column {
                val suggestions = if (isReadOnly || !calcState.isFormulaEditing) {
                    emptyList()
                } else {
                    remember(formulaFieldValue.text, formulaFieldValue.selection) {
                        CalcFunctionSuggestions.forField(formulaFieldValue)
                    }
                }
                if (suggestions.isNotEmpty()) {
                    CalcFunctionSuggestionRow(suggestions) { function ->
                        val completed = CalcFunctionSuggestions.complete(formulaFieldValue, function)
                        formulaFieldValue = completed
                        onFormulaInputChange(completed.text, completed.selection.end)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    if (isExpanded) {
                        Box {
                            val nameBoxInteraction = remember { MutableInteractionSource() }
                            val nameBoxStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            BasicTextField(
                                value = draftAddress,
                                onValueChange = { draftAddress = it.uppercase() },
                                singleLine = true,
                                textStyle = nameBoxStyle,
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                interactionSource = nameBoxInteraction,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(
                                    onGo = {
                                        val target = draftAddress.trim()
                                        if (target.isNotEmpty()) onNavigateAddress(target)
                                    },
                                ),
                                modifier = Modifier
                                    .width(124.dp)
                                    .heightIn(min = DENSE_FIELD_HEIGHT),
                                decorationBox = { innerTextField ->
                                    DenseOutlinedDecoration(
                                        text = draftAddress,
                                        innerTextField = innerTextField,
                                        singleLine = true,
                                        interactionSource = nameBoxInteraction,
                                        placeholder = stringResource(R.string.suite_calc_name_box_hint),
                                        placeholderStyle = nameBoxStyle,
                                        trailingIcon = {
                                            val nameBoxDesc = stringResource(R.string.suite_calc_name_box_desc)
                                            Icon(
                                                imageVector = Icons.Outlined.ArrowDropDown,
                                                contentDescription = nameBoxDesc,
                                                modifier = Modifier
                                                    .size(24.dp)
                                                    .clickable(role = Role.Button, onClickLabel = nameBoxDesc) {
                                                        nameBoxMenuExpanded = true
                                                    },
                                            )
                                        },
                                    )
                                },
                            )
                            DropdownMenu(
                                expanded = nameBoxMenuExpanded,
                                onDismissRequest = { nameBoxMenuExpanded = false },
                            ) {
                                calcState.namedRanges.forEach { rangeName ->
                                    DropdownMenuItem(
                                        text = { Text(text = rangeName, fontFamily = FontFamily.Monospace) },
                                        onClick = {
                                            nameBoxMenuExpanded = false
                                            draftAddress = rangeName
                                            onNavigateAddress(rangeName)
                                        },
                                    )
                                }
                            }
                        }
                    } else {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.clickable { nameBoxMenuExpanded = true },
                        ) {
                            Box(modifier = Modifier.padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs)) {
                                Text(
                                    text = calcState.activeAddressLabel.ifBlank { "A1" },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                DropdownMenu(
                                    expanded = nameBoxMenuExpanded,
                                    onDismissRequest = { nameBoxMenuExpanded = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.suite_calc_go_to_item)) },
                                        onClick = {
                                            nameBoxMenuExpanded = false
                                            showGoTo = true
                                        },
                                    )
                                    // No room for the button the wide bar has.
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (multilineExpanded) R.string.suite_calc_formula_collapse_item else R.string.suite_calc_formula_expand_item,
                                                ),
                                            )
                                        },
                                        onClick = {
                                            nameBoxMenuExpanded = false
                                            multilineExpanded = !multilineExpanded
                                        },
                                    )
                                    calcState.namedRanges.forEach { rangeName ->
                                        DropdownMenuItem(
                                            text = { Text(text = rangeName, fontFamily = FontFamily.Monospace) },
                                            onClick = {
                                                nameBoxMenuExpanded = false
                                                onNavigateAddress(rangeName)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (!isReadOnly) {
                        TextButton(onClick = { onOpenFunctionWizard(formulaFieldValue.selection.end) }) {
                            Text(
                                text = stringResource(R.string.suite_calc_fx_button),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        if (!isCompact) {
                            IconButton(onClick = onAutoSum) {
                                Icon(
                                    imageVector = Icons.Outlined.Functions,
                                    contentDescription = stringResource(R.string.suite_calc_autosum_desc),
                                )
                            }
                        }
                    }

                    val multiline = multilineExpanded
                    val formulaInteraction = remember { MutableInteractionSource() }
                    val focusManager = LocalFocusManager.current
                    val keyboardController = LocalSoftwareKeyboardController.current
                    val formulaStyle = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    BasicTextField(
                        value = formulaFieldValue,
                        onValueChange = { next ->
                            val previous = formulaFieldValue
                            formulaFieldValue = next
                            when {
                                next.text != previous.text -> onFormulaInputChange(next.text, next.selection.end)
                                next.selection != previous.selection -> onFormulaCursorChange(next.selection.end)
                            }
                        },
                        readOnly = isReadOnly,
                        textStyle = formulaStyle,
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        interactionSource = formulaInteraction,
                        singleLine = !multiline,
                        minLines = if (multiline) 3 else 1,
                        maxLines = if (multiline) 5 else 1,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (!isReadOnly && (calcState.isFormulaEditing || formulaFieldValue.text != calcState.engineFormulaText)) {
                                    onCommitFormula(formulaFieldValue.text)
                                }
                                focusManager.clearFocus()
                                keyboardController?.hide()
                            },
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = DENSE_FIELD_HEIGHT),
                        decorationBox = { innerTextField ->
                            DenseOutlinedDecoration(
                                text = formulaFieldValue.text,
                                innerTextField = innerTextField,
                                singleLine = !multiline,
                                interactionSource = formulaInteraction,
                                placeholder = stringResource(R.string.suite_calc_formula_placeholder),
                                placeholderStyle = formulaStyle,
                            )
                        },
                    )

                    if (!isReadOnly && (calcState.isFormulaEditing || calcState.formulaInputText != calcState.engineFormulaText)) {
                        IconButton(onClick = onCancelFormula) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = stringResource(R.string.suite_calc_formula_cancel),
                                tint = MaterialTheme.colorScheme.error,
                            )
                        }
                        IconButton(onClick = { onCommitFormula(calcState.formulaInputText) }) {
                            Icon(
                                imageVector = Icons.Outlined.Check,
                                contentDescription = stringResource(R.string.suite_calc_formula_commit),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }

                    if (isExpanded) {
                        IconButton(onClick = { multilineExpanded = !multilineExpanded }) {
                            Icon(
                                imageVector = if (multilineExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = stringResource(R.string.suite_calc_formula_expand),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Typing an address where the bar has no room for a name box. */
@Composable
private fun GoToAddressDialog(onNavigateAddress: (String) -> Unit, onDismiss: () -> Unit) {
    var address by rememberSaveable { mutableStateOf("") }
    val go = {
        if (address.isNotBlank()) {
            onDismiss()
            onNavigateAddress(address.trim())
        }
    }
    LibreFormDialog(
        title = stringResource(R.string.suite_calc_go_to_title),
        confirmLabel = stringResource(R.string.suite_calc_go_to_confirm),
        dismissLabel = stringResource(R.string.suite_calc_dialog_cancel),
        confirmEnabled = address.isNotBlank(),
        onConfirm = go,
        onDismiss = onDismiss,
    ) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text(stringResource(R.string.suite_calc_go_to_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { go() }),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Height of the dense formula / name box fields (an OutlinedTextField is 56dp). */
private val DENSE_FIELD_HEIGHT = 40.dp

/** Outlined-field look for a [BasicTextField] with tighter padding than OutlinedTextField allows. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DenseOutlinedDecoration(
    text: String,
    innerTextField: @Composable () -> Unit,
    singleLine: Boolean,
    interactionSource: MutableInteractionSource,
    placeholder: String,
    placeholderStyle: TextStyle,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    val colors = OutlinedTextFieldDefaults.colors()
    OutlinedTextFieldDefaults.DecorationBox(
        value = text,
        innerTextField = innerTextField,
        enabled = true,
        singleLine = singleLine,
        visualTransformation = VisualTransformation.None,
        interactionSource = interactionSource,
        placeholder = {
            Text(
                text = placeholder,
                style = placeholderStyle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingIcon = trailingIcon,
        colors = colors,
        contentPadding = OutlinedTextFieldDefaults.contentPadding(
            start = LibreSpacing.sm,
            top = LibreSpacing.xs,
            end = LibreSpacing.sm,
            bottom = LibreSpacing.xs,
        ),
        container = {
            OutlinedTextFieldDefaults.Container(
                enabled = true,
                isError = false,
                interactionSource = interactionSource,
                colors = colors,
            )
        },
    )
}

/**
 * Searchable Calc Function Wizard sheet inserting function templates into the formula bar.
 * (The desktop `.uno:FunctionDialog` has no bundled layout, so this sheet is the only wizard.)
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalcFunctionWizardSheet(
    onSelectFunction: (CalcFunctionSpec) -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(CalcFunctionCategory.ALL) }
    val resources = LocalContext.current.resources

    val filtered = remember(query, selectedCategory, resources) {
        val needle = query.trim().lowercase()
        CALC_FUNCTION_CATALOG.filter { spec ->
            val catOk = selectedCategory == CalcFunctionCategory.ALL || spec.category == selectedCategory
            val queryOk = needle.isEmpty() ||
                spec.name.lowercase().contains(needle) ||
                resources.getString(spec.descriptionRes).lowercase().contains(needle)
            catOk && queryOk
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.md)
                .padding(bottom = LibreSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            Text(
                text = stringResource(R.string.suite_calc_fx_wizard_title),
                style = MaterialTheme.typography.titleMedium,
            )

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(stringResource(R.string.suite_calc_fx_search_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            LazyRow(horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                items(CalcFunctionCategory.entries, key = { it.name }) { category ->
                    FilterChip(
                        selected = category == selectedCategory,
                        onClick = { selectedCategory = category },
                        label = { Text(stringResource(category.labelRes)) },
                    )
                }
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
            ) {
                items(filtered, key = { it.name }) { spec ->
                    ListItem(
                        headlineContent = {
                            Text(
                                text = spec.signature,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                            )
                        },
                        supportingContent = { Text(text = stringResource(spec.descriptionRes)) },
                        modifier = Modifier.clickable {
                            onSelectFunction(spec)
                            onDismiss()
                        },
                    )
                    HorizontalDivider()
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Button(onClick = onDismiss) {
                    Text(stringResource(R.string.suite_calc_dialog_cancel))
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 412)
@Composable
private fun CalcFormulaBarCompactPreview() {
    LibreTheme {
        CalcFormulaBar(
            calcState = CalcSpreadsheetState(
                activeAddressLabel = "C12",
                formulaInputText = "=SUM(C2:C11)",
                engineFormulaText = "=SUM(C2:C10)",
                isFormulaEditing = true,
            ),
            isCompact = true,
            isExpanded = false,
            isReadOnly = false,
            onFormulaInputChange = { _, _ -> },
            onFormulaCursorChange = {},
            onCommitFormula = {},
            onCancelFormula = {},
            onNavigateAddress = {},
            onOpenFunctionWizard = {},
            onAutoSum = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 960)
@Composable
private fun CalcFormulaBarExpandedPreview() {
    LibreTheme {
        CalcFormulaBar(
            calcState = CalcSpreadsheetState(
                activeAddressLabel = "B4:D10",
                formulaInputText = "=VLOOKUP(A4; Products!A2:D50; 3; 0)",
                engineFormulaText = "=VLOOKUP(A4; Products!A2:D50; 3; 0)",
                isFormulaEditing = false,
                namedRanges = listOf("A1", "Revenue_Q1", "Expense_Table"),
            ),
            isCompact = false,
            isExpanded = true,
            isReadOnly = false,
            onFormulaInputChange = { _, _ -> },
            onFormulaCursorChange = {},
            onCommitFormula = {},
            onCancelFormula = {},
            onNavigateAddress = {},
            onOpenFunctionWizard = {},
            onAutoSum = {},
        )
    }
}
