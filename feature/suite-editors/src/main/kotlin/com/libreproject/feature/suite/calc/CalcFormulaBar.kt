package com.libreproject.feature.suite.calc

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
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
    val description: String,
)

val CALC_FUNCTION_CATALOG: List<CalcFunctionSpec> = listOf(
    CalcFunctionSpec("SUM", "SUM(number1; number2; ...)", CalcFunctionCategory.MATH, "선택한 셀 범위의 합계를 구합니다."),
    CalcFunctionSpec("SUMIF", "SUMIF(range; criteria; [sum_range])", CalcFunctionCategory.MATH, "조건을 만족하는 셀의 합계를 구합니다."),
    CalcFunctionSpec("SUMIFS", "SUMIFS(sum_range; criteria_range1; criteria1; ...)", CalcFunctionCategory.MATH, "여러 조건을 모두 만족하는 셀의 합계를 구합니다."),
    CalcFunctionSpec("ROUND", "ROUND(number; count)", CalcFunctionCategory.MATH, "숫자를 지정한 자릿수로 반올림합니다."),
    CalcFunctionSpec("PRODUCT", "PRODUCT(number1; number2; ...)", CalcFunctionCategory.MATH, "인수의 곱을 계산합니다."),
    CalcFunctionSpec("ABS", "ABS(number)", CalcFunctionCategory.MATH, "숫자의 절댓값을 반환합니다."),
    CalcFunctionSpec("AVERAGE", "AVERAGE(number1; number2; ...)", CalcFunctionCategory.STATISTICAL, "범위의 산술 평균을 계산합니다."),
    CalcFunctionSpec("COUNT", "COUNT(value1; value2; ...)", CalcFunctionCategory.STATISTICAL, "숫자가 포함된 셀의 개수를 셉니다."),
    CalcFunctionSpec("COUNTA", "COUNTA(value1; value2; ...)", CalcFunctionCategory.STATISTICAL, "비어 있지 않은 셀의 개수를 셉니다."),
    CalcFunctionSpec("COUNTIF", "COUNTIF(range; criteria)", CalcFunctionCategory.STATISTICAL, "조건에 맞는 셀의 개수를 셉니다."),
    CalcFunctionSpec("MIN", "MIN(number1; number2; ...)", CalcFunctionCategory.STATISTICAL, "범위에서 최솟값을 반환합니다."),
    CalcFunctionSpec("MAX", "MAX(number1; number2; ...)", CalcFunctionCategory.STATISTICAL, "범위에서 최댓값을 반환합니다."),
    CalcFunctionSpec("IF", "IF(test; then_value; otherwise_value)", CalcFunctionCategory.LOGICAL, "조건의 참/거짓에 따라 다른 값을 반환합니다."),
    CalcFunctionSpec("IFS", "IFS(test1; value1; test2; value2; ...)", CalcFunctionCategory.LOGICAL, "여러 조건을 순서대로 평가해 첫 참 값을 반환합니다."),
    CalcFunctionSpec("IFERROR", "IFERROR(value; value_if_error)", CalcFunctionCategory.LOGICAL, "수식 오류 시 지정한 대체 값을 반환합니다."),
    CalcFunctionSpec("AND", "AND(logical1; logical2; ...)", CalcFunctionCategory.LOGICAL, "모든 인수가 참이면 TRUE를 반환합니다."),
    CalcFunctionSpec("OR", "OR(logical1; logical2; ...)", CalcFunctionCategory.LOGICAL, "하나 이상의 인수가 참이면 TRUE를 반환합니다."),
    CalcFunctionSpec("VLOOKUP", "VLOOKUP(criterion; array; index; [sorted])", CalcFunctionCategory.LOOKUP, "표의 첫 열에서 값을 찾아 지정 열 값을 반환합니다."),
    CalcFunctionSpec("XLOOKUP", "XLOOKUP(criterion; search_array; result_array; [if_not_found])", CalcFunctionCategory.LOOKUP, "행 또는 열 범위에서 값을 검색해 대응 값을 반환합니다."),
    CalcFunctionSpec("INDEX", "INDEX(reference; row; [column])", CalcFunctionCategory.LOOKUP, "지정된 행과 열 위치의 셀 값을 반환합니다."),
    CalcFunctionSpec("MATCH", "MATCH(criterion; lookup_array; [type])", CalcFunctionCategory.LOOKUP, "범위에서 항목의 상대 위치 인덱스를 반환합니다."),
    CalcFunctionSpec("CONCAT", "CONCAT(text1; text2; ...)", CalcFunctionCategory.TEXT, "여러 문자열과 범위를 하나로 결합합니다."),
    CalcFunctionSpec("TEXT", "TEXT(number; format)", CalcFunctionCategory.TEXT, "숫자를 지정된 서식 문자열로 변환합니다."),
    CalcFunctionSpec("LEFT", "LEFT(text; [number])", CalcFunctionCategory.TEXT, "문자열 왼쪽에서 지정 개수만큼 추출합니다."),
    CalcFunctionSpec("TODAY", "TODAY()", CalcFunctionCategory.DATE, "현재 시스템 날짜를 반환합니다."),
    CalcFunctionSpec("NOW", "NOW()", CalcFunctionCategory.DATE, "현재 날짜와 시간을 반환합니다."),
)

