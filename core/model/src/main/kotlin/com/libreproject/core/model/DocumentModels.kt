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
    ;

    /**
     * Recording, showing and resolving tracked changes, and comparing documents. Calc has its own
     * commands for these, but they only work through dialogs the bundled engine has no layout for.
     */
    val supportsTrackedChanges: Boolean get() = this == WRITER

    /** The styles panel has something to offer: slides and drawings have no named styles to apply there. */
    val hasStylesPanel: Boolean get() = this == WRITER || this == CALC

    /** The parts are slides or drawing pages. */
    val hasSlides: Boolean get() = this == IMPRESS || this == DRAW

    /** File extension of a template; `null` where the engine writes none or no document can be made from one. */
    val templateExtension: String?
        get() = when (this) {
            WRITER -> "ott"
            CALC -> "ots"
            IMPRESS -> "otp"
            DRAW, MATH, BASE -> null
        }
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
}

enum class SignatureState {
    NONE,
    VALID,
    INVALID,
    PARTIAL,
    UNTRUSTED_CERT,

    /** Signed, but in a way or size this app cannot check: neither confirmed nor found altered. */
    UNVERIFIABLE,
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
    /** Impress/Draw: the engine's page id, which [DocumentComment.pageId] refers to. */
    val pageId: String? = null,
)

/** What an Impress/Draw canvas shows, numbered like the engine's edit mode. */
enum class SlideViewMode(val engineMode: Int) {
    NORMAL(0),
    MASTER(1),
    NOTES(2),
    ;

    companion object {
        fun ofEngine(mode: Int?): SlideViewMode = entries.firstOrNull { it.engineMode == mode } ?: NORMAL
    }
}

/**
 * The columns (or rows) after the previous span up to and including [lastIndex], each [sizeTwips]
 * wide (or high); 0 when hidden. A sheet has over a million rows, so sizes are never listed one by one.
 */
data class CalcSizeSpan(
    val lastIndex: Int,
    val sizeTwips: Long,
    /** Out of sight because of a filter, which decides when it comes back. */
    val isFiltered: Boolean = false,
)

/** Column widths and row heights of one sheet as the engine lays it out. */
data class CalcSheetGeometry(val columns: List<CalcSizeSpan>, val rows: List<CalcSizeSpan>)

/** A 0-based cell position. */
data class CalcCell(val column: Int, val row: Int)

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
    /** `true` for plain delimited text spreadsheets (CSV/TSV), which can store only one sheet of values. */
    val isDelimitedText: Boolean = false,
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
    /** The cell the engine shows the button of a validity list for. */
    val listButtonCell: CalcCell? = null,
) {
    val isListButtonShown: Boolean
        get() = cellCursor != null && listButtonCell == CalcCell(cellCursor.column, cellCursor.row)

    val hasTextSelection: Boolean get() = textSelectionRects.isNotEmpty()

    /**
     * Impress / Draw: a shape is selected or its text is being edited. With neither, the engine
     * would apply a text attribute to the document's defaults instead.
     */
    val hasTextFormatTarget: Boolean get() = graphicSelection != null || isCaretVisible || hasTextSelection
}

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
    /** Created inside the app: no other app can reach the file, so dropping it from the list would lose it. */
    val isStoredInApp: Boolean = false,
)

/** Why the app kept a copy of a document beside the document itself. */
enum class KeptCopyKind {
    /** The original changed outside the app while it was edited: the edits made here. */
    CONFLICT,

    /** Unsaved edits of a session that ended abnormally and could not be reopened. */
    RECOVERY,

    /** What the original held before a save that failed half-way. */
    PREVIOUS_ORIGINAL,

    /** An earlier version, copied out to be opened on its own. */
    OLDER_VERSION,

    /** An unreadable draft of a database: it can only be saved elsewhere or deleted. */
    DAMAGED_DRAFT,
}

