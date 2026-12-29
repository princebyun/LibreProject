package com.libreproject.feature.editorshell

import com.libreproject.core.common.JsDialogTreeMerger
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.LineSpacing
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.StarMathState
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.UnoCommand

/**
 * Pure reduction of engine callbacks into [EditorUiState]. Callbacks that need more than a state
 * change (`.uno:ModifiedStatus`, engine errors) are handled by [EditorSessionController] instead;
 * events this reducer does not know leave the state as it is.
 */
internal object EditorLokEventReducer {

    fun reduce(current: EditorUiState, event: LokCallbackEvent): EditorUiState = when (event) {
        is LokCallbackEvent.ContextChanged -> {
            val isChart = event.context == EditingContext.EMBEDDED_CHART
            val isFormula = event.context == EditingContext.EMBEDDED_MATH
            val oleActive = isChart || isFormula
            // The engine cannot report the text of a formula inside a document, so the panel must not
            // keep the markup of the formula edited before (applying it would overwrite this one).
            val entersEmbeddedFormula = isFormula && current.session?.family != DocumentFamily.MATH &&
                !(current.isInPlaceOleActive && current.activeContext == EditingContext.EMBEDDED_MATH)
            current.copy(
                starMathState = if (entersEmbeddedFormula) StarMathState() else current.starMathState,
                activeContext = event.context,
                isInPlaceOleActive = oleActive,
                calcState = current.calcState.copy(activeChartEditing = isChart),
            )
        }
        is LokCallbackEvent.SelectionChanged -> {
            val highlights = event.overlay.searchHighlightRects
            val nextSearch = current.searchBarState?.let { sb ->
                // The marks of the search before are reported again with every move of the cursor.
                if (highlights.isNotEmpty() && highlights != current.selectionOverlay.searchHighlightRects) {
                    sb.copy(matchCount = highlights.size, notFound = false)
                } else {
                    sb
                }
            }
            val cell = event.overlay.cellCursor
            val nextCalc = if (cell != null) {
                current.calcState.copy(
                    activeAddressLabel = cell.addressLabel.ifBlank { current.calcState.activeAddressLabel },
                    engineFormulaText = cell.formulaText,
                    formulaInputText = if (current.calcState.isFormulaEditing) {
                        current.calcState.formulaInputText
                    } else {
                        cell.formulaText
                    },
                )
            } else {
                current.calcState
            }
            val prevGraphic = current.selectionOverlay.graphicSelection
            val nextGraphic = event.overlay.graphicSelection
            val nextRotateMode = when {
                nextGraphic == null -> false
                nextGraphic.isRotateMode -> true
                // Engine dropped Ref1 (left SdrDragMode::Rotate back to SdrDragMode::Move).
                prevGraphic?.rotationPivot != null && nextGraphic.rotationPivot == null -> false
                else -> current.isGraphicRotateMode
            }
            val reconciledOverlay = if (nextGraphic != null && nextGraphic.isRotateMode != nextRotateMode) {
                event.overlay.copy(graphicSelection = nextGraphic.copy(isRotateMode = nextRotateMode))
            } else {
                event.overlay
            }.let {
                // The engine never takes the marks of a search back, and going to a heading may search too.
                if (current.searchBarState == null) it.copy(searchHighlightRects = emptyList()) else it
            }
            current.copy(
                selectionOverlay = reconciledOverlay,
                isGraphicRotateMode = nextRotateMode,
                searchBarState = nextSearch,
                calcState = nextCalc,
            )
        }
        is LokCallbackEvent.CalcFormulaOrAddressChanged -> {
            val curCalc = current.calcState
            val nextEngineFormula = event.formulaText ?: curCalc.engineFormulaText
            current.copy(
                calcState = curCalc.copy(
                    activeAddressLabel = event.addressLabel ?: curCalc.activeAddressLabel,
                    engineFormulaText = nextEngineFormula,
                    formulaInputText = if (curCalc.isFormulaEditing) curCalc.formulaInputText else nextEngineFormula,
                ),
            )
        }
        is LokCallbackEvent.DocumentSizeOrPartsChanged -> current.copy(
            session = current.session?.copy(
                documentSizeTwips = event.sizeTwips,
                currentPartIndex = event.currentPart,
                parts = event.parts,
                pageOrPartCount = event.parts.size,
            ),
            calcState = current.calcState.copy(sheetGeometry = event.sheetGeometry),
            impressDrawState = current.impressDrawState.copy(viewMode = event.slideViewMode),
            activeContext = when {
                event.slideViewMode == current.impressDrawState.viewMode -> current.activeContext
                event.slideViewMode == SlideViewMode.MASTER -> EditingContext.MASTER_PAGE
                current.session?.family == DocumentFamily.DRAW -> EditingContext.DRAW_SHAPE
                else -> EditingContext.SLIDE_PAGE
            },
        )
        is LokCallbackEvent.UnoStateChanged -> applyUnoState(current, event.command, event.rawStateValue)
        is LokCallbackEvent.JsDialogUpdated -> {
            val payload = event.payload
            when {
                payload.actionType == JsDialogActionType.CLOSE -> current.copy(
                    activeModalJsDialog = JsDialogTreeMerger.applyUpdate(current.activeModalJsDialog, payload),
                    activePopupJsDialog = JsDialogTreeMerger.applyUpdate(current.activePopupJsDialog, payload),
                    activeSidebarJsDialog = JsDialogTreeMerger.applyUpdate(current.activeSidebarJsDialog, payload),
                )
                payload.kind == JsDialogKind.NOTEBOOKBAR -> current
                payload.actionType == JsDialogActionType.PARTIAL_CONTROL_UPDATE -> when (payload.dialogId) {
                    current.activeSidebarJsDialog?.dialogId -> current.copy(
                        activeSidebarJsDialog = JsDialogTreeMerger.applyUpdate(current.activeSidebarJsDialog, payload),
                    )
                    current.activePopupJsDialog?.dialogId -> current.copy(
                        activePopupJsDialog = JsDialogTreeMerger.applyUpdate(current.activePopupJsDialog, payload),
                    )
                    current.activeModalJsDialog?.dialogId -> current.copy(
                        activeModalJsDialog = JsDialogTreeMerger.applyUpdate(current.activeModalJsDialog, payload),
                    )
                    else -> current
                }
                payload.kind == JsDialogKind.SIDEBAR_DECK -> current.copy(
                    activeSidebarJsDialog = JsDialogTreeMerger.applyUpdate(current.activeSidebarJsDialog, payload),
                )
                payload.kind == JsDialogKind.POPUP -> current.copy(
                    activePopupJsDialog = JsDialogTreeMerger.applyUpdate(current.activePopupJsDialog, payload),
                )
                else -> current.copy(
                    activeModalJsDialog = JsDialogTreeMerger.applyUpdate(current.activeModalJsDialog, payload),
                )
            }
        }
        is LokCallbackEvent.CommentsUpdated -> {
            val validSelection = current.selectedCommentId?.takeIf { id -> event.comments.any { it.id == id } }
            current.copy(comments = event.comments, selectedCommentId = validSelection)
        }
        is LokCallbackEvent.TrackedChangesChanged -> current.copy(
            trackChangesState = current.trackChangesState.copy(
                changesRevision = current.trackChangesState.changesRevision + 1,
            ),
        )
        is LokCallbackEvent.StatusIndicatorChanged -> current.copy(
            engineProgress = event.percent?.let { percent ->
                // Only the start names the step.
                EngineProgress(percent, event.label ?: current.engineProgress?.label)
            },
        )
        is LokCallbackEvent.ContentControlChanged -> current.copy(contentControl = event.control)
        is LokCallbackEvent.SearchNotFound -> current.copy(
            searchBarState = current.searchBarState?.copy(matchCount = 0, notFound = true),
        )
        else -> current
    }

