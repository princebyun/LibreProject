package com.libreproject.feature.suite

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.WordCount

/**
 * Context-driven bottom/contextual bar contributed by each LibreOffice domain
 * (Writer / Calc / Impress / Draw / Math / Embedded OLE) into :feature:editor-shell.
 */
@Composable
fun SuiteContextualBottomBar(
    family: DocumentFamily,
    editingContext: EditingContext,
    parts: List<DocumentPart>,
    currentPartIndex: Int,
    onSelectPart: (Int) -> Unit,
    modifier: Modifier = Modifier,
    wordCount: WordCount? = null,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        tonalElevation = 2.dp,
    ) {
        when {
            editingContext == EditingContext.EMBEDDED_MATH || family == DocumentFamily.MATH -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.suite_math_formula_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            family == DocumentFamily.CALC || editingContext == EditingContext.CALC_CELL -> {
                PartChipsStrip(
                    label = stringResource(R.string.suite_calc_sheets_label),
                    parts = parts,
                    currentPartIndex = currentPartIndex,
                    onSelectPart = onSelectPart,
                )
            }

            family == DocumentFamily.IMPRESS || family == DocumentFamily.DRAW -> {
                PartChipsStrip(
                    label = stringResource(
                        if (family == DocumentFamily.IMPRESS) R.string.suite_impress_slides_label else R.string.suite_draw_layers_label,
                    ),
                    parts = parts,
                    currentPartIndex = currentPartIndex,
                    onSelectPart = onSelectPart,
                )
            }

            else -> {
                WriterPageNavigatorBar(
                    currentPartIndex = currentPartIndex,
                    totalParts = parts.size.coerceAtLeast(1),
                    wordCount = wordCount,
                    onSelectPart = onSelectPart,
                )
            }
        }
    }
}

@Composable
private fun WriterPageNavigatorBar(
    currentPartIndex: Int,
    totalParts: Int,
    wordCount: WordCount?,
    onSelectPart: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(
            onClick = { onSelectPart((currentPartIndex - 1).coerceAtLeast(0)) },
            enabled = currentPartIndex > 0,
        ) {
            Icon(Icons.Outlined.ChevronLeft, contentDescription = stringResource(R.string.suite_prev_part))
        }
        val page = stringResource(R.string.suite_writer_page_indicator, currentPartIndex + 1, totalParts)
        val count = wordCount?.let {
            stringResource(
                if (it.isSelection) R.string.suite_writer_word_count_selection else R.string.suite_writer_word_count,
                it.words,
                it.characters,
            )
        }
        Text(
            text = listOfNotNull(page, count).joinToString(" · "),
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = { onSelectPart((currentPartIndex + 1).coerceAtMost(totalParts - 1)) },
            enabled = currentPartIndex < totalParts - 1,
        ) {
            Icon(Icons.Outlined.ChevronRight, contentDescription = stringResource(R.string.suite_next_part))
        }
    }
}

@Composable
private fun PartChipsStrip(
    label: String,
    parts: List<DocumentPart>,
    currentPartIndex: Int,
    onSelectPart: (Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            modifier = Modifier.weight(1f),
        ) {
            items(parts, key = { it.index }) { part ->
                FilterChip(
                    selected = part.index == currentPartIndex,
                    onClick = { onSelectPart(part.index) },
                    label = { Text(text = part.name) },
                )
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun CalcPartStripPreview() {
    LibreTheme {
        SuiteContextualBottomBar(
            family = DocumentFamily.CALC,
            editingContext = EditingContext.CALC_CELL,
            parts = listOf(
                DocumentPart(0, "Summary", "h0"),
                DocumentPart(1, "Forecast", "h1"),
            ),
            currentPartIndex = 0,
            onSelectPart = {},
        )
    }
}
