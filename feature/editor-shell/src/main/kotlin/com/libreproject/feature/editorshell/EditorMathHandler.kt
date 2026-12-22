package com.libreproject.feature.editorshell

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.math.insertStarMathToken
import kotlinx.coroutines.flow.update

/** The StarMath editor: a formula inside another document, or the formula an `.odf` consists of. */
internal class EditorMathHandler(
    host: EditorHost,
    markModified: () -> Unit,
) : EditorDomainHandler(host, markModified) {

    fun handle(intent: EditorIntent.Formula) {
        when (intent) {
            is EditorIntent.UpdateStarMathMarkup -> {
                if (editableSession() == null) return
                uiState.update { current ->
                    current.copy(
                        starMathState = current.starMathState.copy(
                            markupText = intent.markup,
                            cursorPosition = intent.markup.length,
                            isDirty = true,
                        ),
                    )
                }
                storeFormulaDocument(redraw = false)
            }
            is EditorIntent.UpdateStarMathCursor -> {
                uiState.update { current ->
                    val maxLen = current.starMathState.markupText.length
                    current.copy(
                        starMathState = current.starMathState.copy(
                            cursorPosition = intent.cursorPosition.coerceIn(0, maxLen),
                        ),
                    )
                }
            }
            is EditorIntent.InsertStarMathSymbol -> {
                if (editableSession() == null) return
                uiState.update { current ->
                    val cur = current.starMathState
                    val (nextText, nextCursor) = insertStarMathToken(cur.markupText, cur.cursorPosition, intent.token)
                    current.copy(
                        starMathState = cur.copy(
                            markupText = nextText,
                            cursorPosition = nextCursor,
                            isDirty = true,
                        ),
                    )
                }
                storeFormulaDocument(redraw = false)
            }
            is EditorIntent.CommitStarMathMarkup -> commitStarMathMarkup(intent.markup)
        }
    }

    private fun commitStarMathMarkup(markup: String) {
        val session = editableSession() ?: return
        if (markup.isBlank()) return
        uiState.update { current ->
            current.copy(
                starMathState = current.starMathState.copy(
                    markupText = markup,
                    cursorPosition = markup.length,
                    isDirty = false,
                ),
            )
        }
        if (session.family == DocumentFamily.MATH) {
            storeFormulaDocument(redraw = true)
        } else {
            // Math has no "select all", and typing into it does not reach the formula text. While a
            // formula is open inside another document the engine routes the command to it; Writer, Calc
            // and Impress do not know the command, so it can never overwrite the document around it.
            editUno(UnoCommand.MATH_SET_FORMULA, mapOf("ConfigName" to UnoArgValue.Str(markup)))
        }
    }

    /**
     * Puts the text of the formula panel into an open `.odf`; does nothing for a formula inside another
     * document. Every change is stored, so saving or leaving never drops text that was typed but not
     * applied; only applying it ([redraw]) paints it, because a half-typed formula shows as an error.
     */
    private fun storeFormulaDocument(redraw: Boolean) {
        val session = editableSession()?.takeIf { it.family == DocumentFamily.MATH } ?: return
        val markup = uiState.value.starMathState.markupText
        launchEngine { gateway.setFormulaMarkup(session.sessionId, markup, redraw).getOrThrow() }
        markModified()
    }
}
