package com.libreproject.feature.basestudio

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.libreproject.core.model.DocumentUri

/** Opens the system file pickers for CSV files and `.odb` Save As; each result comes back as a [BaseStudioIntent]. */
class BaseCsvPickers(
    val pickSource: () -> Unit = {},
    val pickTarget: (tableName: String) -> Unit = {},
    val pickSaveAsTarget: (suggestedName: String) -> Unit = {},
)

/** File managers report CSV files under many types, some only as unknown data. */
private val CSV_SOURCE_TYPES = arrayOf(
    "text/csv",
    "text/comma-separated-values",
    "text/tab-separated-values",
    "text/plain",
    "application/csv",
    "application/vnd.ms-excel",
    "application/octet-stream",
)

private const val ODB_MIME = "application/vnd.oasis.opendocument.database"

@Composable
internal fun rememberBaseCsvPickers(
    isOpenInAnotherWindow: (DocumentUri) -> Boolean,
    onTargetInUse: () -> Unit,
    onIntent: (BaseStudioIntent) -> Unit,
): BaseCsvPickers {
    val sourceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { source ->
        if (source != null) onIntent(BaseStudioIntent.ReadCsv(DocumentUri(source.toString())))
    }
    // The picker can outlive this Activity: the result still has to know which table was meant.
    var pendingTable by rememberSaveable { mutableStateOf<String?>(null) }
    val targetLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { picked ->
        val tableName = pendingTable
        pendingTable = null
        if (picked != null && tableName != null) {
            val target = DocumentUri(picked.toString())
            if (isOpenInAnotherWindow(target)) onTargetInUse() else onIntent(BaseStudioIntent.ExportCsv(tableName, target))
        }
    }
    val saveAsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ODB_MIME)) { picked ->
        if (picked != null) {
            val target = DocumentUri(picked.toString())
            if (isOpenInAnotherWindow(target)) onTargetInUse() else onIntent(BaseStudioIntent.SaveDatabaseAs(target))
        }
    }
    return BaseCsvPickers(
        pickSource = { sourceLauncher.launch(CSV_SOURCE_TYPES) },
        pickTarget = { tableName ->
            pendingTable = tableName
            targetLauncher.launch("$tableName.csv")
        },
        pickSaveAsTarget = { suggestedName ->
            val withExt = if (suggestedName.endsWith(".odb", ignoreCase = true)) suggestedName else "$suggestedName.odb"
            saveAsLauncher.launch(withExt)
        },
    )
}