data class KeptCopy(
    val uri: DocumentUri,
    val kind: KeptCopyKind,
    /** Name of the document it was made from. */
    val originalName: String,
    /** `null` when the app cannot open it. */
    val family: DocumentFamily?,
    val savedAtEpochMillis: Long,
    val sizeBytes: Long,
)

/** Unsaved edits still waiting in a session journal (shown in the home recovery inbox). */
data class PendingRecoveryItem(
    val sessionId: String,
    val originUri: DocumentUri,
    val displayName: String,
    val mimeType: String,
    val family: DocumentFamily,
    val lastCheckpointMillis: Long,
    val sizeBytes: Long,
    val isEncrypted: Boolean = false,
    /** `false` for Base delta drafts that cannot be exported as a standalone file without the origin `.odb`. */
    val canExportStandalone: Boolean = true,
)

/** What a document held until the save that replaced it. */
data class DocumentVersion(
    val savedAtEpochMillis: Long,
    val sizeBytes: Long,
)

enum class TextAlignment {
    LEFT,
    CENTER,
    RIGHT,
    JUSTIFY,
}

enum class LineSpacing(val command: UnoCommand) {
    SINGLE(UnoCommand.SPACE_PARA_1),
    ONE_AND_HALF(UnoCommand.SPACE_PARA_15),
    DOUBLE(UnoCommand.SPACE_PARA_2),
}

/** Words and characters of the selection, or of the whole document when nothing is selected. */
data class WordCount(val words: Int, val characters: Int, val isSelection: Boolean)

/** Sum and average of the selected cells as the engine formats them; no average without numbers. */
data class CalcSelectionSummary(val sum: String, val average: String?)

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
    /** Colors as `0xRRGGBB`; null is automatic (text) or none (highlight, cell). */
    val fontColorRgb: Int? = null,
    val highlightRgb: Int? = null,
    val cellBackgroundRgb: Int? = null,
    /** Null for any spacing other than the three offered. */
    val lineSpacing: LineSpacing? = null,
)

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
    /** Calc: the sheet and cell; a cell moves with its row and column, so it has no fixed [anchorRect]. */
    val partIndex: Int? = null,
    val cell: CalcCell? = null,
    /** Impress/Draw: the slide, as [DocumentPart.pageId]. */
    val pageId: String? = null,
) {
    /** Whether the comment sits on [part]. Writer positions span the whole document: always. */
    fun isOn(part: DocumentPart?): Boolean = when {
        partIndex != null -> partIndex == part?.index
        pageId != null -> pageId == part?.pageId
        else -> true
    }
}

