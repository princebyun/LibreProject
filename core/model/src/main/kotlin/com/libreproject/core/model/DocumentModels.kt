package com.libreproject.core.model

@JvmInline
value class SessionId(val value: String)

@JvmInline
value class ViewId(val value: Int)

@JvmInline
value class DocumentUri(val raw: String)

/** LibreOffice internal physical coordinate unit (1/1440 inch = 1/20 pt). */
@JvmInline
value class Twip(val value: Long) {
    operator fun plus(other: Twip): Twip = Twip(value + other.value)
    operator fun minus(other: Twip): Twip = Twip(value - other.value)
    operator fun compareTo(other: Twip): Int = value.compareTo(other.value)

    companion object {
        val ZERO = Twip(0L)
        const val TWIPS_PER_INCH: Double = 1440.0
    }
}

data class TwipRect(
    val x: Twip,
    val y: Twip,
    val width: Twip,
    val height: Twip,
) {
    val right: Twip get() = Twip(x.value + width.value)
    val bottom: Twip get() = Twip(y.value + height.value)
    val isEmpty: Boolean get() = width.value <= 0L || height.value <= 0L

    fun intersects(other: TwipRect): Boolean {
        if (isEmpty || other.isEmpty) return false
        return x.value < other.right.value &&
            right.value > other.x.value &&
            y.value < other.bottom.value &&
            bottom.value > other.y.value
    }

    fun union(other: TwipRect): TwipRect {
        if (isEmpty) return other
        if (other.isEmpty) return this
        val minX = minOf(x.value, other.x.value)
        val minY = minOf(y.value, other.y.value)
        val maxR = maxOf(right.value, other.right.value)
        val maxB = maxOf(bottom.value, other.bottom.value)
        return TwipRect(
            x = Twip(minX),
            y = Twip(minY),
            width = Twip(maxR - minX),
            height = Twip(maxB - minY),
        )
    }

    companion object {
        val EMPTY = TwipRect(Twip.ZERO, Twip.ZERO, Twip.ZERO, Twip.ZERO)
        /** Standard A4 page in twips: 210mm x 297mm ≈ 11906 x 16838 twips */
        val A4_PAGE = TwipRect(Twip.ZERO, Twip.ZERO, Twip(11906L), Twip(16838L))
    }
}

enum class DocumentFamily {
    WRITER,
    CALC,
    IMPRESS,
    DRAW,
    MATH,
    BASE,
}

enum class EditingContext {
    DEFAULT,
    WRITER_TEXT,
    WRITER_TABLE,
    CALC_CELL,
    CALC_PIVOT,
    SLIDE_PAGE,
    MASTER_PAGE,
    DRAW_SHAPE,
    GRAPHIC_IMAGE,
    EMBEDDED_CHART,
    EMBEDDED_MATH,
    ANNOTATION_COMMENT,
    FORM_CONTROL,
}

enum class SignatureState {
    NONE,
    VALID,
    INVALID,
    PARTIAL,
    UNTRUSTED_CERT,
}

enum class EngineRuntimeMode {
    FULL_LIBREOFFICE_KIT,
    EMBEDDED_PREVIEW_ENGINE,
}

data class DocumentPart(
    val index: Int,
    val name: String,
    val hash: String,
    val isVisible: Boolean = true,
    val isProtected: Boolean = false,
    val tabColorHex: String? = null,
)

data class DocumentSession(
    val sessionId: SessionId,
    val primaryViewId: ViewId,
    val originUri: DocumentUri,
    val workingFilePath: String,
    val displayName: String,
    val mimeType: String,
    val family: DocumentFamily,
    val pageOrPartCount: Int,
    val currentPartIndex: Int,
    val parts: List<DocumentPart>,
    val documentSizeTwips: TwipRect,
    val isReadOnly: Boolean,
    val isModified: Boolean,
    val signatureState: SignatureState,
    val runtimeMode: EngineRuntimeMode = EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE,
)

data class TileKey(
    val viewId: ViewId,
    val partIndex: Int,
    val zoomMilli: Int,
    val tileTwipRect: TwipRect,
    val pixelSize: Int = DEFAULT_TILE_PIXEL_SIZE,
) {
    companion object {
        const val DEFAULT_TILE_PIXEL_SIZE = 256

        /**
         * Zoom marker of a whole-part image (slideshow stage, slide thumbnails): not a canvas tile,
         * so viewport-driven cancellation (stale zoom / offscreen) never drops it.
         */
        const val WHOLE_PART_ZOOM_MILLI = 0
    }
}