/**
 * Pure formula builder helper that inserts [functionName] cleanly into an empty
 * or in-progress Calc formula expression.
 */
fun insertFunctionIntoFormula(currentFormula: String, functionName: String): String {
    val cleanName = functionName.trim().uppercase()
    if (cleanName.isEmpty()) return currentFormula
    val trimmed = currentFormula.trim()
    return when {
        trimmed.isEmpty() -> "=$cleanName("
        trimmed.startsWith("=") -> "$currentFormula$cleanName("
        else -> "=$cleanName($trimmed)"
    }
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
    onFormulaInputChange: (String) -> Unit,
    onCommitFormula: (String) -> Unit,
    onCancelFormula: () -> Unit,
    onNavigateAddress: (String) -> Unit,
    onOpenFunctionWizard: () -> Unit,
    onAutoSum: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var multilineExpanded by remember { mutableStateOf(false) }
    var nameBoxMenuExpanded by remember { mutableStateOf(false) }
    var draftAddress by remember(calcState.activeAddressLabel) {
        mutableStateOf(calcState.activeAddressLabel)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
        ) {
            if (isExpanded) {
                Box {
                    OutlinedTextField(
                        value = draftAddress,
                        onValueChange = { draftAddress = it.uppercase() },
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.suite_calc_name_box_hint)) },
                        trailingIcon = {
                            IconButton(onClick = { nameBoxMenuExpanded = true }) {
                                Icon(
                                    imageVector = Icons.Outlined.ArrowDropDown,
                                    contentDescription = stringResource(R.string.suite_calc_name_box_desc),
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                val target = draftAddress.trim()
                                if (target.isNotEmpty()) onNavigateAddress(target)
                            },
                        ),
                        modifier = Modifier.width(124.dp),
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
                TextButton(onClick = onOpenFunctionWizard) {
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

            OutlinedTextField(
                value = calcState.formulaInputText,
                onValueChange = onFormulaInputChange,
                readOnly = isReadOnly,
                placeholder = {
                    Text(
                        text = stringResource(R.string.suite_calc_formula_placeholder),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                singleLine = !(isExpanded && multilineExpanded),
                minLines = if (isExpanded && multilineExpanded) 3 else 1,
                maxLines = if (isExpanded && multilineExpanded) 5 else 1,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (!isReadOnly) onCommitFormula(calcState.formulaInputText)
                    },
                ),
                modifier = Modifier.weight(1f),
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

/**
 * Searchable Calc Function Wizard sheet providing instant function insertion into the
 * formula bar alongside direct access to LibreOffice's full `.uno:FunctionDialog` JSDialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalcFunctionWizardSheet(
    onSelectFunction: (CalcFunctionSpec) -> Unit,
    onOpenNativeFunctionDialog: () -> Unit,
    onDismiss: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf(CalcFunctionCategory.ALL) }

    val filtered = remember(query, selectedCategory) {
        val needle = query.trim().lowercase()
        CALC_FUNCTION_CATALOG.filter { spec ->
            val catOk = selectedCategory == CalcFunctionCategory.ALL || spec.category == selectedCategory
            val queryOk = needle.isEmpty() ||
                spec.name.lowercase().contains(needle) ||
                spec.description.lowercase().contains(needle)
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.suite_calc_fx_wizard_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                FilledTonalButton(
                    onClick = {
                        onDismiss()
                        onOpenNativeFunctionDialog()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.suite_calc_fx_open_native),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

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
                        supportingContent = { Text(text = spec.description) },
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
            onFormulaInputChange = {},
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
            onFormulaInputChange = {},
            onCommitFormula = {},
            onCancelFormula = {},
            onNavigateAddress = {},
            onOpenFunctionWizard = {},
            onAutoSum = {},
        )
    }
}