data class TrackChangesState(
    val isRecording: Boolean = false,
    val isShowingChanges: Boolean = true,
    val lastComparedDocumentName: String? = null,
    /** `null` until the list was read; it is only kept up to date while it is on screen. */
    val changes: List<TrackedChange>? = null,
    /** Goes up whenever the engine reports a change to the list. */
    val changesRevision: Int = 0,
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

/**
 * The cell a formula-bar edit started on; Enter writes there even if the cursor moved meanwhile.
 * [partHash] identifies the sheet even after sheets are reordered or removed.
 */
data class FormulaEditTarget(
    val partIndex: Int,
    val addressLabel: String,
    val partHash: String = "",
)

data class CalcSpreadsheetState(
    val activeAddressLabel: String = "A1",
    val formulaInputText: String = "",
    val engineFormulaText: String = "",
    val isFormulaEditing: Boolean = false,
    val formulaEditTarget: FormulaEditTarget? = null,
    /** The caret in [formulaInputText] while it is being edited. */
    val formulaCursor: Int = 0,
    /** Where the address starts that a tap on a cell just put before [formulaCursor]. */
    val pickedReferenceStart: Int? = null,
    val isFrozenPanes: Boolean = false,
    val frozenColumnCount: Int = 0,
    val frozenRowCount: Int = 0,
    val isAutoFilterActive: Boolean = false,
    val activeChartEditing: Boolean = false,
    val namedRanges: List<String> = DEFAULT_NAMED_RANGES,
    /** Sizes of the sheet on screen; `null` while the engine has not reported them (all default). */
    val sheetGeometry: CalcSheetGeometry? = null,
    val selectionSummary: CalcSelectionSummary? = null,
    /** Sheet name to `#RRGGBB`, as of the last write of the working copy: the engine does not report them. */
    val sheetTabColors: Map<String, String> = emptyMap(),
) {
    fun withFrozenPanes(columns: Int, rows: Int): CalcSpreadsheetState = copy(
        isFrozenPanes = columns > 0 || rows > 0,
        frozenColumnCount = columns,
        frozenRowCount = rows,
    )

    companion object {
        /** LibreOffice Calc default column width (~2.26 cm = 1280 twips). */
        const val DEFAULT_COLUMN_WIDTH_TWIPS: Long = 1280L

        /** LibreOffice Calc default row height (~0.45 cm = 256 twips). */
        const val DEFAULT_ROW_HEIGHT_TWIPS: Long = 256L

        const val LAST_COLUMN_INDEX = 16_383
        const val LAST_ROW_INDEX = 1_048_575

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
    val isInkModeActive: Boolean = false,
    val activeInkColorHex: String = "#D32F2F",
    // Per slide by [DocumentPart.hash], so ink and notes stay with a slide that is moved.
    val strokesBySlide: Map<String, List<PresentationInkStroke>> = emptyMap(),
    /** Speaker notes in the document, read when the show starts. */
    val documentNotesBySlide: Map<String, String> = emptyMap(),
    /** Notes typed into the presenter console; they are not written to the document. */
    val editedNotesBySlide: Map<String, String> = emptyMap(),
    val externalDisplayName: String? = null,
    /** The audience sees black until the next slide change. */
    val isScreenCovered: Boolean = false,
    /** The presenter is picking a slide from all of them. */
    val isSlidePickerOpen: Boolean = false,
) {
    fun notesOf(slideHash: String): String =
        editedNotesBySlide[slideHash] ?: documentNotesBySlide[slideHash].orEmpty()
}

data class ImpressDrawState(
    /** What the engine shows for each part, as it last reported. */
    val viewMode: SlideViewMode = SlideViewMode.NORMAL,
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
            DrawLayer(0, "Layout", isVisible = true, isLocked = false, internalName = "layout", tabId = 1),
            DrawLayer(1, "Controls", isVisible = true, isLocked = false, internalName = "controls", tabId = 4),
            DrawLayer(2, "Dimension Lines", isVisible = true, isLocked = false, internalName = "measurelines", tabId = 5),
        )
    }
}

data class StarMathState(
    val markupText: String = "",
    val cursorPosition: Int = 0,
    val isDirty: Boolean = false,
)

// --- Milestone 6: Base Studio (.odb), Security/X.509, Vaults & WebDAV ---

data class OdbColumnSpec(
    val name: String,
    val type: String = "TEXT",
    val isPrimaryKey: Boolean = false,
) {
    /**
     * `true` when this column's declared SQL type is numeric (`INT`, `INTEGER`, `BIGINT`,
     * `SMALLINT`, `TINYINT`, `DECIMAL`, `NUMERIC`, `REAL`, `FLOAT`, `DOUBLE`, `NUMBER`).
     * Used so `TEXT`/`VARCHAR` columns (zip codes, phone numbers, zero-padded IDs) are never
     * coerced to numbers in `WHERE`, `ORDER BY`, or report totals (#37).
     */
    val isNumericType: Boolean
        get() {
            val base = type.trim().uppercase().substringBefore('(').substringBefore(' ').trim()
            return base in NUMERIC_SQL_TYPES
        }

    companion object {
        private val NUMERIC_SQL_TYPES = setOf(
            "INT",
            "INTEGER",
            "BIGINT",
            "SMALLINT",
            "TINYINT",
            "DECIMAL",
            "DEC",
            "NUMERIC",
            "NUMBER",
            "REAL",
            "FLOAT",
            "DOUBLE",
        )
    }
}

data class OdbTableData(
    val name: String,
    val columns: List<OdbColumnSpec>,
    val rows: List<List<String>>,
)

