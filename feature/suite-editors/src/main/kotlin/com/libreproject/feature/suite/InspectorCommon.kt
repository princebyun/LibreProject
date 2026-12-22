package com.libreproject.feature.suite

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.libreproject.core.model.CommentCommandSet
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.StyleFamily
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand

/** What the inspector of every document family shows. */
@Immutable
data class InspectorCommonState(
    val activeDeck: InspectorDeckType,
    val session: DocumentSession,
    val zoomPercent: Int = 100,
    val showZoomControls: Boolean = false,
    val activeSidebarJsDialog: JsDialogPayload? = null,
    val comments: List<DocumentComment> = emptyList(),
    val selectedCommentId: String? = null,
    val styleNames: Map<StyleFamily, List<String>> = emptyMap(),
)

/** What the inspector of every document family can do. Create it once (`remember`): it holds lambdas. */
@Stable
class InspectorCommonActions(
    val onSelectDeck: (InspectorDeckType) -> Unit,
    val onZoomStep: (Int) -> Unit,
    val onSelectPart: (Int) -> Unit,
    val onExecuteUno: (UnoCommand, Map<String, UnoArgValue>) -> Unit,
    val onJsDialogAction: (dialogId: String, widgetId: String, widgetType: String, action: String, data: String?) -> Unit,
    val onAddComment: (String) -> Unit,
    val onReplyComment: (parentId: String, text: String) -> Unit,
    val onResolveComment: (String) -> Unit,
    val onDeleteComment: (String) -> Unit,
) {
    internal companion object {
        /** For previews. */
        val NONE = InspectorCommonActions(
            onSelectDeck = {},
            onZoomStep = {},
            onSelectPart = {},
            onExecuteUno = { _, _ -> },
            onJsDialogAction = { _, _, _, _, _ -> },
            onAddComment = {},
            onReplyComment = { _, _ -> },
            onResolveComment = {},
            onDeleteComment = {},
        )
    }
}

/** The comments tab, the same in every family but for the commands it has. */
@Composable
internal fun InspectorCommentsDeck(common: InspectorCommonState, actions: InspectorCommonActions) {
    SharedCommentsDeck(
        isReadOnly = common.session.isReadOnly,
        commands = CommentCommandSet.forFamily(common.session.family),
        comments = common.comments,
        selectedCommentId = common.selectedCommentId,
        onAddComment = actions.onAddComment,
        onReplyComment = actions.onReplyComment,
        onResolveComment = actions.onResolveComment,
        onDeleteComment = actions.onDeleteComment,
    )
}
