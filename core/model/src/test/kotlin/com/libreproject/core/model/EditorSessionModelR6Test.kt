package com.libreproject.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditorSessionModelR6Test {

    @Test
    fun commentCommands_areTheOpenApplicationsOwn() {
        val writer = CommentCommandSet.forFamily(DocumentFamily.WRITER)
        assertEquals(".uno:ReplyComment", writer.reply?.command)
        assertEquals(".uno:ResolveComment", writer.resolve?.command)
        assertEquals(".uno:DeleteComment", writer.delete?.command)

        // Calc cell notes: no threads, no resolve state.
        val calc = CommentCommandSet.forFamily(DocumentFamily.CALC)
        assertNull(calc.reply)
        assertNull(calc.resolve)
        assertEquals(".uno:DeleteNote", calc.delete?.command)

        for (family in listOf(DocumentFamily.IMPRESS, DocumentFamily.DRAW)) {
            val annotations = CommentCommandSet.forFamily(family)
            assertEquals(".uno:ReplyToAnnotation", annotations.reply?.command)
            assertNull(annotations.resolve)
            assertEquals(".uno:DeleteAnnotation", annotations.delete?.command)
        }
    }

    @Test
    fun slideSelection_followsTheSlideWhenOthersMoveOrDisappear() {
        val state = ImpressDrawState(selectedSlideHashes = setOf("b", "c"))
        val deck = listOf(DocumentPart(0, "1", "a"), DocumentPart(1, "2", "b"), DocumentPart(2, "3", "c"))
        assertEquals(setOf(1, 2), state.selectedSlideIndices(deck))

        // Slide "a" was deleted (e.g. by Undo of an insert): the selection moves with "b" and "c".
        val shifted = listOf(DocumentPart(0, "2", "b"), DocumentPart(1, "3", "c"))
        assertEquals(setOf(0, 1), state.selectedSlideIndices(shifted))

        // "c" moved to the front, "b" is gone: only "c" stays selected, at its new position.
        val reordered = listOf(DocumentPart(0, "3", "c"), DocumentPart(1, "1", "a"))
        assertEquals(setOf(0), state.selectedSlideIndices(reordered))
    }
}
