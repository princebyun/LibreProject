package com.libreproject.feature.suite.impress

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.feature.suite.R

/** Actions on the slides ticked in the sorter; nothing while none is. */
@Composable
internal fun SlideBatchActions(
    family: DocumentFamily,
    parts: List<DocumentPart>,
    selectedSlideIndices: Set<Int>,
    onDuplicate: () -> Unit,
    onToggleHide: () -> Unit,
    onDelete: () -> Unit,
    onClearSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedCount = parts.count { it.index in selectedSlideIndices }
    var confirmDelete by remember { mutableStateOf(false) }
    if (selectedCount == 0) return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = LibreSpacing.xs, vertical = LibreSpacing.xxs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.suite_impress_selected_count, selectedCount),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    onClick = onClearSelection,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.suite_impress_clear_selection),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onDuplicate,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(R.string.suite_impress_batch_duplicate),
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (family == DocumentFamily.IMPRESS) {
                    IconButton(
                        onClick = onToggleHide,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.VisibilityOff,
                            contentDescription = stringResource(R.string.suite_impress_batch_toggle_hide),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                IconButton(
                    onClick = { confirmDelete = true },
                    enabled = parts.size > 1,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.suite_impress_batch_delete),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }

    if (confirmDelete) {
        val deletable = deletableSlideCount(selectedCount, parts.size)
        SlideDeleteConfirmDialog(
            message = if (deletable < selectedCount) {
                stringResource(R.string.suite_impress_batch_delete_all_confirm_message, deletable)
            } else {
                stringResource(R.string.suite_impress_batch_delete_confirm_message, deletable)
            },
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** A document keeps at least one slide, so selecting all of them deletes one less. */
internal fun deletableSlideCount(selected: Int, total: Int): Int = selected.coerceAtMost((total - 1).coerceAtLeast(0))
