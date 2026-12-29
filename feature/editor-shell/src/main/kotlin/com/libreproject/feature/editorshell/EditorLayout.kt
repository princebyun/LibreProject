package com.libreproject.feature.editorshell

import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.EngineRuntimeMode

/** Which editor layout a window gets, from both of its size classes. */
internal object EditorLayout {

    /**
     * A phone in landscape is wide but short. The expanded (desktop) layout stacks a ribbon, side
     * panels and bars that assume height, so a short window gets the medium layout at most.
     */
    fun effectiveWidthClass(width: WindowWidthSizeClass, height: WindowHeightSizeClass): WindowWidthSizeClass =
        if (height == WindowHeightSizeClass.Compact && width == WindowWidthSizeClass.Expanded) {
            WindowWidthSizeClass.Medium
        } else {
            width
        }

    /** Short windows lay the presenter console beside the slide instead of under it. */
    fun presenterSideBySide(width: WindowWidthSizeClass, height: WindowHeightSizeClass): Boolean =
        width == WindowWidthSizeClass.Expanded || height == WindowHeightSizeClass.Compact

    /** Icon actions of the editor top bar, in display order. */
    enum class TopBarAction { MENU_SHEET, SEARCH, SAVE, SAVE_AS, ZOOM, INSPECTOR, MORE }

    /**
     * Phones get four icons (the menu sheet carries the rest); medium windows lean on the desktop
     * menu bar under the top bar for Save As, export and zoom; expanded windows show everything.
     */
    fun topBarActions(
        width: WindowWidthSizeClass,
        isReadOnly: Boolean,
        /** `false` for a formula: there is no text to search. */
        canSearch: Boolean = true,
    ): List<TopBarAction> = when (width) {
        WindowWidthSizeClass.Compact -> listOfNotNull(
            TopBarAction.MENU_SHEET,
            TopBarAction.SEARCH.takeIf { canSearch },
            if (isReadOnly) TopBarAction.SAVE_AS else TopBarAction.SAVE,
            TopBarAction.INSPECTOR,
        )
        WindowWidthSizeClass.Medium -> listOfNotNull(
            TopBarAction.SEARCH.takeIf { canSearch },
            TopBarAction.SAVE.takeUnless { isReadOnly },
            TopBarAction.INSPECTOR,
            TopBarAction.MORE,
        )
        else -> listOfNotNull(
            TopBarAction.SEARCH.takeIf { canSearch },
            TopBarAction.SAVE.takeUnless { isReadOnly },
            TopBarAction.SAVE_AS,
            TopBarAction.ZOOM,
            TopBarAction.INSPECTOR,
            TopBarAction.MORE,
        )
    }

    /** Below this usable height (window minus system bars and keyboard) the editor chrome condenses. */
    val CONDENSED_CHROME_MAX_HEIGHT: Dp = 560.dp

    /** True when the keyboard or a short window leaves too little room for the full chrome stack. */
    fun isChromeCondensed(usableHeight: Dp): Boolean = usableHeight < CONDENSED_CHROME_MAX_HEIGHT

    /**
     * Whether the formatting ribbon (Calc toolbar, Writer formatting bar, draw strip) is shown.
     * A condensed window hides it unless the user revealed it for this stretch; otherwise it follows
     * the user's collapse toggle.
     */
    fun isRibbonVisible(condensed: Boolean, collapsedByUser: Boolean, revealedWhileCondensed: Boolean): Boolean =
        if (condensed) revealedWhileCondensed else !collapsedByUser

    enum class ReadOnlyReason { VIEW_MODE, PREVIEW_ENGINE, ORIGIN_NOT_WRITABLE, DOCUMENT_PROTECTED }

    /**
     * Null for an editable session. The preview engine cannot edit at all, and the origin can refuse
     * writes; otherwise it is the document: opened without its editing password, or marked read-only.
     */
    fun readOnlyReason(session: DocumentSession, isOriginWritable: Boolean, isViewMode: Boolean = false): ReadOnlyReason? = when {
        !session.isReadOnly -> null
        isViewMode -> ReadOnlyReason.VIEW_MODE
        session.runtimeMode == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE -> ReadOnlyReason.PREVIEW_ENGINE
        !isOriginWritable -> ReadOnlyReason.ORIGIN_NOT_WRITABLE
        else -> ReadOnlyReason.DOCUMENT_PROTECTED
    }
}
