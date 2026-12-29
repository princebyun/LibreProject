package com.libreproject.core.model

/** What running a command does to the document. */
enum class UnoEffect {
    /** Reads, navigates or toggles a view mode: nothing to save. */
    NONE,

    /** Changes the content. */
    EDIT,

    /** Also adds, removes, renames or reorders sheets or slides. */
    EDIT_PARTS,

    /** Undoes or redoes any of the above, so it can bring back or remove a sheet or slide too. */
    UNDO_REDO,
}

/** When a command asks the engine for a dialog (see [UnoCommandPolicy]). */
enum class UnoDialogUse {
    NEVER,
    WITHOUT_ARGS,

    /** Unless sent with `false`, that is, to switch something off. */
    UNLESS_OFF,
    ALWAYS,
}

/** How the app treats one command. The defaults apply to every command without a row in the table. */
data class UnoCommandRule(
    val effect: UnoEffect = UnoEffect.EDIT,
    val dialog: UnoDialogUse = UnoDialogUse.NEVER,
    /** May run in a document opened read-only. */
    val allowedReadOnly: Boolean = false,
)

/**
 * The one table of how the app treats UNO commands: what they do to the document, whether they
 * open a dialog, and whether a read-only document may run them. A command missing here counts as
 * a plain edit, so a new command that only views or navigates needs a row.
 *
 * Dialogs (ARCHITECTURE.md §3.3): the Full LibreOfficeKit `26.2.7.3` prebuilt ships only nine VCL
 * `.ui` layout files: comment annotations (Writer, Impress), sheet/slide tab bars, scrollbars,
 * Writer header/footer and page-break menu buttons, and the read-only info bar. Every other dialog,
 * wizard and sidebar deck has no layout to build from, so sending a command that opens one does
 * nothing at best and can fail inside the engine. The app must never send such a command; its
 * native Compose sheets and argument-carrying UNO calls replace them.
 */
object UnoCommandPolicy {

    private val DEFAULT_RULE = UnoCommandRule()

    /** Command name to its rule; each command has exactly one row. */
    val RULES: Map<String, UnoCommandRule> = buildMap {
        fun rule(rule: UnoCommandRule, vararg commands: String) =
            commands.forEach { check(put(it, rule) == null) { "$it has two rules" } }

        // Always open a dialog, wizard, file picker or sidebar deck, whatever the arguments.
        rule(
            UnoCommandRule(dialog = UnoDialogUse.ALWAYS),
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
            ".uno:HelpIndex",
        )

        // Run directly when given their arguments but open a dialog when sent bare, e.g.
        // `.uno:InsertTable` with `Columns`/`Rows`, `.uno:InsertSymbol` with `Symbols`.
        rule(
            UnoCommandRule(dialog = UnoDialogUse.WITHOUT_ARGS),
            ".uno:InsertTable",
            ".uno:InsertSymbol",
            ".uno:InsertBookmark",
            ".uno:SplitCell",
            ".uno:SetTabBgColor",
            ".uno:ColumnWidth",
            ".uno:RowHeight",
            ".uno:InsertLayer",
            ".uno:ModifyLayer",
            ".uno:AssignLayout",
            ".uno:InsertGraphic",
            ".uno:CompareDocuments",
            ".uno:DataSort",
        )
        rule(
            UnoCommandRule(UnoEffect.EDIT_PARTS, UnoDialogUse.WITHOUT_ARGS),
            ".uno:Insert",
            ".uno:Name",
            ".uno:Move",
            ".uno:RenamePage",
            ".uno:Show",
        )
        rule(
            UnoCommandRule(UnoEffect.NONE, UnoDialogUse.WITHOUT_ARGS, allowedReadOnly = true),
            ".uno:GoToCell",
        )

        rule(
            UnoCommandRule(UnoEffect.EDIT_PARTS),
            ".uno:Remove",
            ".uno:Hide",
            ".uno:InsertPage",
            ".uno:DeletePage",
            ".uno:DuplicatePage",
            ".uno:HideSlide",
            ".uno:ShowSlide",
        )
        // Protecting a sheet always asks for a password; only lifting a protection without one does not.
        rule(UnoCommandRule(UnoEffect.EDIT_PARTS, UnoDialogUse.UNLESS_OFF), ".uno:Protect")
        rule(UnoCommandRule(UnoEffect.UNDO_REDO), ".uno:Undo", ".uno:Redo")

        // Viewing, copying, navigation and search.
        rule(
            UnoCommandRule(UnoEffect.NONE, allowedReadOnly = true),
            ".uno:Copy",
            ".uno:SelectAll",
            ".uno:SelectWord",
            ".uno:PageUp",
            ".uno:PageDown",
            ".uno:ExecuteSearch",
            ".uno:ShowTrackedChanges",
            ".uno:NextTrackedChange",
            ".uno:PreviousTrackedChange",
            ".uno:JumpToMark",
            ".uno:Escape",
            ".uno:Cancel",
            ".uno:FreezePanesColumn",
            ".uno:FreezePanesRow",
            ".uno:SlideMasterPage",
            ".uno:NormalMultiPaneGUI",
            ".uno:Presentation",
            ".uno:PrintDefault",
            ".uno:ZoomPlus",
            ".uno:ZoomMinus",
            ".uno:Zoom100Percent",
            ".uno:ControlCodes",
            ".uno:Ruler",
            ".uno:ToggleSheetGrid",
        )
        // Change nothing themselves but only make sense while editing.
        rule(
            UnoCommandRule(UnoEffect.NONE),
            ".uno:Save",
            ".uno:ToggleObjectBezierMode",
            ".uno:ToggleObjectRotateMode",
        )
    }

    fun ruleOf(command: UnoCommand): UnoCommandRule = RULES[command.command] ?: DEFAULT_RULE

    /** True when [command] with [args] would ask the engine for a dialog it has no layout for. */
    fun opensUnbundledDialog(command: UnoCommand, args: Map<String, UnoArgValue> = emptyMap()): Boolean =
        when (ruleOf(command).dialog) {
            UnoDialogUse.ALWAYS -> true
            UnoDialogUse.WITHOUT_ARGS -> args.isEmpty()
            UnoDialogUse.UNLESS_OFF -> UnoArgValue.Bool(false) !in args.values
            UnoDialogUse.NEVER -> false
        }
}
