package com.libreproject.feature.editorshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.libreproject.core.designsystem.LibreErrorState
import com.libreproject.core.designsystem.LibreLoadingState
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.ReadingParagraph
import com.libreproject.core.model.ReadingParagraph.Role
import com.libreproject.core.model.ReadingText

/** The document as plain paragraphs over the whole window; a screen reader goes through them one by one. */
@Composable
internal fun ReadingViewDialog(state: ReadingViewState, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ReadingViewContent(state, onRetry, onDismiss)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadingViewContent(state: ReadingViewState, onRetry: () -> Unit, onDismiss: () -> Unit) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(stringResource(R.string.editor_reading_view_title), modifier = Modifier.semantics { heading() })
                },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = stringResource(R.string.editor_reading_view_close),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.TopCenter) {
            when (state) {
                ReadingViewState.Loading -> LibreLoadingState(
                    message = stringResource(R.string.editor_reading_view_loading),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                ReadingViewState.Failed -> LibreErrorState(
                    title = stringResource(R.string.editor_reading_view_failed_title),
                    detail = stringResource(R.string.editor_reading_view_failed_detail),
                    onRetry = onRetry,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                is ReadingViewState.Ready -> ReadingParagraphs(state.text)
            }
        }
    }
}

@Composable
private fun ReadingParagraphs(text: ReadingText) {
    if (text.paragraphs.isEmpty()) {
        Text(
            text = stringResource(R.string.editor_reading_view_empty),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier
                .padding(LibreSpacing.lg)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )
        return
    }
    LazyColumn(
        modifier = Modifier.widthIn(max = READING_WIDTH).fillMaxSize(),
        contentPadding = PaddingValues(horizontal = LibreSpacing.md, vertical = LibreSpacing.sm),
    ) {
        items(text.paragraphs) { ParagraphItem(it) }
        if (text.isTruncated) {
            item {
                Text(
                    text = stringResource(R.string.editor_reading_view_truncated),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = LibreSpacing.md),
                )
            }
        }
    }
}

@Composable
private fun ParagraphItem(paragraph: ReadingParagraph) {
    val role = paragraph.role
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = LibreSpacing.xs)
            .semantics(mergeDescendants = true) { if (role is Role.Heading) heading() },
    ) {
        labelOf(paragraph)?.let { label ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (paragraph.text.isNotEmpty()) {
            Text(
                text = paragraph.text,
                style = if (role is Role.Heading) headingStyle(role.level) else MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun headingStyle(level: Int): TextStyle = when (level) {
    1 -> MaterialTheme.typography.headlineSmall
    2 -> MaterialTheme.typography.titleLarge
    else -> MaterialTheme.typography.titleMedium
}

/** What the look of the page tells about a paragraph, in words. */
@Composable
private fun labelOf(paragraph: ReadingParagraph): String? = when (val role = paragraph.role) {
    Role.Body, is Role.Heading -> null
    Role.ListItem -> stringResource(R.string.editor_reading_view_list_item)
    is Role.TableCell -> stringResource(R.string.editor_reading_view_cell, role.row, role.column)
    is Role.Note -> stringResource(
        if (role.isEndnote) R.string.editor_reading_view_endnote else R.string.editor_reading_view_footnote,
        role.label,
    )
    Role.Picture -> stringResource(
        if (paragraph.text.isEmpty()) R.string.editor_reading_view_picture_undescribed else R.string.editor_reading_view_picture,
    )
}

private val READING_WIDTH = 720.dp

@Preview(showBackground = true)
@Composable
private fun ReadingViewPreview() {
    LibreTheme {
        ReadingViewContent(
            state = ReadingViewState.Ready(
                ReadingText(
                    listOf(
                        ReadingParagraph("사업 개요", Role.Heading(1)),
                        ReadingParagraph("이 문서는 올해의 계획을 설명합니다."),
                        ReadingParagraph("작년 보고서 기준", Role.Note("1", isEndnote = false)),
                        ReadingParagraph("예산 확정", Role.ListItem),
                        ReadingParagraph("1,200만 원", Role.TableCell(row = 2, column = 3)),
                        ReadingParagraph("", Role.Picture),
                    ),
                ),
            ),
            onRetry = {},
            onDismiss = {},
        )
    }
}
