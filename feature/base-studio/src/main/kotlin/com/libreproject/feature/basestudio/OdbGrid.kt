package com.libreproject.feature.basestudio

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme

private val CELL_WIDTH = 120.dp

/** Width of the action column at the end of a row; the header leaves the same room. */
internal val ODB_GRID_ACTION_WIDTH = 48.dp

/**
 * Column names of a result or table. Header and rows share [scroll], so they must be equally wide:
 * give both the same [actionWidth].
 */
@Composable
internal fun OdbGridHeader(labels: List<String>, scroll: ScrollState, actionWidth: Dp = 0.dp) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .horizontalScroll(scroll)
                .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(CELL_WIDTH),
                )
            }
            Spacer(modifier = Modifier.width(actionWidth))
        }
        HorizontalDivider()
    }
}

/** One record: always [columnCount] cells, whatever the file stored for it. [action] is [ODB_GRID_ACTION_WIDTH] wide. */
@Composable
internal fun OdbGridRow(
    cells: List<String>,
    columnCount: Int,
    scroll: ScrollState,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
) {
    Column {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .horizontalScroll(scroll)
                .padding(horizontal = LibreSpacing.sm, vertical = LibreSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(columnCount) { column ->
                Text(
                    text = cells.getOrElse(column) { "" },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(CELL_WIDTH),
                )
            }
            action?.invoke()
        }
        HorizontalDivider()
    }
}

/** A read-only grid as items of the surrounding list, so only the rows on screen are composed. */
internal fun LazyListScope.odbGrid(columns: List<String>, rows: List<List<String>>, scroll: ScrollState) {
    if (columns.isEmpty()) return
    item { OdbGridHeader(labels = columns, scroll = scroll) }
    items(rows) { row -> OdbGridRow(cells = row, columnCount = columns.size, scroll = scroll) }
}

@Preview(showBackground = true)
@Composable
private fun OdbGridPreview() {
    LibreTheme {
        val scroll = rememberScrollState()
        Column {
            OdbGridHeader(labels = listOf("ID", "NAME", "QTY"), scroll = scroll)
            OdbGridRow(cells = listOf("1", "Monitor", "14"), columnCount = 3, scroll = scroll)
            OdbGridRow(cells = listOf("2", "Keyboard"), columnCount = 3, scroll = scroll)
        }
    }
}
