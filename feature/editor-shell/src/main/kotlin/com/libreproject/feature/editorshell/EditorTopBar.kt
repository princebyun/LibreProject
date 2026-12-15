package com.libreproject.feature.editorshell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.SaveAs
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.DocumentFamilyBadge
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.SyncBadgeState

/** Title with sync/security badges, then search, save, export, zoom, inspector and the overflow menu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorTopBar(
    uiState: EditorUiState,
    isCompact: Boolean,
    dialogs: EditorDialogState,
    onIntent: (EditorIntent) -> Unit,
    onRequestExport: (ExportFormat) -> Unit,
    onZoomStep: (Int) -> Unit,
) {
    var showMoreMenu by remember { mutableStateOf(false) }

    TopAppBar(
        navigationIcon = {
            IconButton(onClick = { onIntent(EditorIntent.RequestNavigateBack) }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = stringResource(R.string.editor_action_back),
                )
            }
        },
        title = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                uiState.session?.let { session ->
                    // On phone widths the action icons leave ~70dp here: skip the family badge so the
                    // document name and sync status stay readable (the bottom toolbar already shows the family).
                    if (!isCompact) {
                        DocumentFamilyBadge(family = session.family)
                    }
                    Text(
                        text = session.displayName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .semantics { heading() },
                    )
                    SyncStatusPill(
                        syncStatus = uiState.syncStatus,
                        onClick = if (uiState.syncStatus == SyncBadgeState.CONFLICT && uiState.latestConflict != null) {
                            { onIntent(EditorIntent.ReopenConflictDialog) }
                        } else {
                            null
                        },
                    )
                    if (uiState.securityState.isPasswordEncrypted) {
                        Icon(
                            imageVector = Icons.Outlined.Lock,
                            contentDescription = stringResource(R.string.editor_action_encrypt),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    if (uiState.securityState.signatureState != SignatureState.NONE) {
                        Icon(
                            imageVector = Icons.Outlined.VerifiedUser,
                            contentDescription = stringResource(R.string.editor_action_signature),
                            tint = if (uiState.securityState.signatureState == SignatureState.VALID) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        },
        actions = {
            if (uiState.session != null) {
                val session = uiState.session
                if (isCompact) {
                    IconButton(onClick = { dialogs.showLibreMenuSheet = true }) {
                        Icon(
                            imageVector = Icons.Outlined.Menu,
                            contentDescription = stringResource(R.string.editor_action_menu),
                        )
                    }
                }
                if (!isCompact) {
                    IconButton(onClick = { onIntent(EditorIntent.ToggleSearchBar) }) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = stringResource(R.string.editor_action_search),
                            tint = if (uiState.searchBarState != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }

                if (!session.isReadOnly) {
                    IconButton(
                        onClick = { onIntent(EditorIntent.SaveToOrigin) },
                        enabled = uiState.syncStatus != SyncBadgeState.SYNCING,
                    ) {
                        if (uiState.syncStatus == SyncBadgeState.SYNCING) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Save,
                                contentDescription = stringResource(R.string.editor_action_save),
                                tint = if (session.isModified) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    }
                }

                IconButton(
                    onClick = { dialogs.showSaveAsSheet = true },
                    enabled = !uiState.isExporting,
                ) {
                    if (uiState.isExporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.SaveAs,
                            contentDescription = stringResource(R.string.editor_action_save_as),
                        )
                    }
                }

                if (!isCompact) {
                    IconButton(onClick = { onZoomStep(-200) }) {
                        Icon(
                            Icons.Outlined.ZoomOut,
                            contentDescription = stringResource(R.string.editor_action_zoom_out),
                        )
                    }
                    Text(
                        text = stringResource(R.string.editor_zoom_percent, uiState.zoomPercent),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    IconButton(onClick = { onZoomStep(200) }) {
                        Icon(
                            Icons.Outlined.ZoomIn,
                            contentDescription = stringResource(R.string.editor_action_zoom_in),
                        )
                    }
                }

                IconButton(
                    onClick = {
                        val nextDeck = if (uiState.activeInspectorSheet == null) {
                            InspectorDeckType.NAVIGATOR
                        } else {
                            null
                        }
                        onIntent(EditorIntent.ToggleInspectorDeck(nextDeck))
                    },
                ) {
                    Icon(
                        Icons.Outlined.Tune,
                        contentDescription = stringResource(R.string.editor_action_inspector),
                        tint = if (uiState.activeInspectorSheet != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }

                if (!isCompact) {
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(
                                imageVector = Icons.Outlined.MoreVert,
                                contentDescription = stringResource(R.string.editor_action_more),
                            )
                        }
                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false },
                        ) {
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Outlined.SaveAs, contentDescription = null) },
                                text = { Text(stringResource(R.string.editor_menu_item_save_as)) },
                                enabled = !uiState.isExporting,
                                onClick = {
                                    showMoreMenu = false
                                    dialogs.showSaveAsSheet = true
                                },
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, contentDescription = null) },
                                text = { Text(stringResource(R.string.editor_menu_item_export_pdf)) },
                                enabled = !uiState.isExporting,
                                onClick = {
                                    showMoreMenu = false
                                    onRequestExport(ExportFormat.PDF)
                                },
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Outlined.Print, contentDescription = null) },
                                text = { Text(stringResource(R.string.editor_action_print)) },
                                enabled = !uiState.isPrinting,
                                onClick = {
                                    showMoreMenu = false
                                    onIntent(EditorIntent.PrintDocument)
                                },
                            )
                            if (!session.isReadOnly) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                                    text = { Text(stringResource(R.string.editor_action_encrypt)) },
                                    onClick = {
                                        showMoreMenu = false
                                        dialogs.showEncryptDialog = true
                                    },
                                )
                            }
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Outlined.VerifiedUser, contentDescription = null) },
                                text = { Text(stringResource(R.string.editor_action_signature)) },
                                onClick = {
                                    showMoreMenu = false
                                    dialogs.showSignatureSheet = true
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            R.string.editor_action_macros,
                                            uiState.detectedMacros.size,
                                        ),
                                    )
                                },
                                onClick = {
                                    showMoreMenu = false
                                    dialogs.showMacroSandboxSheet = true
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun SyncStatusPill(
    syncStatus: SyncBadgeState,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val (labelRes, containerColor, contentColor) = when (syncStatus) {
        SyncBadgeState.SAVED -> Triple(
            R.string.editor_sync_saved,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
        SyncBadgeState.SYNCING -> Triple(
            R.string.editor_sync_syncing,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        SyncBadgeState.OFFLINE_QUEUED -> Triple(
            R.string.editor_sync_offline_queued,
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SyncBadgeState.CONFLICT -> Triple(
            R.string.editor_sync_conflict,
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
        else -> Triple(
            R.string.editor_sync_modified,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }

    Surface(
        modifier = modifier
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .semantics {
                liveRegion = LiveRegionMode.Polite
            },
        shape = RoundedCornerShape(6.dp),
        color = containerColor,
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = LibreSpacing.xs, vertical = 2.dp),
        )
    }
}
