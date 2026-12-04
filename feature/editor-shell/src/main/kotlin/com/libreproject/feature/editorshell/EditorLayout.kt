package com.libreproject.feature.editorshell

import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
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

    enum class ReadOnlyReason { PREVIEW_ENGINE, ORIGIN_NOT_WRITABLE }

    /** Null for an editable session. The preview engine cannot edit at all; otherwise the origin refused writes. */
    fun readOnlyReason(session: DocumentSession): ReadOnlyReason? = when {
        !session.isReadOnly -> null
        session.runtimeMode == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE -> ReadOnlyReason.PREVIEW_ENGINE
        else -> ReadOnlyReason.ORIGIN_NOT_WRITABLE
    }
}
