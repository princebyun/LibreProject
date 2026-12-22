package com.libreproject.core.lok

import com.libreproject.core.model.TrackedChange
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Parses `getCommandValues(".uno:AcceptTrackedChanges")`. */
internal object TrackedChangesParser {
    const val COMMAND = ".uno:AcceptTrackedChanges"

    fun parse(rawJson: String): List<TrackedChange> {
        val redlines = (Json.parseToJsonElement(rawJson) as? JsonObject)?.get("redlines") as? JsonArray ?: return emptyList()
        return redlines.mapNotNull { element ->
            val redline = element as? JsonObject ?: return@mapNotNull null
            fun text(name: String) = (redline[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
            TrackedChange(
                // Called an index, but it is the change's lasting id.
                id = text("index").toLongOrNull() ?: return@mapNotNull null,
                kind = kindOf(text("type")),
                author = text("author"),
                dateTime = text("dateTime").replace('T', ' ').take(DATE_AND_MINUTES),
                excerpt = text("description").quoted(),
            )
        }
    }

    private fun kindOf(type: String): TrackedChange.Kind = when (type) {
        "Insert" -> TrackedChange.Kind.INSERTED
        "Delete" -> TrackedChange.Kind.DELETED
        "Format" -> TrackedChange.Kind.FORMATTED
        "ParagraphFormat", "Style" -> TrackedChange.Kind.PARAGRAPH
        "TextTable" -> TrackedChange.Kind.TABLE
        else -> TrackedChange.Kind.OTHER
    }

    /** The description is an English sentence around the changed words: `Inserted “words”`. */
    private fun String.quoted(): String {
        val start = indexOf('“')
        val end = lastIndexOf('”')
        return if (start in 0 until end) substring(start + 1, end).trim() else ""
    }

    private const val DATE_AND_MINUTES = 16
}
