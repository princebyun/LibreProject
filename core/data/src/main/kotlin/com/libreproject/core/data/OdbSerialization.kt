package com.libreproject.core.data

import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbTableData
import kotlinx.serialization.Serializable

/** Table data as stored inside an app-managed `.odb` and in recovery drafts. */
@Serializable
internal data class SerializedOdbColumn(
    val name: String,
    val type: String = "TEXT",
    val isPrimaryKey: Boolean = false,
)

@Serializable
internal data class SerializedOdbTable(
    val name: String,
    val columns: List<SerializedOdbColumn>,
    val rows: List<List<String>>,
)

@Serializable
internal data class SerializedOdbPayload(
    val tables: List<SerializedOdbTable> = emptyList(),
)

internal fun OdbTableData.toSerialized() = SerializedOdbTable(
    name = name,
    columns = columns.map { SerializedOdbColumn(it.name, it.type, it.isPrimaryKey) },
    rows = rows,
)

internal fun SerializedOdbTable.toDomain() = OdbTableData(
    name = name,
    columns = columns.map { OdbColumnSpec(it.name, it.type, it.isPrimaryKey) },
    rows = rows,
)