@JvmInline
value class UnoCommand(val command: String) {
    companion object {
        val BOLD = UnoCommand(".uno:Bold")
        val ITALIC = UnoCommand(".uno:Italic")
        val UNDERLINE = UnoCommand(".uno:Underline")
        val STRIKEOUT = UnoCommand(".uno:Strikeout")
        val CHAR_FONT_NAME = UnoCommand(".uno:CharFontName")
        val FONT_HEIGHT = UnoCommand(".uno:FontHeight")
        val LEFT_PARA = UnoCommand(".uno:LeftPara")
        val CENTER_PARA = UnoCommand(".uno:CenterPara")
        val RIGHT_PARA = UnoCommand(".uno:RightPara")
        val JUSTIFY_PARA = UnoCommand(".uno:JustifyPara")
        val DEFAULT_BULLET = UnoCommand(".uno:DefaultBullet")
        val DEFAULT_NUMBERING = UnoCommand(".uno:DefaultNumbering")
        val UNDO = UnoCommand(".uno:Undo")
        val REDO = UnoCommand(".uno:Redo")
        val SAVE = UnoCommand(".uno:Save")
        val MODIFIED_STATUS = UnoCommand(".uno:ModifiedStatus")
        val TRACK_CHANGES = UnoCommand(".uno:TrackChanges")
        val SHOW_TRACKED_CHANGES = UnoCommand(".uno:ShowTrackedChanges")
        val ACCEPT_TRACKED_CHANGE = UnoCommand(".uno:AcceptTrackedChange")
        val REJECT_TRACKED_CHANGE = UnoCommand(".uno:RejectTrackedChange")
        val ACCEPT_ALL_TRACKED_CHANGES = UnoCommand(".uno:AcceptAllTrackedChanges")
        val REJECT_ALL_TRACKED_CHANGES = UnoCommand(".uno:RejectAllTrackedChanges")
        val NEXT_TRACKED_CHANGE = UnoCommand(".uno:NextTrackedChange")
        val PREVIOUS_TRACKED_CHANGE = UnoCommand(".uno:PreviousTrackedChange")
        val INSERT_ANNOTATION = UnoCommand(".uno:InsertAnnotation")
        val REPLY_COMMENT = UnoCommand(".uno:ReplyComment")
        val RESOLVE_COMMENT = UnoCommand(".uno:ResolveComment")
        val DELETE_COMMENT = UnoCommand(".uno:DeleteComment")
        val DELETE_NOTE = UnoCommand(".uno:DeleteNote")
        val REPLY_TO_ANNOTATION = UnoCommand(".uno:ReplyToAnnotation")
        val DELETE_ANNOTATION = UnoCommand(".uno:DeleteAnnotation")
        val COMPARE_DOCUMENTS = UnoCommand(".uno:CompareDocuments")
        val EXECUTE_SEARCH = UnoCommand(".uno:ExecuteSearch")
        val PARAGRAPH_DIALOG = UnoCommand(".uno:ParagraphDialog")
        val PAGE_DIALOG = UnoCommand(".uno:PageDialog")
        val INSERT_TABLE = UnoCommand(".uno:InsertTable")
        val TABLE_DIALOG = UnoCommand(".uno:TableDialog")
        val MERGE_CELLS = UnoCommand(".uno:MergeCells")
        val SPLIT_CELL = UnoCommand(".uno:SplitCell")
        val DESIGNER_DIALOG = UnoCommand(".uno:DesignerDialog")
        val STYLE_APPLY = UnoCommand(".uno:StyleApply")
        val INSERT_MULTI_INDEX = UnoCommand(".uno:InsertMultiIndex")
        val INSERT_FOOTNOTE = UnoCommand(".uno:InsertFootnote")
        val INSERT_ENDNOTE = UnoCommand(".uno:InsertEndnote")
        val WORD_COUNT_DIALOG = UnoCommand(".uno:WordCountDialog")
        val MAIL_MERGE_WIZARD = UnoCommand(".uno:MailMergeWizard")
        val NAVIGATOR = UnoCommand(".uno:Navigator")
        val PAGE_UP = UnoCommand(".uno:PageUp")
        val PAGE_DOWN = UnoCommand(".uno:PageDown")
        val SELECT_ALL = UnoCommand(".uno:SelectAll")
        val CANCEL = UnoCommand(".uno:Cancel")

        // Calc sheet & cell navigation / editing
        val CALC_INSERT_SHEET = UnoCommand(".uno:Insert")
        val CALC_DELETE_SHEET = UnoCommand(".uno:Remove")
        val CALC_RENAME_SHEET = UnoCommand(".uno:Name")
        val CALC_MOVE_OR_COPY_SHEET = UnoCommand(".uno:Move")
        val CALC_SET_TAB_BG_COLOR = UnoCommand(".uno:SetTabBgColor")
        val CALC_PROTECT_SHEET = UnoCommand(".uno:Protect")
        val CALC_GO_TO_CELL = UnoCommand(".uno:GoToCell")
        val CALC_ENTER_STRING = UnoCommand(".uno:EnterString")
        val CALC_AUTO_SUM = UnoCommand(".uno:AutoSum")
        val CALC_FUNCTION_DIALOG = UnoCommand(".uno:FunctionDialog")
        val CALC_COLUMN_WIDTH = UnoCommand(".uno:ColumnWidth")
        val CALC_ROW_HEIGHT = UnoCommand(".uno:RowHeight")
        val CALC_OPTIMAL_COLUMN_WIDTH = UnoCommand(".uno:SetOptimalColumnWidthDirect")
        val CALC_OPTIMAL_ROW_HEIGHT = UnoCommand(".uno:SetOptimalRowHeight")
        val CALC_INSERT_ROWS_BEFORE = UnoCommand(".uno:InsertRowsBefore")
        val CALC_INSERT_COLUMNS_BEFORE = UnoCommand(".uno:InsertColumnsBefore")
        val CALC_DELETE_ROWS = UnoCommand(".uno:DeleteRows")
        val CALC_DELETE_COLUMNS = UnoCommand(".uno:DeleteColumns")
        val CALC_FREEZE_PANES = UnoCommand(".uno:FreezePanes")
        val CALC_FREEZE_PANES_FIRST_ROW = UnoCommand(".uno:FreezePanesFirstRow")
        val CALC_FREEZE_PANES_FIRST_COLUMN = UnoCommand(".uno:FreezePanesFirstColumn")
        val CALC_NUMBER_FORMAT_CURRENCY = UnoCommand(".uno:NumberFormatCurrency")
        val CALC_NUMBER_FORMAT_PERCENT = UnoCommand(".uno:NumberFormatPercent")
        val CALC_NUMBER_FORMAT_DATE = UnoCommand(".uno:NumberFormatDate")
        val CALC_NUMBER_FORMAT_INC_DECIMALS = UnoCommand(".uno:NumberFormatIncDecimals")
        val CALC_NUMBER_FORMAT_DEC_DECIMALS = UnoCommand(".uno:NumberFormatDecDecimals")
        val CALC_WRAP_TEXT = UnoCommand(".uno:WrapText")
        val CALC_TOGGLE_MERGE_CELLS = UnoCommand(".uno:ToggleMergeCells")

        // Calc data, pivot, conditional formatting, validation, and chart2
        val CALC_SORT_ASCENDING = UnoCommand(".uno:SortAscending")
        val CALC_SORT_DESCENDING = UnoCommand(".uno:SortDescending")
        val CALC_DATA_SORT = UnoCommand(".uno:DataSort")
        val CALC_AUTO_FILTER = UnoCommand(".uno:DataFilterAutoFilter")
        val CALC_STANDARD_FILTER = UnoCommand(".uno:DataFilterStandardFilter")
        val CALC_PIVOT_TABLE_RUN = UnoCommand(".uno:DataDataPilotRun")
        val CALC_PIVOT_TABLE_RECALC = UnoCommand(".uno:RecalcPivotTable")
        val CALC_PIVOT_TABLE_DELETE = UnoCommand(".uno:DeletePivotTable")
        val CALC_CONDITIONAL_FORMAT_DIALOG = UnoCommand(".uno:ConditionalFormatDialog")
        val CALC_COLOR_SCALE_DIALOG = UnoCommand(".uno:ColorScaleFormatDialog")
        val CALC_DATA_BAR_DIALOG = UnoCommand(".uno:DataBarFormatDialog")
        val CALC_CONDITIONAL_FORMAT_MANAGER = UnoCommand(".uno:ConditionalFormatManagerDialog")
        val CALC_VALIDATION_DIALOG = UnoCommand(".uno:Validation")
        val INSERT_OBJECT_CHART = UnoCommand(".uno:InsertObjectChart")
        val CHART_DIAGRAM_TYPE = UnoCommand(".uno:DiagramType")
        val CHART_DATA_RANGES = UnoCommand(".uno:DataRanges")
        val CHART_FORMAT_AREA = UnoCommand(".uno:FormatChartArea")

        // Impress slide management, master, transitions, animations, slideshow
        val IMPRESS_INSERT_SLIDE = UnoCommand(".uno:InsertPage")
        val IMPRESS_DUPLICATE_SLIDE = UnoCommand(".uno:DuplicatePage")
        val IMPRESS_DELETE_SLIDE = UnoCommand(".uno:DeletePage")
        val IMPRESS_RENAME_SLIDE = UnoCommand(".uno:RenamePage")
        val IMPRESS_HIDE_SLIDE = UnoCommand(".uno:HideSlide")
        val IMPRESS_SHOW_SLIDE = UnoCommand(".uno:ShowSlide")
        val IMPRESS_SLIDE_MASTER_PAGE = UnoCommand(".uno:SlideMasterPage")
        val IMPRESS_NORMAL_VIEW = UnoCommand(".uno:NormalMultiPaneGUI")
        val IMPRESS_NOTES_MODE = UnoCommand(".uno:NotesMode")
        val IMPRESS_ASSIGN_LAYOUT = UnoCommand(".uno:AssignLayout")
        val IMPRESS_CUSTOM_ANIMATION = UnoCommand(".uno:CustomAnimation")
        val IMPRESS_SLIDE_TRANSITION = UnoCommand(".uno:SlideChangeWindow")
        val IMPRESS_PRESENTATION = UnoCommand(".uno:Presentation")

        // Draw / Impress vector shapes, bezier, connectors, layers, align/distribute, z-order
        val DRAW_INSERT_RECT = UnoCommand(".uno:BasicShapes.rectangle")
        val DRAW_INSERT_ELLIPSE = UnoCommand(".uno:BasicShapes.ellipse")
        val DRAW_INSERT_TEXT_BOX = UnoCommand(".uno:Text")
        val DRAW_INSERT_LINE = UnoCommand(".uno:Line")
        val DRAW_INSERT_ARROW = UnoCommand(".uno:LineArrowEnd")
        val DRAW_INSERT_CONNECTOR = UnoCommand(".uno:Connector")
        val DRAW_INSERT_BEZIER = UnoCommand(".uno:Bezier_Unfilled")
        val DRAW_TOGGLE_BEZIER_MODE = UnoCommand(".uno:ToggleObjectBezierMode")
        val TOGGLE_OBJECT_ROTATE_MODE = UnoCommand(".uno:ToggleObjectRotateMode")
        val DRAW_INSERT_LAYER = UnoCommand(".uno:InsertLayer")
        val DRAW_MODIFY_LAYER = UnoCommand(".uno:ModifyLayer")
        val DRAW_DELETE_LAYER = UnoCommand(".uno:DeleteLayer")
        val DRAW_SWITCH_LAYER = UnoCommand(".uno:SwitchLayer")
        val DRAW_ALIGN_LEFT = UnoCommand(".uno:ObjectAlignLeft")
        val DRAW_ALIGN_CENTER = UnoCommand(".uno:AlignCenter")
        val DRAW_ALIGN_RIGHT = UnoCommand(".uno:ObjectAlignRight")
        val DRAW_ALIGN_TOP = UnoCommand(".uno:AlignUp")
        val DRAW_ALIGN_MIDDLE = UnoCommand(".uno:AlignMiddle")
        val DRAW_ALIGN_BOTTOM = UnoCommand(".uno:AlignDown")
        val DRAW_DISTRIBUTE = UnoCommand(".uno:DistributeSelection")
        val DRAW_GROUP = UnoCommand(".uno:FormatGroup")
        val DRAW_UNGROUP = UnoCommand(".uno:FormatUngroup")
        val DRAW_BRING_TO_FRONT = UnoCommand(".uno:BringToFront")
        val DRAW_SEND_TO_BACK = UnoCommand(".uno:SendToBack")
        val DRAW_TRANSFORM_DIALOG = UnoCommand(".uno:TransformDialog")

        // StarMath & in-place OLE table/formula helpers
        val INSERT_OBJECT_STAR_MATH = UnoCommand(".uno:InsertObjectStarMath")
        val MATH_CHANGE_FONT = UnoCommand(".uno:ChangeFont")
        val MATH_CHANGE_FONT_SIZE = UnoCommand(".uno:ChangeFontSize")
        val MATH_CHANGE_DISTANCE = UnoCommand(".uno:ChangeDistance")
        val MATH_CHANGE_ALIGNMENT = UnoCommand(".uno:ChangeAlignment")
        val WRITER_INSERT_ROWS_AFTER = UnoCommand(".uno:InsertRowsAfter")
        val WRITER_INSERT_COLUMNS_AFTER = UnoCommand(".uno:InsertColumnsAfter")
        val WRITER_DELETE_TABLE = UnoCommand(".uno:DeleteTable")

        // Security, X.509 signatures, StarBasic macros, encrypted SaveAs, and printing
        val SIGNATURE_DIALOG = UnoCommand(".uno:Signature")
        val MACRO_DIALOG = UnoCommand(".uno:MacroDialog")
        val RUN_MACRO = UnoCommand(".uno:RunMacro")
        val SET_DOCUMENT_PROPERTIES = UnoCommand(".uno:SetDocumentProperties")
        val SAVE_AS = UnoCommand(".uno:SaveAs")
        val PRINT_DEFAULT = UnoCommand(".uno:PrintDefault")

        // Desktop clipboard, hyperlink, media drop, search & viewport zoom shortcuts
        val COPY = UnoCommand(".uno:Copy")
        val CUT = UnoCommand(".uno:Cut")
        val PASTE = UnoCommand(".uno:Paste")
        val PASTE_UNFORMATTED = UnoCommand(".uno:PasteUnformatted")
        val HYPERLINK_DIALOG = UnoCommand(".uno:HyperlinkDialog")
        /** Inserts a link directly: `Hyperlink.Text` + `Hyperlink.URL` (no dialog). */
        val SET_HYPERLINK = UnoCommand(".uno:SetHyperlink")
        val INSERT_GRAPHIC = UnoCommand(".uno:InsertGraphic")
        val SEARCH_DIALOG = UnoCommand(".uno:SearchDialog")
        val ZOOM_IN = UnoCommand(".uno:ZoomPlus")
        val ZOOM_OUT = UnoCommand(".uno:ZoomMinus")
        val ZOOM_RESET = UnoCommand(".uno:Zoom100Percent")

        // Desktop LibreOffice Menu Bar & JSDialog commands
        val CONTROL_CODES = UnoCommand(".uno:ControlCodes")
        val RULER = UnoCommand(".uno:Ruler")
        val FONT_DIALOG = UnoCommand(".uno:FontDialog")
        val RESET_ATTRIBUTES = UnoCommand(".uno:ResetAttributes")
        val SUPER_SCRIPT = UnoCommand(".uno:SuperScript")
        val SUB_SCRIPT = UnoCommand(".uno:SubScript")
        val INCREMENT_INDENT = UnoCommand(".uno:IncrementIndent")
        val DECREMENT_INDENT = UnoCommand(".uno:DecrementIndent")
        val INSERT_PAGEBREAK = UnoCommand(".uno:InsertPagebreak")
        val INSERT_PAGE_HEADER = UnoCommand(".uno:InsertPageHeader")
        val INSERT_PAGE_FOOTER = UnoCommand(".uno:InsertPageFooter")
        val INSERT_PAGE_NUMBER_FIELD = UnoCommand(".uno:InsertPageNumberField")
        val INSERT_SYMBOL = UnoCommand(".uno:InsertSymbol")
        val INSERT_BOOKMARK = UnoCommand(".uno:InsertBookmark")
        val SPELL_DIALOG = UnoCommand(".uno:SpellDialog")
        val AUTO_CORRECT_DLG = UnoCommand(".uno:AutoCorrectDlg")
        val CALC_FORMAT_CELL_DIALOG = UnoCommand(".uno:FormatCellDialog")
        val CALC_TOGGLE_SHEET_GRID = UnoCommand(".uno:ToggleSheetGrid")
        val CALC_INSERT_CURRENT_DATE = UnoCommand(".uno:InsertCurrentDate")
        val CALC_INSERT_CURRENT_TIME = UnoCommand(".uno:InsertCurrentTime")
        val CALC_TEXT_TO_COLUMNS = UnoCommand(".uno:TextToColumns")
        val CALC_DATA_SUBTOTALS = UnoCommand(".uno:DataSubTotals")
        val DRAW_FORMAT_LINE = UnoCommand(".uno:FormatLine")
        val DRAW_FORMAT_AREA = UnoCommand(".uno:FormatArea")
        val IMPRESS_INSERT_PAGE_NUMBER = UnoCommand(".uno:InsertPageNumber")
        /** Inserts a page/slide number field at the text cursor (no header/footer dialog). */
        val INSERT_PAGE_FIELD = UnoCommand(".uno:InsertPageField")
    }
}

