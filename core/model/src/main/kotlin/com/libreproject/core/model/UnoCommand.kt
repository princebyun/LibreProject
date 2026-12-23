package com.libreproject.core.model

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
        /** Text color. The three color commands take an RGB value, or -1 for automatic / no color. */
        val CHAR_COLOR = UnoCommand(".uno:Color")
        /**
         * Highlight behind text. Writer needs a selection: without one the engine switches to its
         * paint-can mode, which colors whatever is selected next.
         */
        val CHAR_BACK_COLOR = UnoCommand(".uno:CharBackColor")
        /** Cell background (in Writer the same command colors the whole paragraph). */
        val CALC_BACKGROUND_COLOR = UnoCommand(".uno:BackgroundColor")
        val SPACE_PARA_1 = UnoCommand(".uno:SpacePara1")
        val SPACE_PARA_15 = UnoCommand(".uno:SpacePara15")
        val SPACE_PARA_2 = UnoCommand(".uno:SpacePara2")
        val DEFAULT_BULLET = UnoCommand(".uno:DefaultBullet")
        val DEFAULT_NUMBERING = UnoCommand(".uno:DefaultNumbering")
        val UNDO = UnoCommand(".uno:Undo")
        val REDO = UnoCommand(".uno:Redo")
        val SAVE = UnoCommand(".uno:Save")
        val MODIFIED_STATUS = UnoCommand(".uno:ModifiedStatus")
        /** Word and character count the engine reports; never sent. */
        val STATE_WORD_COUNT = UnoCommand(".uno:StateWordCount")
        /** Average and sum of the selected cells the engine reports; never sent. */
        val STATE_TABLE_CELL = UnoCommand(".uno:StateTableCell")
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
        val PAGE_ORIENTATION = UnoCommand(".uno:Orientation")
        val PAGE_SIZE = UnoCommand(".uno:AttributePageSize")
        val PAGE_LEFT_RIGHT_MARGIN = UnoCommand(".uno:PageLRMargin")
        val PAGE_TOP_BOTTOM_MARGIN = UnoCommand(".uno:PageULMargin")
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
        /** Writer: selects the word at the cursor. */
        val SELECT_WORD = UnoCommand(".uno:SelectWord")
        val CANCEL = UnoCommand(".uno:Cancel")
        /** Goes to the bookmark `Bookmark`, or to a heading when that is `text|outline`. */
        val JUMP_TO_MARK = UnoCommand(".uno:JumpToMark")
        /** Writer only: drops the selection and keeps the cursor where it is. */
        val ESCAPE = UnoCommand(".uno:Escape")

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
        val CALC_HIDE_COLUMNS = UnoCommand(".uno:HideColumn")
        val CALC_SHOW_COLUMNS = UnoCommand(".uno:ShowColumn")
        val CALC_HIDE_ROWS = UnoCommand(".uno:HideRow")
        val CALC_SHOW_ROWS = UnoCommand(".uno:ShowRow")
        val CALC_ROW_HEIGHT = UnoCommand(".uno:RowHeight")
        val CALC_OPTIMAL_COLUMN_WIDTH = UnoCommand(".uno:SetOptimalColumnWidthDirect")
        val CALC_OPTIMAL_ROW_HEIGHT = UnoCommand(".uno:SetOptimalRowHeight")
        val CALC_INSERT_ROWS_BEFORE = UnoCommand(".uno:InsertRowsBefore")
        val CALC_INSERT_COLUMNS_BEFORE = UnoCommand(".uno:InsertColumnsBefore")
        val CALC_DELETE_ROWS = UnoCommand(".uno:DeleteRows")
        val CALC_DELETE_COLUMNS = UnoCommand(".uno:DeleteColumns")
        /** A toggle that freezes at the cell cursor; the app reads its state and sends the two below. */
        val CALC_FREEZE_PANES = UnoCommand(".uno:FreezePanes")
        /** Freezes the first `Index` columns; 0 unfreezes them. */
        val CALC_FREEZE_PANES_COLUMN = UnoCommand(".uno:FreezePanesColumn")
        /** Freezes the first `Index` rows; 0 unfreezes them. */
        val CALC_FREEZE_PANES_ROW = UnoCommand(".uno:FreezePanesRow")
        val CALC_NUMBER_FORMAT_CURRENCY = UnoCommand(".uno:NumberFormatCurrency")
        val CALC_NUMBER_FORMAT_PERCENT = UnoCommand(".uno:NumberFormatPercent")
        val CALC_NUMBER_FORMAT_DATE = UnoCommand(".uno:NumberFormatDate")
        val CALC_NUMBER_FORMAT_INC_DECIMALS = UnoCommand(".uno:NumberFormatIncDecimals")
        val CALC_NUMBER_FORMAT_DEC_DECIMALS = UnoCommand(".uno:NumberFormatDecDecimals")
        /** Sets the number format by its index. Unlike the commands above it does not end a cell edit. */
        val CALC_NUMBER_FORMAT_VALUE = UnoCommand(".uno:NumberFormatValue")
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
        val DRAW_DISTRIBUTE_HORIZONTAL = UnoCommand(".uno:DistributeHorzDistance")
        val DRAW_DISTRIBUTE_VERTICAL = UnoCommand(".uno:DistributeVertDistance")
        val DRAW_GROUP = UnoCommand(".uno:FormatGroup")
        val DRAW_UNGROUP = UnoCommand(".uno:FormatUngroup")
        val DRAW_BRING_TO_FRONT = UnoCommand(".uno:BringToFront")
        val DRAW_SEND_TO_BACK = UnoCommand(".uno:SendToBack")
        val DRAW_TRANSFORM_DIALOG = UnoCommand(".uno:TransformDialog")

        // StarMath & in-place OLE table/formula helpers
        /** Writer and Calc only; Impress and Draw use [IMPRESS_INSERT_MATH]. */
        val INSERT_OBJECT_STAR_MATH = UnoCommand(".uno:InsertObjectStarMath")
        val IMPRESS_INSERT_MATH = UnoCommand(".uno:InsertMath")
        /** Replaces the whole formula text (`SID_TEXT`); the string argument has the command's own name. */
        val MATH_SET_FORMULA = UnoCommand(".uno:ConfigName")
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
        /** The app's own list of keyboard shortcuts; never sent to the engine. */
        val HELP_INDEX = UnoCommand(".uno:HelpIndex")

        // Desktop LibreOffice Menu Bar & JSDialog commands
        val CONTROL_CODES = UnoCommand(".uno:ControlCodes")
        val RULER = UnoCommand(".uno:Ruler")
        val FONT_DIALOG = UnoCommand(".uno:FontDialog")
        /** Clears direct formatting in Writer and Calc; Impress and Draw use [IMPRESS_RESET_ATTRIBUTES]. */
        val RESET_ATTRIBUTES = UnoCommand(".uno:ResetAttributes")
        val IMPRESS_RESET_ATTRIBUTES = UnoCommand(".uno:SetDefault")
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

        /**
         * The states the app reads. The engine reports some 250; the others are dropped on arrival, so
         * they do not push tile and selection events out of the event buffer. A state read anywhere new
         * has to be added here, or it never arrives. (Last in the list: it needs every constant above.)
         */
        val REPORTED_STATES: Set<UnoCommand> = setOf(
            MODIFIED_STATUS, UNDO, REDO,
            BOLD, ITALIC, UNDERLINE, STRIKEOUT, CHAR_FONT_NAME, FONT_HEIGHT,
            CHAR_COLOR, CHAR_BACK_COLOR, CALC_BACKGROUND_COLOR,
            LEFT_PARA, CENTER_PARA, RIGHT_PARA, JUSTIFY_PARA,
            SPACE_PARA_1, SPACE_PARA_15, SPACE_PARA_2, DEFAULT_BULLET, DEFAULT_NUMBERING,
            TRACK_CHANGES, SHOW_TRACKED_CHANGES, PAGE_ORIENTATION, STATE_WORD_COUNT,
            STATE_TABLE_CELL, CALC_AUTO_FILTER,
            CALC_FREEZE_PANES, CALC_FREEZE_PANES_COLUMN, CALC_FREEZE_PANES_ROW,
            TOGGLE_OBJECT_ROTATE_MODE,
        )
    }
}

sealed interface UnoArgValue {
    data class Str(val value: String) : UnoArgValue
    data class Int32(val value: Int) : UnoArgValue
    data class Float64(val value: Double) : UnoArgValue
    data class Bool(val value: Boolean) : UnoArgValue
    data class UnsignedInt32(val value: Long) : UnoArgValue
}
