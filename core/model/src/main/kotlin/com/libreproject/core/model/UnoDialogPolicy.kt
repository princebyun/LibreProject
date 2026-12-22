package com.libreproject.core.model

/**
 * Which UNO commands the bundled engine can actually run (ARCHITECTURE.md §3.3).
 *
 * The Full LibreOfficeKit `26.2.7.3` prebuilt ships only nine VCL `.ui` layout files: comment
 * annotations (Writer, Impress), sheet/slide tab bars, scrollbars, Writer header/footer and
 * page-break menu buttons, and the read-only info bar. Every other dialog, wizard and sidebar deck
 * has no layout to build from, so sending a command that opens one does nothing at best and can
 * fail inside the engine. The app must never send such a command; its native Compose sheets and
 * argument-carrying UNO calls replace them.
 */
object UnoDialogPolicy {

    /** Commands that always open a dialog, wizard, file picker or sidebar deck, whatever the arguments. */
    val ALWAYS_DIALOG: Set<String> = setOf(
        // Writer / shared formatting dialogs
        ".uno:FontDialog",
        ".uno:ParagraphDialog",
        ".uno:PageDialog",
        ".uno:TableDialog",
        ".uno:InsertMultiIndex",
        ".uno:WordCountDialog",
        ".uno:MailMergeWizard",
        ".uno:SpellDialog",
        ".uno:AutoCorrectDlg",
        ".uno:HyperlinkDialog",
        ".uno:SearchDialog",
        // Sidebar decks / navigator
        ".uno:DesignerDialog",
        ".uno:Navigator",
        ".uno:CustomAnimation",
        ".uno:SlideChangeWindow",
        // Calc dialogs
        ".uno:FunctionDialog",
        ".uno:FormatCellDialog",
        ".uno:DataSort",
        ".uno:DataFilterStandardFilter",
        ".uno:DataDataPilotRun",
        ".uno:ConditionalFormatDialog",
        ".uno:ColorScaleFormatDialog",
        ".uno:DataBarFormatDialog",
        ".uno:ConditionalFormatManagerDialog",
        ".uno:Validation",
        ".uno:TextToColumns",
        ".uno:DataSubTotals",
        // Chart dialogs
        ".uno:DiagramType",
        ".uno:DataRanges",
        ".uno:FormatChartArea",
        // Impress / Draw dialogs
        ".uno:TransformDialog",
        ".uno:FormatLine",
        ".uno:FormatArea",
        ".uno:InsertPageNumber",
        // DrawViewShell::DeleteActualLayer() always runs a synchronous Yes/No MessageDialog
        // (unbundled messagedialog.ui) and asserts on standard layers.
        ".uno:DeleteLayer",
        // StarMath dialogs
        ".uno:ChangeFont",
        ".uno:ChangeFontSize",
        ".uno:ChangeDistance",
        ".uno:ChangeAlignment",
        // Document services
        ".uno:Signature",
        ".uno:MacroDialog",
        // Opens the macro picker and takes no argument. The bundled engine also lacks the script
        // protocol handler and macro loader, so no other route runs a document macro either.
        ".uno:RunMacro",
        ".uno:SetDocumentProperties",
        ".uno:SaveAs",
    )

    /**
     * Commands that run directly when given their arguments but open a dialog when sent bare,
     * e.g. `.uno:InsertTable` with `Columns`/`Rows`, `.uno:InsertSymbol` with `Symbols`.
     */
    val DIALOG_WITHOUT_ARGS: Set<String> = setOf(
        ".uno:InsertTable",
        ".uno:InsertSymbol",
        ".uno:InsertBookmark",
        ".uno:SplitCell",
        ".uno:Insert",
        ".uno:Name",
        ".uno:Move",
        ".uno:SetTabBgColor",
        ".uno:Protect",
        ".uno:ColumnWidth",
        ".uno:RowHeight",
        ".uno:RenamePage",
        ".uno:InsertLayer",
        ".uno:ModifyLayer",
        ".uno:AssignLayout",
        ".uno:InsertGraphic",
        ".uno:CompareDocuments",
        ".uno:GoToCell",
    )

    /** True when [command] with [args] would ask the engine for a dialog it has no layout for. */
    fun opensUnbundledDialog(command: UnoCommand, args: Map<String, UnoArgValue> = emptyMap()): Boolean =
        command.command in ALWAYS_DIALOG || (args.isEmpty() && command.command in DIALOG_WITHOUT_ARGS)
}