sealed interface UnoArgValue {
    data class Str(val value: String) : UnoArgValue
    data class Int32(val value: Int) : UnoArgValue
    data class Float64(val value: Double) : UnoArgValue
    data class Bool(val value: Boolean) : UnoArgValue
    data class UnsignedInt32(val value: Long) : UnoArgValue
}

data class SelectionOverlayState(
    val caretRect: TwipRect? = null,
    val isCaretVisible: Boolean = false,
    val textSelectionRects: List<TwipRect> = emptyList(),
    val handleStart: TwipRect? = null,
    val handleEnd: TwipRect? = null,
    val cellCursor: CellCursorState? = null,
    val cellSelectionArea: TwipRect? = null,
    val cellAutoFillArea: TwipRect? = null,
    val graphicSelection: GraphicSelectionState? = null,
    val searchHighlightRects: List<TwipRect> = emptyList(),
)

data class CellCursorState(
    val bounds: TwipRect,
    val column: Int,
    val row: Int,
    val addressLabel: String,
    val formulaText: String,
)

data class TwipPoint(
    val x: Twip,
    val y: Twip,
)

/** Standard 8-handle SdrHdl positions reported in `LOK_CALLBACK_GRAPHIC_SELECTION` JSON (`handles.kinds.rectangle`). */
enum class GraphicHandleRole {
    NW,
    N,
    NE,
    W,
    E,
    SW,
    S,
    SE,
}

