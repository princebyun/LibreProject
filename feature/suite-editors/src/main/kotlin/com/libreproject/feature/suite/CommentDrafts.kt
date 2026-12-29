package com.libreproject.feature.suite

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf

/** Comments and replies being written. Kept outside the comments panel, which goes with what is typed when it closes. */
@Stable
class CommentDrafts internal constructor(initial: List<Pair<String, String>> = emptyList()) {
    private val texts = mutableStateMapOf<String, String>().apply { putAll(initial) }

    /** The reply to the comment [parentId], or the new comment when it is `null`. */
    operator fun get(parentId: String?): String = texts[parentId.orEmpty()].orEmpty()

    operator fun set(parentId: String?, text: String) {
        if (text.isEmpty()) texts.remove(parentId.orEmpty()) else texts[parentId.orEmpty()] = text
    }

    internal companion object {
        val Saver = listSaver<CommentDrafts, String>(
            save = { drafts -> drafts.texts.flatMap { (id, text) -> listOf(id, text) } },
            restore = { saved -> CommentDrafts(saved.chunked(2) { (id, text) -> id to text }) },
        )
    }
}

val LocalCommentDrafts = staticCompositionLocalOf { CommentDrafts() }

/** The drafts of the document [documentKey]. */
@Composable
fun rememberCommentDrafts(documentKey: String?): CommentDrafts =
    rememberSaveable(documentKey, saver = CommentDrafts.Saver) { CommentDrafts() }
