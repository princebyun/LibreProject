package com.libreproject.feature.editorshell

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CloudSyncConflict
import com.libreproject.core.model.DocumentSecurityState
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.X509CertificateSummary

@Composable
fun EncryptDocumentDialog(
    onConfirmPassword: (String) -> Unit,
    onDismiss: () -> Unit,
    isOpenDocument: Boolean = true,
) {
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val mismatch = confirm.isNotEmpty() && password != confirm

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        title = { Text(stringResource(R.string.editor_encrypt_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs)) {
                Text(
                    text = stringResource(
                        if (isOpenDocument) R.string.editor_encrypt_desc else R.string.editor_encrypt_odf_only_notice,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isOpenDocument) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
                if (isOpenDocument) {
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text(stringResource(R.string.editor_password_hint)) },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = confirm,
                        onValueChange = { confirm = it },
                        label = { Text(stringResource(R.string.editor_encrypt_confirm_hint)) },
                        visualTransformation = PasswordVisualTransformation(),
                        isError = mismatch,
                        supportingText = if (mismatch) {
                            { Text(stringResource(R.string.editor_encrypt_mismatch)) }
                        } else {
                            null
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            if (isOpenDocument) {
                Button(
                    onClick = { onConfirmPassword(password) },
                    enabled = password.length >= 4 && password == confirm,
                ) { Text(stringResource(R.string.editor_encrypt_apply)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_dialog_cancel)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DigitalSignatureSheet(
    securityState: DocumentSecurityState,
    isReadOnly: Boolean,
    onSignDocument: (signerCommonName: String) -> Unit,
    onDismiss: () -> Unit,
    isOpenDocument: Boolean = true,
) {
    var signerName by remember { mutableStateOf("LibreProject User") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LibreSpacing.md)
                .padding(bottom = LibreSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
            ) {
                Icon(
                    imageVector = Icons.Outlined.VerifiedUser,
                    contentDescription = null,
                    tint = if (securityState.signatureState == SignatureState.VALID) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = stringResource(R.string.editor_signature_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            Text(
                text = stringResource(R.string.editor_signature_status, stringResource(signatureStateLabel(securityState.signatureState))),
                style = MaterialTheme.typography.labelLarge,
                color = when (securityState.signatureState) {
                    SignatureState.INVALID -> MaterialTheme.colorScheme.error
                    SignatureState.UNTRUSTED_CERT, SignatureState.PARTIAL, SignatureState.UNVERIFIABLE -> MaterialTheme.colorScheme.tertiary
                    SignatureState.VALID -> MaterialTheme.colorScheme.primary
                    SignatureState.NONE -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )

            if (securityState.signatures.isEmpty()) {
                Text(
                    text = stringResource(R.string.editor_signature_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
                ) {
                    items(securityState.signatures) { cert ->
                        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(LibreSpacing.sm),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(text = cert.subjectDn, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = cert.issuerDn,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "SHA-256: ${cert.sha256Fingerprint.take(35)}…",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                        }
                    }
                }
            }

            if (!isReadOnly) {
                HorizontalDivider()
                if (!isOpenDocument) {
                    Text(
                        text = stringResource(R.string.editor_signature_odf_only_notice),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    OutlinedTextField(
                        value = signerName,
                        onValueChange = { signerName = it },
                        label = { Text(stringResource(R.string.editor_signature_signer_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                // The desktop signature dialog (.uno:Signature) has no bundled layout, so only the
                // app's own ODF package signing is offered.
                if (isOpenDocument) {
                    Button(
                        onClick = { onSignDocument(signerName.trim()) },
                        enabled = signerName.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.editor_signature_sign_button)) }
                }
            }
        }
    }
}

@StringRes
private fun signatureStateLabel(state: SignatureState): Int = when (state) {
    SignatureState.NONE -> R.string.editor_signature_state_none
    SignatureState.VALID -> R.string.editor_signature_state_valid
    SignatureState.INVALID -> R.string.editor_signature_state_invalid
    SignatureState.PARTIAL -> R.string.editor_signature_state_partial
    SignatureState.UNTRUSTED_CERT -> R.string.editor_signature_state_untrusted
    SignatureState.UNVERIFIABLE -> R.string.editor_signature_state_unverifiable
}

@Composable
fun SyncConflictDialog(
    conflict: CloudSyncConflict,
    canCompare: Boolean,
    onKeepMine: () -> Unit,
    onReloadOrigin: () -> Unit,
    onCompareNow: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(stringResource(R.string.editor_conflict_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm)) {
                Text(
                    text = stringResource(
                        R.string.editor_conflict_message,
                        conflict.remoteDisplayName,
                        conflict.conflictCopyUri.raw.substringAfterLast('/'),
                    ),
                )
                Button(
                    onClick = onKeepMine,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.editor_conflict_keep_mine_action))
                }
                FilledTonalButton(
                    onClick = onReloadOrigin,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.editor_conflict_reload_origin_action))
                }
                if (canCompare) {
                    OutlinedButton(
                        onClick = onCompareNow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.editor_conflict_compare_action))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.editor_dialog_cancel))
            }
        },
    )
}

@Preview(showBackground = true)
@Composable
private fun ConflictDialogPreview() {
    LibreTheme {
        SyncConflictDialog(
            conflict = CloudSyncConflict(
                originUri = DocumentUri("file:///Spec.odt"),
                conflictCopyUri = DocumentUri("file:///Spec_conflict_1700000.odt"),
                remoteDisplayName = "Spec.odt",
                detectedAtEpochMillis = 0L,
            ),
            canCompare = true,
            onKeepMine = {},
            onReloadOrigin = {},
            onCompareNow = {},
            onDismiss = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun SignatureSummaryPreview() {
    LibreTheme {
        Surface {
            Column(modifier = Modifier.padding(LibreSpacing.md)) {
                val sample = DocumentSecurityState(
                    isPasswordEncrypted = true,
                    signatureState = SignatureState.VALID,
                    signatures = listOf(
                        X509CertificateSummary(
                            subjectDn = "CN=Kim",
                            issuerDn = "CN=LibreProject CA",
                            serialHex = "A1B2C3D4",
                            validFromIso = "2026-01-01T00:00:00Z",
                            validUntilIso = "2027-01-01T00:00:00Z",
                            sha256Fingerprint = "AB:CD:EF:01:23:45:67:89",
                        ),
                    ),
                )
                Text(text = "${sample.signatureState} (${sample.signatures.size})")
            }
        }
    }
}