data class OdbSavedQuery(
    val name: String,
    val sql: String,
    /** Path of the desktop query folder it lives in (`Sales/2026`); names repeat across folders. */
    val folder: String = "",
) {
    val path: String get() = if (folder.isEmpty()) name else "$folder/$name"
}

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

/** What the SQL engine has to say about a statement; the names and values it speaks of are in [OdbSqlNotice.args]. */
enum class OdbSqlNoticeKind {
    EMPTY,
    UNTERMINATED_QUOTE,
    MULTIPLE_STATEMENTS,
    UNSUPPORTED_COMMAND,
    INVALID_SYNTAX,
    TABLE_NOT_FOUND,
    INVALID_WHERE,
    UNKNOWN_COLUMN,
    VALUE_COUNT,
    UNSUPPORTED_VALUE,
    DUPLICATE_KEY,
    INVALID_ASSIGNMENT,
    TABLE_EXISTS,
    INVALID_COLUMN,
    DUPLICATE_COLUMN,
    NO_COLUMNS,
    ROWS_RETURNED,
    ROWS_INSERTED,
    ROWS_UPDATED,
    ROWS_DELETED,
    TABLE_CREATED,
    /** Created, but without the constraints named in the last argument. */
    TABLE_CREATED_WITHOUT_CONSTRAINTS,
}

data class OdbSqlNotice(val kind: OdbSqlNoticeKind, val args: List<String> = emptyList())

data class OdbSqlQueryResult(
    val sql: String,
    val columns: List<String> = emptyList(),
    val rows: List<List<String>> = emptyList(),
    val affectedRows: Int = 0,
    /** For logs and tests; people read [notice]. */
    val message: String? = null,
    val isError: Boolean = false,
    val notice: OdbSqlNotice? = null,
)

data class OdbDatabaseDocument(
    val uri: DocumentUri,
    val summary: OdbArchiveSummary,
    val tables: List<OdbTableData>,
    val savedQueries: List<OdbSavedQuery>,
    val forms: List<OdbFormEntry>,
    val reports: List<OdbReportEntry>,
    /** The origin's modification time when this content was read; `0L` when the provider reports none. */
    val originModifiedMillis: Long = 0L,
    /** `true` when the origin `.odb` is known to reject writes (#40). */
    val isReadOnly: Boolean = false,
    /** `true` when the `.odb` carries desktop embedded HSQLDB/Firebird database files unreadable by Kotlin SQL (#41). */
    val hasDesktopEmbeddedDatabase: Boolean = false,
)

data class X509CertificateSummary(
    val subjectDn: String,
    val issuerDn: String,
    val serialHex: String,
    val validFromIso: String,
    val validUntilIso: String,
    val sha256Fingerprint: String,
    val isTrusted: Boolean = true,
    /** `true` when this signature does not cover every required payload entry of the package. */
    val isPartialCoverage: Boolean = false,
    /** `true` when SHA-1 was used for the signature or any reference digest. */
    val isWeakAlgorithm: Boolean = false,
    /** `true` for a local hash-only integrity record without a real X.509 private-key signature. */
    val isLocalIntegrityRecord: Boolean = false,
    /** `false` when the certificate's KeyUsage / ExtendedKeyUsage excludes document signing (e.g. TLS-only cert). */
    val isSigningPurposeValid: Boolean = true,
    /** Per-signature verification outcome so multi-signature documents show which signature has an issue. */
    val verdictState: SignatureState = if (isTrusted) SignatureState.VALID else SignatureState.UNTRUSTED_CERT,
)

data class DocumentSecurityState(
    val isPasswordEncrypted: Boolean = false,
    val hasModifyPassword: Boolean = false,
    /** `true` when an encrypted ODF archive also contains unencrypted payload entries. */
    val hasUnencryptedEntries: Boolean = false,
    val signatureState: SignatureState = SignatureState.NONE,
    val signatures: List<X509CertificateSummary> = emptyList(),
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
