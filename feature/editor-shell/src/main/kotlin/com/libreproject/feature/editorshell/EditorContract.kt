package com.libreproject.feature.editorshell

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.libreproject.core.canvas.LongPressDragPhase
import com.libreproject.core.canvas.SelectionHandleKind
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CloudSyncConflict
import com.libreproject.core.model.ContentControl
import com.libreproject.core.model.ContentControlInput
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentHeading
import com.libreproject.core.model.DocumentOutlineState
import com.libreproject.core.model.DocumentSecurityState
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.ImpressDrawState
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.PresentationInkStroke
import com.libreproject.core.model.ReadingText
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.StarMathState
import com.libreproject.core.model.StyleFamily
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.WordCount

@Immutable
sealed interface ReadingViewState {
    data object Loading : ReadingViewState
    data object Failed : ReadingViewState
    data class Ready(val text: ReadingText) : ReadingViewState
}

/** What the engine says about a long step: [percent] from 0 to 100, [label] in the engine's words. */
@Immutable
data class EngineProgress(val percent: Int, val label: String? = null)

@Immutable
data class EditorUiState(
    val loadingPhase: LoadingPhase = LoadingPhase.Initializing,
    val session: DocumentSession? = null,
    val activeContext: EditingContext = EditingContext.DEFAULT,
    val selectionOverlay: SelectionOverlayState = SelectionOverlayState(),
    /** The primary mouse button is held on the page: nothing around it may move the page meanwhile. */
    val isMousePressed: Boolean = false,
    val formattingState: FormattingToolbarState = FormattingToolbarState(),
    /** Family names of the fonts the user imported (Font vault), offered next to the standard ones. */
    val customFontFamilies: List<String> = emptyList(),
    val comments: List<DocumentComment> = emptyList(),
    val selectedCommentId: String? = null,
    val trackChangesState: TrackChangesState = TrackChangesState(),
    /** Writer only: the form field the cursor is in, when it is filled by choosing. */
    val contentControl: ContentControl? = null,
    /** Every style of the document; read when the styles deck opens. */
    val styleNames: Map<StyleFamily, List<String>> = emptyMap(),
    /** Writer only: the headings, read when the navigator opens. */
    val outline: DocumentOutlineState = DocumentOutlineState(),
    /** Writer only: the document as plain paragraphs; `null` while that screen is closed. */
    val readingView: ReadingViewState? = null,
    val calcState: CalcSpreadsheetState = CalcSpreadsheetState(),
    val impressDrawState: ImpressDrawState = ImpressDrawState(),
    val starMathState: StarMathState = StarMathState(),
    val zoomPercent: Int = 100,
    /** The user's setting for newly opened documents; `null` = fitted. */
    val openZoomMilli: Int? = null,
    /** Writer only, once the engine reported it. */
    val wordCount: WordCount? = null,
    /** Writer only: orientation of the page at the cursor, once the engine reported it. */
    val isPageLandscape: Boolean? = null,
    val activeInspectorSheet: InspectorDeckType? = null,
    val activeModalJsDialog: JsDialogPayload? = null,
    val activePopupJsDialog: JsDialogPayload? = null,
    val activeSidebarJsDialog: JsDialogPayload? = null,
    val isInPlaceOleActive: Boolean = false,
    /** True while LibreOffice's draw view is in native `.uno:ToggleObjectRotateMode`. */
    val isGraphicRotateMode: Boolean = false,
    val syncStatus: SyncBadgeState = SyncBadgeState.SAVED,
    val isExporting: Boolean = false,
    val isPrinting: Boolean = false,
    val isSigning: Boolean = false,
    /** The engine is loading, calculating or writing and reports how far it is; `null` otherwise. */
    val engineProgress: EngineProgress? = null,
    /** The engine has not come back from one call for so long that the user is asked what to do. */
    val isEngineStalled: Boolean = false,
    /** The user looks at a document that could be edited: `session.isReadOnly` until they choose to. */
    val isViewMode: Boolean = false,
    /** `true` while Back is saving and closing the session; blocks further edits and shows progress. */
    val isClosing: Boolean = false,
    /** Prompt shown when leaving an embedded StarMath object with unapplied markup. */
    val showPendingFormulaDiscardDialog: Boolean = false,
    val searchBarState: SearchBarState? = null,
    val recoveredFromCrash: Boolean = false,
    /** `false` when the place the document came from refuses writes. */
    val isOriginWritable: Boolean = true,
    /** `true` when the backing storage supports renaming this document in place (G10). */
    val isOriginRenameable: Boolean = false,
    /** Why the engine could not start (technical, untranslated); `null` when it runs or is not included. */
    val engineFailure: String? = null,
    val securityState: DocumentSecurityState = DocumentSecurityState(),
    val activeConflict: CloudSyncConflict? = null,
    /** Remembered after dismissing the conflict dialog so tapping the Conflict badge reopens it. */
    val latestConflict: CloudSyncConflict? = null,
) {
    /** Where the match of the last search is. */
    val searchMatchRect: TwipRect?
        get() = when (session?.family) {
            // Replacing moves on to the next match without marking it.
            DocumentFamily.WRITER -> selectionOverlay.caretRect
            DocumentFamily.CALC -> selectionOverlay.cellCursor?.bounds
            else -> selectionOverlay.searchHighlightRects.firstOrNull()
        }

    sealed interface LoadingPhase {
        data object Initializing : LoadingPhase
        data class PasswordPrompt(
            val isToModify: Boolean,
            /** The password just submitted was rejected. */
            val wrongPassword: Boolean = false,
        ) : LoadingPhase
        data object Ready : LoadingPhase
        /** Document session has been cleanly closed; the host Activity should finish. */
        data object Closed : LoadingPhase
        /** [reasonRes] says why in the user's words, or else [reason] is the technical cause, if any. */
        data class FatalError(val reason: String?, @StringRes val reasonRes: Int? = null) : LoadingPhase
    }
}

