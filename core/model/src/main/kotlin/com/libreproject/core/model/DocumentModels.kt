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

data class GraphicSelectionState(
    val bounds: TwipRect,
    val rotationAngleHundredths: Int = 0,
    val isChartOrOle: Boolean = false,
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

enum class ExportFormat(
    val extension: String,
    val mimeType: String,
    val lokFilterFormat: String,
) {
    ODT("odt", "application/vnd.oasis.opendocument.text", "odt"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx"),
    ODS("ods", "application/vnd.oasis.opendocument.spreadsheet", "ods"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx"),
    ODP("odp", "application/vnd.oasis.opendocument.presentation", "odp"),
    PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx"),
    PDF("pdf", "application/pdf", "pdf");

    fun suggestedFileName(currentDisplayName: String): String {
        val base = currentDisplayName.substringBeforeLast('.', currentDisplayName)
            .ifBlank { "document" }
        return "$base.$extension"
    }

    companion object {
        fun supportedFor(family: DocumentFamily): List<ExportFormat> = when (family) {
            DocumentFamily.WRITER -> listOf(ODT, DOCX, PDF)
            DocumentFamily.CALC -> listOf(ODS, XLSX, PDF)
            DocumentFamily.IMPRESS -> listOf(ODP, PPTX, PDF)
            DocumentFamily.DRAW -> listOf(PDF)
            DocumentFamily.MATH -> listOf(PDF)
            DocumentFamily.BASE -> listOf(PDF)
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

data class OdbArchiveSummary(
    val displayName: String,
    val databaseEngine: String,
    val tableEntries: List<String>,
    val queryEntries: List<String>,
    val formEntries: List<String>,
    val reportEntries: List<String>,
)