    /** A `.uno:` state broadcast: toggles, undo/redo availability, font and paragraph state. */
    fun applyUnoState(current: EditorUiState, command: UnoCommand, rawState: String): EditorUiState {
        val trimmed = rawState.trim()
        val boolVal = trimmed.equals("true", ignoreCase = true)
        return when (command) {
            UnoCommand.TRACK_CHANGES -> current.copy(
                trackChangesState = current.trackChangesState.copy(isRecording = boolVal),
            )
            UnoCommand.SHOW_TRACKED_CHANGES -> current.copy(
                trackChangesState = current.trackChangesState.copy(isShowingChanges = boolVal),
            )
            UnoCommand.CALC_AUTO_FILTER -> current.copy(
                calcState = current.calcState.copy(isAutoFilterActive = boolVal),
            )
            UnoCommand.PAGE_ORIENTATION -> current.copy(
                isPageLandscape = when (trimmed) {
                    "IsLandscape" -> true
                    "IsPortrait" -> false
                    else -> current.isPageLandscape
                },
            )
            UnoCommand.STATE_WORD_COUNT -> current.copy(wordCount = EngineStatusText.wordCount(trimmed))
            UnoCommand.STATE_TABLE_CELL -> current.copy(
                calcState = current.calcState.copy(selectionSummary = EngineStatusText.calcSummary(trimmed)),
            )
            UnoCommand.CALC_FREEZE_PANES -> current.copy(
                calcState = if (boolVal) {
                    current.calcState.copy(isFrozenPanes = true)
                } else {
                    current.calcState.withFrozenPanes(columns = 0, rows = 0)
                },
            )
            UnoCommand.CALC_FREEZE_PANES_COLUMN -> {
                val columns = frozenCount(trimmed) ?: return current
                current.copy(calcState = current.calcState.withFrozenPanes(columns, current.calcState.frozenRowCount))
            }
            UnoCommand.CALC_FREEZE_PANES_ROW -> {
                val rows = frozenCount(trimmed) ?: return current
                current.copy(calcState = current.calcState.withFrozenPanes(current.calcState.frozenColumnCount, rows))
            }
            UnoCommand.TOGGLE_OBJECT_ROTATE_MODE -> {
                val activeGraphic = current.selectionOverlay.graphicSelection
                val effectiveRotate = boolVal || activeGraphic?.rotationPivot != null
                current.copy(
                    isGraphicRotateMode = effectiveRotate,
                    selectionOverlay = if (activeGraphic != null) {
                        current.selectionOverlay.copy(
                            graphicSelection = activeGraphic.copy(isRotateMode = effectiveRotate),
                        )
                    } else {
                        current.selectionOverlay
                    },
                )
            }
            else -> current.copy(formattingState = applyFormattingState(current, command, trimmed, boolVal))
        }
    }