sealed interface EditorIntent {
    /** Writer search & replace, comments and document comparison ([EditorWriterHandler]). */
    sealed interface Writer : EditorIntent

    /** Calc formula bar, headers, freeze panes and sheet tabs ([EditorCalcHandler]). */
    sealed interface Calc : EditorIntent

    /** Impress/Draw slides, views and layers ([EditorPresentationHandler]). */
    sealed interface Presentation : EditorIntent

    /** The slideshow and its presenter console ([EditorSlideshowHandler]). */
    sealed interface Slideshow : EditorIntent

    /** The StarMath editor ([EditorMathHandler]). */
    sealed interface Formula : EditorIntent

    /** Taps, long-press drags and selection handles on the canvas ([EditorCanvasInputHandler]). */
    sealed interface Canvas : EditorIntent

    /** Print, encryption/signing, save conflicts and drops ([EditorDocumentServicesHandler]). */
    sealed interface DocumentServices : EditorIntent

    /**
     * A file the user chose in a system picker. The picker can outlive the process: its result is then
     * delivered before the document is open again, and waits for it instead of being dropped.
     */
    sealed interface PickerResult : EditorIntent

    /** [startsEditing] opens it for editing also when the user prefers to look first: a new document. */
    data class OpenDocument(val uri: DocumentUri, val startsEditing: Boolean = false) : EditorIntent

    /** Looks at the document without changing it by accident, or goes on editing. */
    data class SetViewMode(val enabled: Boolean) : EditorIntent
    data object KeepWaitingForEngine : EditorIntent
    data class SubmitPassword(val password: String) : EditorIntent
    data object OpenReadOnlyWithoutModifyPassword : EditorIntent
    data class SaveEditableCopyAndOpen(val format: ExportFormat, val targetUri: DocumentUri) : PickerResult
    data class ExecuteUno(val command: UnoCommand, val args: Map<String, UnoArgValue> = emptyMap()) : EditorIntent
    data class SelectPart(val partIndex: Int) : EditorIntent
    data class UpdateZoomMilli(val zoomMilli: Int) : EditorIntent
    data class SendDocumentTap(val xTwip: Twip, val yTwip: Twip) : Canvas
    data class SendDocumentDoubleTap(val xTwip: Twip, val yTwip: Twip) : Canvas

    /** A long press that may keep moving to extend the selection; see [LongPressDragPhase]. */
    data class SendDocumentLongPressDrag(val phase: LongPressDragPhase, val xTwip: Twip, val yTwip: Twip) : Canvas