data class GraphicSelectionState(
    val bounds: TwipRect,
    val rotationAngleHundredths: Int = 0,
    val isChartOrOle: Boolean = false,
    val handles: Map<GraphicHandleRole, TwipPoint> = emptyMap(),
    /** Engine-reported `SdrHdlKind::Ref1` rotation pivot point when in `SdrDragMode::Rotate`. */
    val rotationPivot: TwipPoint? = null,
    /** True when LibreOffice's draw view is in `SdrDragMode::Rotate` (corner handles rotate). */
    val isRotateMode: Boolean = rotationPivot != null,
)

data class RecentDocument(
    val uri: DocumentUri,
    val displayName: String,
    val mimeType: String,
    val family: DocumentFamily,
    val lastOpenedEpochMillis: Long,
    val fileSizeBytes: Long,
    val isPinned: Boolean = false,
    val hasPendingRecovery: Boolean = false,
)

enum class TextAlignment {
    LEFT,
    CENTER,
    RIGHT,
    JUSTIFY,
}

data class FormattingToolbarState(
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val isStrikeout: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val fontName: String = "Liberation Sans",
    val fontSizePt: Float = 11f,
    val alignment: TextAlignment = TextAlignment.LEFT,
    val isBulletedList: Boolean = false,
    val isNumberedList: Boolean = false,
)

