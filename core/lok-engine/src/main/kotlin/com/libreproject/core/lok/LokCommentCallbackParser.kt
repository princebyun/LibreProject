package com.libreproject.core.lok

import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Thread-safe per-session accumulator parsing upstream LibreOfficeKit `LOK_CALLBACK_COMMENT` (32)
 * Add / Modify / Remove / batch JSON notifications into ordered [DocumentComment] lists.
 */
internal class SessionCommentStore {

    private val lock = Any()
    private val commentsById = LinkedHashMap<String, DocumentComment>()

    fun currentComments(): List<DocumentComment> = synchronized(lock) {
        commentsById.values.toList()
    }

    fun applyPayload(rawJson: String): List<DocumentComment>? = synchronized(lock) {
        val root = runCatching { json.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return null

        // The whole list: an array in Writer and Calc, an object with one member per comment in Impress and Draw.
        val batch = when (val comments = root["comments"]) {
            is JsonArray -> comments
            is JsonObject -> comments.values
            // The engine leaves the list of an empty document out or writes it as "".
            else -> if (comments != null) emptyList() else null
        }
        if (batch != null) {
            commentsById.clear()
            for (elem in batch) {
                val obj = elem as? JsonObject ?: continue
                parseCommentObject(obj)?.let { comment ->
                    commentsById[comment.id] = comment
                }
            }
            return commentsById.values.toList()
        }

        // Incremental event: {"comment": {"action": "Add"|"Modify"|"Remove", ...}}
        val commentObj = root["comment"] as? JsonObject ?: return null
        val action = commentObj["action"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
        val id = commentObj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return null

        when (action) {
            "remove", "delete" -> {
                commentsById.remove(id)
                commentsById.values.toList()
            }
            "add", "modify", "resolve", "redlineddeletion", "" -> {
                val existing = commentsById[id]
                val parsed = parseCommentObject(commentObj, existing) ?: return null
                commentsById[id] = parsed
                commentsById.values.toList()
            }
            else -> null
        }
    }

    private fun parseCommentObject(
        obj: JsonObject,
        existing: DocumentComment? = null,
    ): DocumentComment? {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return null
        val author = obj["author"]?.jsonPrimitive?.contentOrNull ?: existing?.author.orEmpty()
        val dateTime = obj["dateTime"]?.jsonPrimitive?.contentOrNull ?: existing?.dateTime.orEmpty()
        // Writer sends the text as HTML only.
        val text = obj["text"]?.jsonPrimitive?.contentOrNull
            ?: obj["html"]?.jsonPrimitive?.contentOrNull?.let(CommentHtml::toPlainText)
            ?: existing?.text.orEmpty()
        // ".uno:ViewAnnotations" and current engines name it "parentId"; older ones "parent".
        val parentRaw = (obj["parentId"] ?: obj["parent"])?.jsonPrimitive?.contentOrNull?.trim()
        val parentId = when {
            parentRaw == null -> existing?.parentId
            parentRaw.isEmpty() || parentRaw == "0" -> null
            else -> parentRaw
        }
        val resolvedPrim = obj["resolved"]?.jsonPrimitive
        val resolved = resolvedPrim?.booleanOrNull
            ?: resolvedPrim?.contentOrNull?.equals("true", ignoreCase = true)
            ?: existing?.resolved
            ?: false
        val anchorRect = (obj["anchorPos"] ?: obj["rectangle"])?.jsonPrimitive?.contentOrNull?.let(::parseAnchorRect)
            ?: existing?.anchorRect

        return DocumentComment(
            id = id,
            author = author,
            dateTime = dateTime,
            text = text,
            anchorRect = anchorRect,
            parentId = parentId,
            resolved = resolved,
            partIndex = obj["tab"]?.jsonPrimitive?.contentOrNull?.trim()?.toIntOrNull() ?: existing?.partIndex,
            cell = obj["cellRange"]?.jsonPrimitive?.contentOrNull?.let(::parseCell) ?: existing?.cell,
            pageId = obj["parthash"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: existing?.pageId,
        )
    }

    /** `"<column> <row> <column> <row>"`, 0-based: the first cell of a merged area. */
    private fun parseCell(raw: String): CalcCell? {
        val nums = raw.split(' ', ',').mapNotNull { it.trim().toIntOrNull() }
        return if (nums.size < 2) null else CalcCell(column = nums[0], row = nums[1])
    }

    private fun parseAnchorRect(raw: String): TwipRect? {
        val nums = raw.split(',').mapNotNull { it.trim().toLongOrNull() }
        if (nums.size < 4 || nums[3] <= 0L) return null
        return TwipRect(
            x = Twip(nums[0]),
            y = Twip(nums[1]),
            width = Twip(nums[2].coerceAtLeast(0L)),
            height = Twip(nums[3]),
        )
    }

    companion object {
        const val CALLBACK_COMMENT = LokCallbackType.COMMENT
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}