    /** The primary mouse button; [modifiers] are the VCL bits of the keys held at the press. */
    data class SendDocumentMouse(
        val action: LokEngineGateway.TouchAction,
        val xTwip: Twip,
        val yTwip: Twip,
        val clickCount: Int,
        val modifiers: Int,
    ) : Canvas
    data class DragSelectionHandle(
        val handle: SelectionHandleKind,
        val action: LokEngineGateway.TouchAction,
        val xTwip: Twip,
        val yTwip: Twip,
    ) : Canvas
    data object MarkDocumentModified : EditorIntent
    data object SaveToOrigin : EditorIntent
    data class RenameDocument(val newBaseName: String) : EditorIntent
    data class SaveAsDocument(val format: ExportFormat, val targetUri: DocumentUri) : PickerResult
    data class ExportDocument(val format: ExportFormat, val targetUri: DocumentUri) : PickerResult

    /** How the next PDF is written; asked for before the target is picked. */
    data class ChoosePdfOptions(val options: PdfExportOptions) : EditorIntent

    /** How the next CSV copy is written; asked for before the target is picked. */
    data class ChooseCsvOptions(val options: CsvExportOptions) : EditorIntent
    data class SharePdf(val options: PdfExportOptions) : EditorIntent

    /** Keeps the document, as it is now, under [name] among the templates of the home screen. */
    data class SaveAsTemplate(val name: String) : EditorIntent

    /** Hands the document in its own format, with the edits made so far, to another app. */
    data object ShareDocument : EditorIntent
    data object OnAppBackgrounded : EditorIntent
    data class ToggleInspectorDeck(val deck: InspectorDeckType?) : EditorIntent
    data class SelectInspectorDeck(val deck: InspectorDeckType) : EditorIntent
    data object ToggleSearchBar : Writer
    data class UpdateSearchQuery(val query: String) : Writer
    data class UpdateReplaceQuery(val replaceQuery: String) : Writer
    data object ToggleReplaceExpanded : Writer
    data object ToggleSearchMatchCase : Writer
    data object ToggleSearchRegex : Writer
    data class ExecuteSearch(val backward: Boolean = false) : Writer
    data class ExecuteReplace(val replaceAll: Boolean = false) : Writer
    data class SelectComment(val commentId: String) : Writer
    data class AddComment(val text: String) : Writer
    data class ReplyToComment(val parentId: String, val text: String) : Writer
    data class ResolveComment(val commentId: String) : Writer
    data class DeleteComment(val commentId: String) : Writer
    data class SettleTrackedChange(val changeId: Long, val accept: Boolean) : Writer
    data class GoToTrackedChange(val changeId: Long) : Writer
    data class GoToHeading(val heading: DocumentHeading) : Writer
    data object RefreshOutline : Writer
    /** Also reads it again after a failure. */
    data object OpenReadingView : Writer
    data object CloseReadingView : Writer
    data class FillContentControl(val control: ContentControl, val input: ContentControlInput) : Writer
    data class CompareWithDocument(val compareUri: DocumentUri) : Writer, PickerResult
    data class UpdateFormulaInput(val text: String, val cursor: Int = text.length) : Calc
    data class MoveFormulaCursor(val cursor: Int) : Calc
    /** A tap on a cell while the formula being typed waits for an address. */
    data class PickFormulaReference(val cell: CalcCell) : Calc
    data class CommitFormulaBarText(val formula: String) : Calc
    data object CancelFormulaEdit : Calc
    data class NavigateToCellAddress(val address: String) : Calc
    /** [cursor] is the position in the formula being typed; `null` = its end. */
    data class InsertCalcFunctionTemplate(val functionName: String, val cursor: Int? = null) : Calc
    data class ResizeCalcHeader(val axis: CalcHeaderAxis, val index: Int, val newSizeTwips: Twip) : Calc
    data class SelectCalcHeader(val axis: CalcHeaderAxis, val index: Int) : Calc
    data class RevealHiddenCalcHeaders(val axis: CalcHeaderAxis, val hidden: IntRange) : Calc
    data object SelectAllCalcCells : Calc
    data class ToggleCalcFreezePanes(val mode: CalcFreezeMode) : Calc
    data class AddCalcSheet(val name: String) : Calc
    data class RenameCalcSheet(val partIndex: Int, val newName: String) : Calc
    data class DuplicateCalcSheet(val partIndex: Int) : Calc
    data class MoveCalcSheet(val fromIndex: Int, val toIndex: Int) : Calc
    data class SetCalcSheetTabColor(val partIndex: Int, val colorHex: String?) : Calc
    /** Only lifting works: setting a protection takes a dialog the engine has no layout for. */
    data class UnprotectCalcSheet(val partIndex: Int) : Calc
    data class DeleteCalcSheet(val partIndex: Int) : Calc
    data class HideCalcSheet(val partIndex: Int) : Calc
    data class ShowCalcSheet(val partIndex: Int) : Calc
    data object ExitInPlaceOle : EditorIntent
    data object ConfirmApplyAndExitFormula : EditorIntent
    data object DiscardAndExitFormula : EditorIntent
    data object DismissFormulaExitDialog : EditorIntent
    /** Toggles LibreOffice's native `.uno:ToggleObjectRotateMode` across Writer, Calc, Impress, and Draw. */
    data object ToggleObjectRotateMode : EditorIntent
    // Impress, Draw, Slideshow & StarMath intents
    data object AddSlide : Presentation
    data class DuplicateSlide(val partIndex: Int) : Presentation
    data class DeleteSlide(val partIndex: Int) : Presentation
    data class MoveSlide(val fromIndex: Int, val toIndex: Int) : Presentation
    data class ToggleHideSlide(val partIndex: Int) : Presentation
    data class ToggleSlideSelection(val partIndex: Int) : Presentation
    data object DuplicateSelectedSlides : Presentation
    data object ToggleHideSelectedSlides : Presentation
    data object DeleteSelectedSlides : Presentation
    data object ClearSlideSelection : Presentation
    data class SetSlideViewMode(val mode: SlideViewMode) : Presentation