/** Preferred default format family when creating new documents or editable copies. */
enum class DocumentFormatPreference {
    /** Microsoft Office Open XML (.docx / .xlsx / .pptx) for maximum cross-suite compatibility. */
    OFFICE_OPEN_XML,
    /** OpenDocument Format (.odt / .ods / .odp) — LibreOffice native standard. */
    OPEN_DOCUMENT,
}

/**
 * Document save-as and export formats aligned with upstream LibreOfficeKit's `desktop/source/lib/init.cxx`
 * extension maps (`aWriterExtensionMap`, `aCalcExtensionMap`, `aImpressExtensionMap`, `aDrawExtensionMap`).
 */
enum class ExportFormat(
    val extension: String,
    val mimeType: String,
    val lokFilterFormat: String,
    /** `true` when the saved file can be reopened and edited directly in LibreProject ("Save As"). */
    val isEditableDocument: Boolean = true,
) {
    // Writer
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx", true),
    ODT("odt", "application/vnd.oasis.opendocument.text", "odt", true),
    DOC("doc", "application/msword", "doc", true),
    RTF("rtf", "application/rtf", "rtf", true),
    TXT("txt", "text/plain", "txt", true),
    HTML("html", "text/html", "html", false),
    EPUB("epub", "application/epub+zip", "epub", false),

    // Calc
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx", true),
    ODS("ods", "application/vnd.oasis.opendocument.spreadsheet", "ods", true),
    XLS("xls", "application/vnd.ms-excel", "xls", true),
    CSV("csv", "text/csv", "csv", true),

    // Impress
    PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx", true),
    ODP("odp", "application/vnd.oasis.opendocument.presentation", "odp", true),
    PPT("ppt", "application/vnd.ms-powerpoint", "ppt", true),

    // Draw & Math
    ODG("odg", "application/vnd.oasis.opendocument.graphics", "odg", true),
    SVG("svg", "image/svg+xml", "svg", false),
    PNG("png", "image/png", "png", false),
    ODF("odf", "application/vnd.oasis.opendocument.formula", "odf", true),

    // Universal distribution
    PDF("pdf", "application/pdf", "pdf", false);

    fun suggestedFileName(currentDisplayName: String): String {
        val base = currentDisplayName.trim()
            .substringBeforeLast('.', currentDisplayName.trim())
            .ifBlank { "document" }
        return "$base.$extension"
    }

    companion object {
        fun fromExtension(rawExt: String?): ExportFormat? {
            val normalized = rawExt?.trim()?.lowercase()?.removePrefix(".") ?: return null
            return entries.firstOrNull { it.extension == normalized }
        }

        fun supportedFor(family: DocumentFamily): List<ExportFormat> = when (family) {
            DocumentFamily.WRITER -> listOf(DOCX, ODT, DOC, RTF, TXT, HTML, EPUB, PDF)
            DocumentFamily.CALC -> listOf(XLSX, ODS, XLS, CSV, HTML, PDF)
            DocumentFamily.IMPRESS -> listOf(PPTX, ODP, PPT, PDF)
            DocumentFamily.DRAW -> listOf(ODG, SVG, PNG, PDF)
            DocumentFamily.MATH -> listOf(ODF, PDF)
            DocumentFamily.BASE -> listOf(PDF)
        }

        /** Editable "Save As" formats supported for [family] (switches active editor to saved file). */
        fun saveAsFormatsFor(family: DocumentFamily): List<ExportFormat> =
            supportedFor(family).filter { it.isEditableDocument }

        /** Non-editable distribution/export formats for [family] (PDF, HTML, EPUB, SVG, PNG). */
        fun exportOnlyFormatsFor(family: DocumentFamily): List<ExportFormat> =
            supportedFor(family).filterNot { it.isEditableDocument }

        /** Formats available when creating a brand-new blank document of [family]. */
        fun creatableFormatsFor(family: DocumentFamily): List<ExportFormat> = when (family) {
            DocumentFamily.WRITER -> listOf(DOCX, ODT)
            DocumentFamily.CALC -> listOf(XLSX, ODS)
            DocumentFamily.IMPRESS -> listOf(PPTX, ODP)
            DocumentFamily.DRAW -> listOf(ODG)
            DocumentFamily.MATH -> listOf(ODF)
            DocumentFamily.BASE -> emptyList()
        }

        /** Default blank-document creation format honoring the user's [preference]. */
        fun defaultCreateFormatFor(
            family: DocumentFamily,
            preference: DocumentFormatPreference = DocumentFormatPreference.OFFICE_OPEN_XML,
        ): ExportFormat = when (family) {
            DocumentFamily.WRITER -> if (preference == DocumentFormatPreference.OFFICE_OPEN_XML) DOCX else ODT
            DocumentFamily.CALC -> if (preference == DocumentFormatPreference.OFFICE_OPEN_XML) XLSX else ODS
            DocumentFamily.IMPRESS -> if (preference == DocumentFormatPreference.OFFICE_OPEN_XML) PPTX else ODP
            DocumentFamily.DRAW -> ODG
            DocumentFamily.MATH -> ODF
            DocumentFamily.BASE -> ODT
        }

        /**
         * Preferred writable format when creating an editable copy of a read-only file.
         * Preserves the source document's editable format (e.g. `.xlsx` stays `.xlsx`, `.pptx` stays `.pptx`)
         * when supported for [family], otherwise falls back to [defaultCreateFormatFor].
         */
        fun editableCopyFor(
            family: DocumentFamily,
            currentDisplayName: String? = null,
            preference: DocumentFormatPreference = DocumentFormatPreference.OFFICE_OPEN_XML,
        ): ExportFormat {
            val existingExt = currentDisplayName?.substringAfterLast('.', "")?.lowercase()
            val matched = fromExtension(existingExt)
            if (matched != null && matched.isEditableDocument && matched in supportedFor(family)) {
                return matched
            }
            return defaultCreateFormatFor(family, preference)
        }
    }
}