    /** `<frozen count> / <sheet index>`; null when the engine reports no value. */
    private fun frozenCount(state: String): Int? = state.substringBefore('/').trim().toIntOrNull()

    private fun applyFormattingState(
        current: EditorUiState,
        command: UnoCommand,
        trimmed: String,
        boolVal: Boolean,
    ) = current.formattingState.let { fmt ->
        when (command) {
            UnoCommand.BOLD -> fmt.copy(isBold = boolVal)
            UnoCommand.ITALIC -> fmt.copy(isItalic = boolVal)
            UnoCommand.UNDERLINE -> fmt.copy(isUnderline = boolVal)
            UnoCommand.STRIKEOUT -> fmt.copy(isStrikeout = boolVal)
            UnoCommand.UNDO -> fmt.copy(canUndo = trimmed.isNotEmpty() && !trimmed.equals("disabled", ignoreCase = true))
            UnoCommand.REDO -> fmt.copy(canRedo = trimmed.isNotEmpty() && !trimmed.equals("disabled", ignoreCase = true))
            UnoCommand.CHAR_FONT_NAME -> {
                val parsedFont = trimmed.substringBefore(';').trim()
                if (parsedFont.isNotEmpty() && !parsedFont.equals("disabled", ignoreCase = true)) {
                    fmt.copy(fontName = parsedFont)
                } else {
                    fmt
                }
            }
            UnoCommand.FONT_HEIGHT -> {
                val parsedSize = trimmed.substringBefore(' ').toFloatOrNull()
                if (parsedSize != null && parsedSize > 0f) fmt.copy(fontSizePt = parsedSize) else fmt
            }
            UnoCommand.LEFT_PARA -> if (boolVal) fmt.copy(alignment = TextAlignment.LEFT) else fmt
            UnoCommand.CENTER_PARA -> if (boolVal) fmt.copy(alignment = TextAlignment.CENTER) else fmt
            UnoCommand.RIGHT_PARA -> if (boolVal) fmt.copy(alignment = TextAlignment.RIGHT) else fmt
            UnoCommand.JUSTIFY_PARA -> if (boolVal) fmt.copy(alignment = TextAlignment.JUSTIFY) else fmt
            UnoCommand.DEFAULT_BULLET -> fmt.copy(isBulletedList = boolVal)
            UnoCommand.DEFAULT_NUMBERING -> fmt.copy(isNumberedList = boolVal)
            UnoCommand.CHAR_COLOR -> fmt.copy(fontColorRgb = EngineStatusText.rgb(trimmed))
            UnoCommand.CHAR_BACK_COLOR -> fmt.copy(highlightRgb = EngineStatusText.rgb(trimmed))
            UnoCommand.CALC_BACKGROUND_COLOR -> fmt.copy(cellBackgroundRgb = EngineStatusText.rgb(trimmed))
            LineSpacing.SINGLE.command, LineSpacing.ONE_AND_HALF.command, LineSpacing.DOUBLE.command -> {
                val spacing = LineSpacing.entries.first { it.command == command }
                when {
                    boolVal -> fmt.copy(lineSpacing = spacing)
                    // Each spacing reports on its own: "off" only counts for the one shown.
                    fmt.lineSpacing == spacing -> fmt.copy(lineSpacing = null)
                    else -> fmt
                }
            }
            else -> fmt
        }
    }
}