    /** From the slides to their masters; from any other view back to the slides. */
    data object ToggleMasterView : Presentation
    data object ToggleBezierMode : Presentation
    data class AddDrawLayer(val name: String) : Presentation
    data class SelectDrawLayer(val index: Int) : Presentation
    data class ToggleDrawLayerVisibility(val index: Int) : Presentation
    data object StartSlideshow : Slideshow
    data object StopSlideshow : Slideshow
    data class SlideshowGoToSlide(val slideIndex: Int) : Slideshow
    data object ToggleSlideshowTimer : Slideshow
    data object ResetSlideshowTimer : Slideshow
    data class TickSlideshowTimer(val seconds: Long = 1L) : Slideshow
    data object ToggleSlideshowLaser : Slideshow
    data object ToggleSlideshowInk : Slideshow
    data object ToggleSlideshowCover : Slideshow
    data object ToggleSlideshowPicker : Slideshow
    data class SelectSlideshowInkColor(val colorHex: String) : Slideshow
    data class AppendSlideshowInkStroke(val slideHash: String, val stroke: PresentationInkStroke) : Slideshow
    data class ClearSlideshowInk(val slideHash: String) : Slideshow
    data class UpdateSpeakerNotes(val slideHash: String, val notes: String) : Slideshow
    data class EditSlideNotesInDocument(val partIndex: Int) : Slideshow
    data class UpdateExternalDisplayName(val displayName: String?) : Slideshow
    data class UpdateStarMathMarkup(val markup: String) : Formula
    data class UpdateStarMathCursor(val cursorPosition: Int) : Formula
    data class InsertStarMathSymbol(val token: String) : Formula
    data class CommitStarMathMarkup(val markup: String) : Formula
    // Milestone 6: Security, X.509 Signatures, Print & Conflict Compare
    data object PrintDocument : DocumentServices
    data class SaveEncryptedCopy(val password: String) : DocumentServices
    data object RemovePasswordProtection : DocumentServices
    data class SignDocumentWithX509(val signerCommonName: String) : DocumentServices
    data class SignDocumentWithPkcs12(val certificateUri: DocumentUri, val password: String) : DocumentServices
    data class SignDocumentWithKeyChain(
        val privateKey: java.security.PrivateKey,
        val certificateChain: List<java.security.cert.X509Certificate>,
    ) : DocumentServices
    data object ResolveConflictByCompare : DocumentServices
    data object ResolveConflictKeepMine : DocumentServices
    data object ResolveConflictReloadOrigin : DocumentServices
    data object ReopenConflictDialog : DocumentServices
    data object DismissConflictDialog : DocumentServices
    // Milestone 7: Cross-Window Drag & Drop & Desktop Shortcut Routing
    data class HandleDroppedText(val text: String, val xTwip: Twip, val yTwip: Twip) : DocumentServices
    /**
     * A text file URI dropped from another app (#26). Stream-read off the main thread capped at
     * 256 KiB while holding [onSourceReleased] until the read completes.
     */
    data class HandleDroppedTextUri(
        val textUri: DocumentUri,
        val xTwip: Twip,
        val yTwip: Twip,
        val onSourceReleased: () -> Unit = {},
    ) : DocumentServices
    /**
     * [onSourceReleased] is called once the image was copied out of [imageUri] (or was not going to
     * be): the drop's temporary read grant must last until then.
     */
    data class HandleDroppedImage(
        val imageUri: DocumentUri,
        val xTwip: Twip,
        val yTwip: Twip,
        val onSourceReleased: () -> Unit = {},
    ) : DocumentServices
    /** Inserts an image chosen from the Android document/photo picker at the current cursor. */
    data class InsertImageFromUri(val imageUri: DocumentUri) : DocumentServices, PickerResult
    data class HandleDesktopShortcut(val command: UnoCommand) : EditorIntent
    data class DispatchJsDialogEvent(
        val dialogId: String,
        val widgetId: String,
        val action: String,
        val data: String? = null,
        val widgetType: String = "",
    ) : EditorIntent
    data class DismissJsDialog(val dialogId: String) : EditorIntent
    data object RequestNavigateBack : EditorIntent
    data object RetryOpen : EditorIntent
}