enum class InspectorDeckType {
    PROPERTIES,
    STYLES,
    NAVIGATOR,
    COMMENTS,
    TRACK_CHANGES,
}

enum class SyncBadgeState {
    SAVED,
    MODIFIED_LOCAL,
    SYNCING,
    OFFLINE_QUEUED,
    CONFLICT,
}

data class SearchBarState(
    val query: String = "",
    val replaceQuery: String = "",
    val isReplaceExpanded: Boolean = false,
    val matchCase: Boolean = false,
    val useRegex: Boolean = false,
    val matchCount: Int = 0,
    val activeMatchIndex: Int = 0,
    val notFound: Boolean = false,
)

data class DocumentComment(
    val id: String,
    val author: String,
    val dateTime: String,
    val text: String,
    val anchorRect: TwipRect? = null,
    val parentId: String? = null,
    val resolved: Boolean = false,
)

data class TrackChangesState(
    val isRecording: Boolean = false,
    val isShowingChanges: Boolean = true,
    val lastComparedDocumentName: String? = null,
)

enum class CalcHeaderAxis {
    COLUMN,
    ROW,
}

enum class CalcFreezeMode {
    AT_CURSOR,
    FIRST_ROW,
    FIRST_COLUMN,
    UNFREEZE,
}

data class CalcHeaderEntry(
    val index: Int,
    val label: String,
    val startTwip: Twip,
    val sizeTwip: Twip,
) {
    val endTwip: Twip get() = startTwip + sizeTwip
}

