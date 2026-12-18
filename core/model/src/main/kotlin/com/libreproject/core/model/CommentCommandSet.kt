package com.libreproject.core.model

/**
 * The engine commands that edit comments. Each LibreOffice application names them differently
 * (Writer comments, Calc cell notes, Impress/Draw annotations), and a command another
 * application owns is silently ignored. `null` means the application has no such action:
 * Calc notes have no replies, and only Writer comments can be resolved.
 */
data class CommentCommandSet(
    val reply: UnoCommand?,
    val resolve: UnoCommand?,
    val delete: UnoCommand?,
) {
    companion object {
        fun forFamily(family: DocumentFamily): CommentCommandSet = when (family) {
            DocumentFamily.WRITER -> CommentCommandSet(
                reply = UnoCommand.REPLY_COMMENT,
                resolve = UnoCommand.RESOLVE_COMMENT,
                delete = UnoCommand.DELETE_COMMENT,
            )
            DocumentFamily.CALC -> CommentCommandSet(reply = null, resolve = null, delete = UnoCommand.DELETE_NOTE)
            DocumentFamily.IMPRESS, DocumentFamily.DRAW -> CommentCommandSet(
                reply = UnoCommand.REPLY_TO_ANNOTATION,
                resolve = null,
                delete = UnoCommand.DELETE_ANNOTATION,
            )
            DocumentFamily.MATH, DocumentFamily.BASE -> CommentCommandSet(reply = null, resolve = null, delete = null)
        }
    }
}