sealed interface EditorSideEffect {
    data class ShowRecoveryBanner(val message: String) : EditorSideEffect

    /** The crash-recovery copy could not be reopened; its unsaved edits were kept at [copyUri]. */
    data class ShowRecoveryQuarantined(val copyUri: DocumentUri) : EditorSideEffect

    /** Moving a broken recovery copy failed (e.g. disk full), so it was left untouched in place. */
    data object ShowRecoveryQuarantineFailed : EditorSideEffect
    data object ShowSavedToast : EditorSideEffect
    data class ShowRenamedToast(val displayName: String) : EditorSideEffect
    data object ShowEncryptedToast : EditorSideEffect
    data object ShowEncryptedWithExistingCopiesNotice : EditorSideEffect
    data object ShowPasswordRemovedToast : EditorSideEffect
    data object ShowSignedToast : EditorSideEffect
    data class ShowSavedAsToast(val format: ExportFormat) : EditorSideEffect
    data class ShowExportedToast(val format: ExportFormat) : EditorSideEffect
    data class ShowTemplateSavedToast(val name: String) : EditorSideEffect
    data class ShareFile(val path: String, val needsPassword: Boolean) : EditorSideEffect
    data class LaunchSystemPrintJob(val jobName: String, val pdfTempPath: String) : EditorSideEffect
    data class OpenConflictComparison(val originalUri: DocumentUri, val conflictCopyUri: DocumentUri) : EditorSideEffect
    data object ShowConflictReloadedToast : EditorSideEffect
    data object ShowEditableCopyOpenedToast : EditorSideEffect
    data object ShowDroppedTextToast : EditorSideEffect
    data class ShowDroppedImageToast(val fileName: String) : EditorSideEffect
    /** The first edit of a signed document: saving it drops the signature. */
    data object ShowSignatureLossNotice : EditorSideEffect

    /** Shown once when saving a CSV/TSV document to remind that formulas/formatting are not stored. */
    data object ShowCsvLossySaveNotice : EditorSideEffect

    /** The document names fonts the app does not have: lines and pages may break elsewhere. */
    data class ShowMissingFonts(val families: List<String>) : EditorSideEffect

    /** A localized error; [detailRes] says why, or else [detail] is the technical cause, if any. */
    data class ShowError(
        @StringRes val messageRes: Int,
        val detail: String? = null,
        @StringRes val detailRes: Int? = null,
    ) : EditorSideEffect

    /** A command that moves the cursor elsewhere was sent: scroll to where it ends up. */
    data object RevealCaret : EditorSideEffect

    /** A search found something: bring it into view. */
    data object RevealSearchMatch : EditorSideEffect
    data object FinishDocumentActivity : EditorSideEffect
}