/** The cell a formula-bar edit started on; Enter writes there even if the cursor moved meanwhile. */
data class FormulaEditTarget(val partIndex: Int, val addressLabel: String)

data class CalcSpreadsheetState(
    val activeAddressLabel: String = "A1",
    val formulaInputText: String = "",
    val engineFormulaText: String = "",
    val isFormulaEditing: Boolean = false,
    val formulaEditTarget: FormulaEditTarget? = null,
    val isFrozenPanes: Boolean = false,
    val frozenColumnCount: Int = 0,
    val frozenRowCount: Int = 0,
    val isAutoFilterActive: Boolean = false,
    val activeChartEditing: Boolean = false,
    val namedRanges: List<String> = DEFAULT_NAMED_RANGES,
    val columnWidthsTwips: Map<Int, Long> = emptyMap(),
    val rowHeightsTwips: Map<Int, Long> = emptyMap(),
) {
    fun columnWidthTwips(columnIndex: Int): Long =
        columnWidthsTwips[columnIndex] ?: DEFAULT_COLUMN_WIDTH_TWIPS

    fun rowHeightTwips(rowIndex: Int): Long =
        rowHeightsTwips[rowIndex] ?: DEFAULT_ROW_HEIGHT_TWIPS

    companion object {
        /** LibreOffice Calc default column width (~2.26 cm = 1280 twips). */
        const val DEFAULT_COLUMN_WIDTH_TWIPS: Long = 1280L

        /** LibreOffice Calc default row height (~0.45 cm = 256 twips). */
        const val DEFAULT_ROW_HEIGHT_TWIPS: Long = 256L

        const val MIN_COLUMN_WIDTH_TWIPS: Long = 280L
        const val MAX_COLUMN_WIDTH_TWIPS: Long = 14_400L
        const val MIN_ROW_HEIGHT_TWIPS: Long = 160L
        const val MAX_ROW_HEIGHT_TWIPS: Long = 7_200L

        val DEFAULT_NAMED_RANGES: List<String> = listOf("A1", "A1:D10", "A1:H20")

        /** Converts Calc twips (1/1440 in) to LibreOffice UNO 1/100 mm units. */
        fun twipsToHundredthsMm(twips: Long): Long = ((twips.coerceAtLeast(0L) * 2540L) + 720L) / 1440L

        /** Converts zero-based column index to spreadsheet column letters (0 -> A, 26 -> AA). */
        fun columnIndexToLabel(columnIndex: Int): String {
            if (columnIndex < 0) return ""
            var n = columnIndex + 1
            val sb = StringBuilder()
            while (n > 0) {
                val rem = (n - 1) % 26
                sb.append(('A'.code + rem).toChar())
                n = (n - 1) / 26
            }
            return sb.reverse().toString()
        }
    }
}

data class OdbArchiveSummary(
    val displayName: String,
    val databaseEngine: String,
    val tableEntries: List<String>,
    val queryEntries: List<String>,
    val formEntries: List<String>,
    val reportEntries: List<String>,
)

data class DrawLayer(
    val index: Int,
    val name: String,
    val isVisible: Boolean = true,
    val isLocked: Boolean = false,
    /** Internal LibreOffice `SdrLayer` name (`"layout"`, `"controls"`, `"measurelines"`, or user name). */
    val internalName: String = name,
    /** 1-based `LayerTabBar` page id used by `.uno:SwitchLayer` (`WhatLayer`). */
    val tabId: Int = 0,
    val isStandard: Boolean = false,
)

data class PresentationStrokePoint(
    val normX: Float,
    val normY: Float,
)

data class PresentationInkStroke(
    val points: List<PresentationStrokePoint>,
    val colorHex: String = "#D32F2F",
    val strokeWidthDp: Float = 3f,
)

data class PresentationLaserPoint(
    val normX: Float,
    val normY: Float,
)

data class SlideshowState(
    val isActive: Boolean = false,
    val currentSlideIndex: Int = 0,
    val elapsedSeconds: Long = 0L,
    val isTimerRunning: Boolean = true,
    val isLaserActive: Boolean = false,
    val laserPoint: PresentationLaserPoint? = null,
    val isInkModeActive: Boolean = false,
    val activeInkColorHex: String = "#D32F2F",
    val strokesBySlide: Map<Int, List<PresentationInkStroke>> = emptyMap(),
    val speakerNotesBySlide: Map<Int, String> = emptyMap(),
    val externalDisplayName: String? = null,
)

