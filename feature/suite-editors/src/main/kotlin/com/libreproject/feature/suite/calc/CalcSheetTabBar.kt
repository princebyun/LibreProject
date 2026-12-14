package com.libreproject.feature.suite.calc

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentPart
import com.libreproject.feature.suite.R

private val SHEET_TAB_COLOR_SWATCHES = listOf(
    "#D32F2F",
    "#F57C00",
    "#FBC02D",
    "#388E3C",
    "#00796B",
    "#1976D2",
    "#512DA8",
    "#C2185B",
)

/**
 * Full Calc bottom sheet tab bar supporting sheet switching, creation, rename, duplicate,
 * left/right reorder, tab accent color, sheet protection toggle, and deletion.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CalcSheetTabBar(
    parts: List<DocumentPart>,
    currentPartIndex: Int,
    isReadOnly: Boolean,
    onSelectPart: (Int) -> Unit,
    onAddSheet: (String) -> Unit,
    onRenameSheet: (Int, String) -> Unit,
    onDuplicateSheet: (Int) -> Unit,
    onMoveSheet: (fromIndex: Int, toIndex: Int) -> Unit,
    onSetTabColor: (Int, String?) -> Unit,
    onToggleProtectSheet: (Int) -> Unit,
    onDeleteSheet: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuSheetIndex by remember { mutableStateOf<Int?>(null) }
    var renameTargetPart by remember { mutableStateOf<DocumentPart?>(null) }
    var colorTargetPart by remember { mutableStateOf<DocumentPart?>(null) }
    var deleteTargetPart by remember { mutableStateOf<DocumentPart?>(null) }
    var showAddSheetDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(currentPartIndex, parts.size) {
        val targetPos = parts.indexOfFirst { it.index == currentPartIndex }
        if (targetPos >= 0) {
            listState.animateScrollToItem(targetPos)
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        tonalElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
        ) {
            if (!isReadOnly) {
                IconButton(onClick = { showAddSheetDialog = true }) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = stringResource(R.string.suite_calc_add_sheet),
                    )
                }
            }

            LazyRow(
                state = listState,
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                modifier = Modifier.weight(1f),
            ) {
                items(parts, key = { "${it.index}_${it.hash}" }) { part ->
                    val isSelected = part.index == currentPartIndex
                    val accentColor = part.tabColorHex?.let(::parseSheetHexColor)
                    val containerColor = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    }
                    val contentColor = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }

                    Box {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = containerColor,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 1.dp,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                },
                            ),
                            modifier = Modifier.combinedClickable(
                                onClick = { onSelectPart(part.index) },
                                onLongClick = {
                                    if (!isReadOnly) {
                                        onSelectPart(part.index)
                                        menuSheetIndex = part.index
                                    }
                                },
                            ),
                        ) {
                            Column(modifier = Modifier.widthIn(min = 72.dp, max = 180.dp)) {
                                Row(
                                    modifier = Modifier.padding(
                                        start = LibreSpacing.sm,
                                        end = if (!isReadOnly && isSelected) LibreSpacing.xxs else LibreSpacing.sm,
                                        top = LibreSpacing.xs,
                                        bottom = LibreSpacing.xs,
                                    ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xxs),
                                ) {
                                    if (part.isProtected) {
                                        Icon(
                                            imageVector = Icons.Outlined.Lock,
                                            contentDescription = null,
                                            tint = contentColor,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    Text(
                                        text = part.name,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = contentColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (!isReadOnly && isSelected) {
                                        // 32dp inside the tab (whose long press opens the same menu); was 22dp,
                                        // too small to hit next to the tab's own click area.
                                        IconButton(
                                            onClick = { menuSheetIndex = part.index },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.MoreVert,
                                                contentDescription = stringResource(R.string.suite_calc_sheet_menu_desc),
                                                tint = contentColor,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                                if (accentColor != null) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(3.dp)
                                            .background(accentColor),
                                    )
                                }
                            }
                        }

                        DropdownMenu(
                            expanded = menuSheetIndex == part.index,
                            onDismissRequest = { menuSheetIndex = null },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.suite_calc_sheet_rename)) },
                                onClick = {
                                    menuSheetIndex = null
                                    renameTargetPart = part
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.suite_calc_sheet_duplicate)) },
                                onClick = {
                                    menuSheetIndex = null
                                    onDuplicateSheet(part.index)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.suite_calc_sheet_move_left)) },
                                enabled = part.index > 0,
                                onClick = {
                                    menuSheetIndex = null
                                    onMoveSheet(part.index, (part.index - 1).coerceAtLeast(0))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.suite_calc_sheet_move_right)) },
                                enabled = part.index < parts.lastIndex,
                                onClick = {
                                    menuSheetIndex = null
                                    onMoveSheet(part.index, (part.index + 1).coerceAtMost(parts.lastIndex))
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.suite_calc_sheet_tab_color)) },
                                onClick = {
                                    menuSheetIndex = null
                                    colorTargetPart = part
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (part.isProtected) {
                                                R.string.suite_calc_sheet_unprotect
                                            } else {
                                                R.string.suite_calc_sheet_protect
                                            },
                                        ),
                                    )
                                },
                                onClick = {
                                    menuSheetIndex = null
                                    onToggleProtectSheet(part.index)
                                },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.suite_calc_sheet_delete),
                                        color = if (parts.size > 1) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    )
                                },
                                enabled = parts.size > 1,
                                onClick = {
                                    menuSheetIndex = null
                                    deleteTargetPart = part
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddSheetDialog) {
        SheetNameInputDialog(
            initialName = "Sheet${parts.size + 1}",
            onConfirm = { name ->
                showAddSheetDialog = false
                onAddSheet(name)
            },
            onDismiss = { showAddSheetDialog = false },
        )
    }

    renameTargetPart?.let { target ->
        SheetNameInputDialog(
            initialName = target.name,
            onConfirm = { newName ->
                renameTargetPart = null
                onRenameSheet(target.index, newName)
            },
            onDismiss = { renameTargetPart = null },
        )
    }

    colorTargetPart?.let { target ->
        SheetTabColorDialog(
            currentColorHex = target.tabColorHex,
            onSelectColor = { hex ->
                colorTargetPart = null
                onSetTabColor(target.index, hex)
            },
            onDismiss = { colorTargetPart = null },
        )
    }

    deleteTargetPart?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTargetPart = null },
            title = { Text(stringResource(R.string.suite_calc_sheet_delete_confirm_title)) },
            text = { Text(stringResource(R.string.suite_calc_sheet_delete_confirm_message, target.name)) },
            confirmButton = {
                Button(
                    onClick = {
                        deleteTargetPart = null
                        onDeleteSheet(target.index)
                    },
                ) {
                    Text(stringResource(R.string.suite_calc_sheet_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTargetPart = null }) {
                    Text(stringResource(R.string.suite_calc_dialog_cancel))
                }
            },
        )
    }
}

@Composable
private fun SheetNameInputDialog(
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.suite_calc_sheet_name_dialog_title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                placeholder = { Text(stringResource(R.string.suite_calc_sheet_name_hint)) },
                singleLine = true,
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = name.trim()
                    if (trimmed.isNotEmpty()) onConfirm(trimmed)
                },
                enabled = name.isNotBlank(),
            ) {
                Text(stringResource(R.string.suite_calc_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.suite_calc_dialog_cancel))
            }
        },
    )
}

@Composable
private fun SheetTabColorDialog(
    currentColorHex: String?,
    onSelectColor: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.suite_calc_sheet_color_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm)) {
                SHEET_TAB_COLOR_SWATCHES.chunked(4).forEach { rowHexes ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        rowHexes.forEach { hex ->
                            val isSelected = hex.equals(currentColorHex, ignoreCase = true)
                            Surface(
                                shape = CircleShape,
                                color = parseSheetHexColor(hex),
                                border = BorderStroke(
                                    width = if (isSelected) 3.dp else 1.dp,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outlineVariant
                                    },
                                ),
                                modifier = Modifier
                                    .size(36.dp)
                                    .clickable(onClick = { onSelectColor(hex) }),
                            ) {}
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSelectColor(null) }) {
                Text(stringResource(R.string.suite_calc_sheet_color_clear))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.suite_calc_dialog_cancel))
            }
        },
    )
}

private fun parseSheetHexColor(hex: String): Color {
    val clean = hex.trim().removePrefix("#")
    val rgb = clean.toLongOrNull(16) ?: 0x1976D2L
    return Color((0xFF000000L or (rgb and 0xFFFFFFL)).toInt())
}

@Preview(showBackground = true, widthDp = 420)
@Composable
private fun CalcSheetTabBarPreview() {
    LibreTheme {
        CalcSheetTabBar(
            parts = listOf(
                DocumentPart(0, "Summary", "h0", tabColorHex = "#1976D2"),
                DocumentPart(1, "Q1_Sales", "h1", isProtected = true, tabColorHex = "#388E3C"),
                DocumentPart(2, "Pivot_Report", "h2"),
            ),
            currentPartIndex = 0,
            isReadOnly = false,
            onSelectPart = {},
            onAddSheet = {},
            onRenameSheet = { _, _ -> },
            onDuplicateSheet = {},
            onMoveSheet = { _, _ -> },
            onSetTabColor = { _, _ -> },
            onToggleProtectSheet = {},
            onDeleteSheet = {},
        )
    }
}
