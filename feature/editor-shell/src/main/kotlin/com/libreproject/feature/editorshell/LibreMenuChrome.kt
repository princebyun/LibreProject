package com.libreproject.feature.editorshell

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.ExportFormat

/**
 * Desktop LibreOffice-style top menu bar (File / Edit / View / Insert / Format / Table|Data|Slide / Tools)
 * displayed on Medium & Expanded windows (tablets, foldables, DeX, landscape).
 */
@Composable
internal fun LibreMenuBar(
    family: DocumentFamily,
    isReadOnly: Boolean,
    isExporting: Boolean,
    isPrinting: Boolean,
    onAction: (LibreMenuAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sections = remember(family) { LibreMenuCatalog.sectionsFor(family) }
    var expandedCategory by remember(family) { mutableStateOf<LibreMenuCategory?>(null) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = LibreSpacing.xs),
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
        ) {
            sections.forEach { section ->
                Box {
                    TextButton(
                        onClick = {
                            expandedCategory = if (expandedCategory == section.category) null else section.category
                        },
                        contentPadding = PaddingValues(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xxs),
                    ) {
                        Text(
                            text = stringResource(section.titleRes),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    DropdownMenu(
                        expanded = expandedCategory == section.category,
                        onDismissRequest = { expandedCategory = null },
                        modifier = Modifier.heightIn(max = 420.dp),
                    ) {
                        section.items.forEach { item ->
                            if (item.dividerBefore) {
                                HorizontalDivider()
                            }
                            val enabled = isMenuItemEnabled(item, isReadOnly, isExporting, isPrinting)
                            DropdownMenuItem(
                                text = { Text(text = stringResource(item.labelRes)) },
                                enabled = enabled,
                                onClick = {
                                    expandedCategory = null
                                    onAction(item.action)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Mobile (Compact) bottom sheet exposing the exact same desktop LibreOffice menu hierarchy via
 * category filter chips for effortless one-hand access.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibreMenuBottomSheet(
    family: DocumentFamily,
    isReadOnly: Boolean,
    isExporting: Boolean,
    isPrinting: Boolean,
    onAction: (LibreMenuAction) -> Unit,
    onDismiss: () -> Unit,
) {
    val sections = remember(family) { LibreMenuCatalog.sectionsFor(family) }
    var selectedCategory by remember(family) { mutableStateOf(LibreMenuCategory.FILE) }
    val activeSection = sections.firstOrNull { it.category == selectedCategory } ?: sections.first()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = LibreSpacing.lg),
        ) {
            Text(
                text = stringResource(R.string.editor_action_menu),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs),
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = LibreSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                items(sections, key = { it.category.name }) { section ->
                    FilterChip(
                        selected = section.category == activeSection.category,
                        onClick = { selectedCategory = section.category },
                        label = { Text(text = stringResource(section.titleRes)) },
                    )
                }
            }
            HorizontalDivider(modifier = Modifier.padding(top = LibreSpacing.xs))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
            ) {
                items(activeSection.items) { item ->
                    if (item.dividerBefore) {
                        HorizontalDivider()
                    }
                    val enabled = isMenuItemEnabled(item, isReadOnly, isExporting, isPrinting)
                    ListItem(
                        headlineContent = {
                            Text(
                                text = stringResource(item.labelRes),
                                color = if (enabled) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                                },
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = enabled) {
                                onDismiss()
                                onAction(item.action)
                            },
                    )
                }
            }
        }
    }
}

/**
 * Unified Save As (editable MS Office / ODF / legacy Office formats) and Export (PDF / EPUB / HTML /
 * SVG / PNG) format picker sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SaveAsFormatSheet(
    family: DocumentFamily,
    currentDisplayName: String,
    isExporting: Boolean,
    onSelectSaveAs: (ExportFormat) -> Unit,
    onSelectExport: (ExportFormat) -> Unit,
    onDismiss: () -> Unit,
) {
    val editableFormats = remember(family) { ExportFormat.saveAsFormatsFor(family) }
    val exportFormats = remember(family) { ExportFormat.exportOnlyFormatsFor(family) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = LibreSpacing.lg),
        ) {
            item {
                Text(
                    text = stringResource(R.string.editor_save_as_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs),
                )
            }
            if (editableFormats.isNotEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.editor_save_as_section_editable),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs),
                    )
                }
                items(editableFormats, key = { "saveas_${it.name}" }) { format ->
                    ListItem(
                        headlineContent = { Text(text = stringResource(exportFormatLabelRes(format))) },
                        supportingContent = { Text(text = format.suggestedFileName(currentDisplayName)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isExporting) {
                                onDismiss()
                                onSelectSaveAs(format)
                            },
                    )
                }
            }
            if (exportFormats.isNotEmpty()) {
                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = LibreSpacing.xs))
                    Text(
                        text = stringResource(R.string.editor_save_as_section_export),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs),
                    )
                }
                items(exportFormats, key = { "export_${it.name}" }) { format ->
                    ListItem(
                        headlineContent = { Text(text = stringResource(exportFormatLabelRes(format))) },
                        supportingContent = { Text(text = format.suggestedFileName(currentDisplayName)) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !isExporting) {
                                onDismiss()
                                onSelectExport(format)
                            },
                    )
                }
            }
        }
    }
}

private fun isMenuItemEnabled(
    item: LibreMenuItem,
    isReadOnly: Boolean,
    isExporting: Boolean,
    isPrinting: Boolean,
): Boolean {
    if (isReadOnly && item.requiresWritable) return false
    if (isExporting && (item.action is LibreMenuAction.OpenSaveAsSheet || item.action is LibreMenuAction.QuickExport)) {
        return false
    }
    if (isPrinting && item.action is LibreMenuAction.Print) return false
    return true
}

@StringRes
internal fun exportFormatLabelRes(format: ExportFormat): Int = when (format) {
    ExportFormat.DOCX -> R.string.editor_format_label_docx
    ExportFormat.ODT -> R.string.editor_format_label_odt
    ExportFormat.DOC -> R.string.editor_format_label_doc
    ExportFormat.RTF -> R.string.editor_format_label_rtf
    ExportFormat.TXT -> R.string.editor_format_label_txt
    ExportFormat.HTML -> R.string.editor_format_label_html
    ExportFormat.EPUB -> R.string.editor_format_label_epub
    ExportFormat.XLSX -> R.string.editor_format_label_xlsx
    ExportFormat.ODS -> R.string.editor_format_label_ods
    ExportFormat.XLS -> R.string.editor_format_label_xls
    ExportFormat.CSV -> R.string.editor_format_label_csv
    ExportFormat.PPTX -> R.string.editor_format_label_pptx
    ExportFormat.ODP -> R.string.editor_format_label_odp
    ExportFormat.PPT -> R.string.editor_format_label_ppt
    ExportFormat.ODG -> R.string.editor_format_label_odg
    ExportFormat.SVG -> R.string.editor_format_label_svg
    ExportFormat.PNG -> R.string.editor_format_label_png
    ExportFormat.ODF -> R.string.editor_format_label_odf
    ExportFormat.PDF -> R.string.editor_format_label_pdf
}

@Preview(showBackground = true, widthDp = 900)
@Composable
private fun LibreMenuBarPreview() {
    LibreTheme {
        LibreMenuBar(
            family = DocumentFamily.WRITER,
            isReadOnly = false,
            isExporting = false,
            isPrinting = false,
            onAction = {},
        )
    }
}