data class ImpressDrawState(
    val isMasterView: Boolean = false,
    val isBezierEditMode: Boolean = false,
    /**
     * Multi-selected slides by [DocumentPart.hash] (the engine's page id), not by position: a slide
     * keeps its selection while others are added, moved or removed, so a batch action never lands
     * on a slide that merely slid into a selected position.
     */
    val selectedSlideHashes: Set<String> = emptySet(),
    /** Per slide ([DocumentPart.hash]): bumped after its content changed, so its thumbnail re-renders. */
    val thumbnailRevisions: Map<String, Int> = emptyMap(),
    val layers: List<DrawLayer> = DEFAULT_DRAW_LAYERS,
    val activeLayerIndex: Int = 0,
    /**
     * Layer index currently selected in LibreOffice's `LayerTabBar` (`GetCurPageId()`).
     * `.uno:SwitchLayer` updates the active draw layer without moving `LayerTabBar`'s current tab,
     * whereas `.uno:ModifyLayer` always modifies `LayerTabBar`'s current tab; tracking this prevents
     * modifying or renaming the wrong layer.
     */
    val engineActiveTabLayerIndex: Int = 0,
    val slideshow: SlideshowState = SlideshowState(),
) {
    /** Current positions of the selected slides in [parts]; slides that no longer exist drop out. */
    fun selectedSlideIndices(parts: List<DocumentPart>): Set<Int> =
        parts.filter { it.hash in selectedSlideHashes }.mapTo(LinkedHashSet()) { it.index }

    companion object {
        val DEFAULT_DRAW_LAYERS: List<DrawLayer> = listOf(
            DrawLayer(0, "Layout", isVisible = true, isLocked = false, internalName = "layout", tabId = 1, isStandard = true),
            DrawLayer(1, "Controls", isVisible = true, isLocked = false, internalName = "controls", tabId = 4, isStandard = true),
            DrawLayer(2, "Dimension Lines", isVisible = true, isLocked = false, internalName = "measurelines", tabId = 5, isStandard = true),
        )
    }
}

data class StarMathState(
    val markupText: String = "",
    val cursorPosition: Int = 0,
    val isDirty: Boolean = false,
)

// --- Milestone 6: Base Studio (.odb), Security/X.509, StarBasic Macros, Vaults & WebDAV ---

data class OdbColumnSpec(
    val name: String,
    val type: String = "TEXT",
    val isPrimaryKey: Boolean = false,
)

data class OdbTableData(
    val name: String,
    val columns: List<OdbColumnSpec>,
    val rows: List<List<String>>,
)

data class OdbSavedQuery(
    val name: String,
    val sql: String,
)

data class OdbFormEntry(
    val id: String,
    val name: String,
    val boundTable: String,
    val fields: List<String>,
)

data class OdbReportEntry(
    val id: String,
    val name: String,
    val sourceTableOrQuery: String,
    val summaryColumns: List<String>,
)

data class OdbSqlQueryResult(
    val sql: String,
    val columns: List<String> = emptyList(),
    val rows: List<List<String>> = emptyList(),
    val affectedRows: Int = 0,
    val message: String? = null,
    val isError: Boolean = false,
)

data class OdbDatabaseDocument(
    val uri: DocumentUri,
    val summary: OdbArchiveSummary,
    val tables: List<OdbTableData>,
    val savedQueries: List<OdbSavedQuery>,
    val forms: List<OdbFormEntry>,
    val reports: List<OdbReportEntry>,
)

data class X509CertificateSummary(
    val subjectDn: String,
    val issuerDn: String,
    val serialHex: String,
    val validFromIso: String,
    val validUntilIso: String,
    val sha256Fingerprint: String,
    val isTrusted: Boolean = true,
)

data class DocumentSecurityState(
    val isPasswordEncrypted: Boolean = false,
    val hasModifyPassword: Boolean = false,
    val signatureState: SignatureState = SignatureState.NONE,
    val signatures: List<X509CertificateSummary> = emptyList(),
)

enum class MacroExecutionPolicy {
    BLOCK_ALL,
    PROMPT_ALWAYS,
    TRUSTED_ONLY,
}

data class StarBasicMacroEntry(
    val library: String,
    val module: String,
    val macroName: String,
    val scriptUri: String,
    val sourcePreview: String,
)

data class DocumentTemplateItem(
    val id: String,
    val displayName: String,
    val family: DocumentFamily,
    val extension: String,
    val localFilePath: String,
    val isBuiltIn: Boolean = false,
)

data class CustomFontEntry(
    val id: String,
    val familyName: String,
    val fileName: String,
    val localFilePath: String,
    val sizeBytes: Long,
)

data class WebDavAccount(
    val id: String,
    val displayName: String,
    val serverBaseUrl: String,
    val username: String,
    val remoteRootPath: String = "/Documents",
    val lastSyncEpochMillis: Long? = null,
)

data class CloudSyncConflict(
    val originUri: DocumentUri,
    val conflictCopyUri: DocumentUri,
    val remoteDisplayName: String,
    val detectedAtEpochMillis: Long,
)
