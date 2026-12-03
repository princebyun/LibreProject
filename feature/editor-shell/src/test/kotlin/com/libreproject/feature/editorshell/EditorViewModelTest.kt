package com.libreproject.feature.editorshell

import android.hardware.HardwareBuffer
import app.cash.turbine.test
import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.OriginFileMetadata
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class EditorViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun openDocument_successTransitionsToReady_andHandlesUnoAndContextEvents() = runTest {
        val sampleFile = tempFolder.newFile("spec.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(sampleFile, fakeLok)
        val viewModel = EditorViewModel(coordinator, fakeLok)

        viewModel.onIntent(EditorIntent.OpenDocument(DocumentUri(sampleFile.toURI().toString())))
        advanceUntilIdle()

        assertEquals(EditorUiState.LoadingPhase.Ready, viewModel.uiState.value.loadingPhase)
        val session = viewModel.uiState.value.session!!
        assertEquals("spec.odt", session.displayName)

        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.BOLD, "true"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.ContextChanged(session.sessionId, ViewId(0), EditingContext.EMBEDDED_MATH))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.formattingState.isBold)
        assertTrue(viewModel.uiState.value.isInPlaceOleActive)
    }

    @Test
    fun openDocument_failureTransitionsToFatalErrorState() = runTest {
        val missingFile = File(tempFolder.root, "missing.odt")
        val fakeLok = TestLokGateway(failOpen = true)
        val coordinator = createCoordinator(missingFile, fakeLok)
        val viewModel = EditorViewModel(coordinator, fakeLok)

        viewModel.onIntent(EditorIntent.OpenDocument(DocumentUri(missingFile.toURI().toString())))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.loadingPhase is EditorUiState.LoadingPhase.FatalError)
    }

    @Test
    fun backNavigationPriorityChain_dismissesModalThenInspectorThenOleThenClosesActivity() = runTest {
        val sampleFile = tempFolder.newFile("chain.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(sampleFile, fakeLok)
        val viewModel = EditorViewModel(coordinator, fakeLok)

        viewModel.onIntent(EditorIntent.OpenDocument(DocumentUri(sampleFile.toURI().toString())))
        advanceUntilIdle()
        val session = viewModel.uiState.value.session!!

        // Activate inspector + in-place OLE + modal JSDialog simultaneously
        viewModel.onIntent(EditorIntent.ToggleInspectorDeck(InspectorDeckType.NAVIGATOR))
        fakeLok.eventsFlow.emit(LokCallbackEvent.ContextChanged(session.sessionId, ViewId(0), EditingContext.EMBEDDED_CHART))
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.JsDialogUpdated(
                session.sessionId,
                ViewId(0),
                JsDialogPayload("7", JsDialogKind.MODAL_DIALOG, "Chart", JsDialogActionType.FULL_UPDATE, null),
            ),
        )
        advanceUntilIdle()

        viewModel.sideEffects.test {
            // 1st Back -> closes Modal JSDialog
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.activeModalJsDialog)
            assertEquals(InspectorDeckType.NAVIGATOR, viewModel.uiState.value.activeInspectorSheet)

            // 2nd Back -> closes Inspector Sheet
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.activeInspectorSheet)
            assertTrue(viewModel.uiState.value.isInPlaceOleActive)

            // 3rd Back -> exits in-place OLE
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isInPlaceOleActive)

            // 4th Back -> closes document activity
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertEquals(EditorSideEffect.FinishDocumentActivity, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createCoordinator(file: File, lok: LokEngineGateway): WorkingCopyCoordinator {
        val root = tempFolder.newFolder("work_${System.nanoTime()}")
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = root
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
                OriginFileMetadata(file.name, "application/vnd.oasis.opendocument.text", file.length(), 100L)
            }
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                destinationFile.parentFile?.mkdirs()
                file.copyTo(destinationFile, overwrite = true)
                destinationFile.length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = Result.success(Unit)
        }
        val recentDao = object : RecentDocumentDao {
            override fun observeAll(): Flow<List<RecentDocumentEntity>> = MutableStateFlow(emptyList())
            override suspend fun upsert(entity: RecentDocumentEntity) = Unit
            override suspend fun setPinned(uriRaw: String, pinned: Boolean) = Unit
            override suspend fun deleteByUri(uriRaw: String) = Unit
        }
        val journalDao = object : SessionJournalDao {
            override suspend fun findRecoverableByOrigin(originUriRaw: String): SessionJournalEntity? = null
            override fun observePendingRecoveryUris(): Flow<List<String>> = MutableStateFlow(emptyList())
            override suspend fun upsert(entity: SessionJournalEntity) = Unit
            override suspend fun updateState(sessionId: String, state: String, timestamp: Long, unflushed: Boolean) = Unit
            override suspend fun delete(sessionId: String) = Unit
        }
        return WorkingCopyCoordinator(connector, recentDao, journalDao, lok, testDispatcher)
    }

    private class TestLokGateway(private val failOpen: Boolean = false) : LokEngineGateway {
        val eventsFlow = MutableSharedFlow<LokCallbackEvent>(extraBufferCapacity = 32)
        override val events: Flow<LokCallbackEvent> = eventsFlow

        override suspend fun openSession(
            sessionId: SessionId,
            workingFilePath: String,
            displayName: String,
            mimeType: String,
            originUriRaw: String,
            password: String?,
            readOnly: Boolean,
        ): Result<DocumentSession> {
            if (failOpen) return Result.failure(IllegalStateException("Corrupted document"))
            return Result.success(
                DocumentSession(
                    sessionId = sessionId,
                    primaryViewId = ViewId(0),
                    originUri = DocumentUri(originUriRaw),
                    workingFilePath = workingFilePath,
                    displayName = displayName,
                    mimeType = mimeType,
                    family = DocumentFamily.WRITER,
                    pageOrPartCount = 2,
                    currentPartIndex = 0,
                    parts = listOf(DocumentPart(0, "Page 1", "h0"), DocumentPart(1, "Page 2", "h1")),
                    documentSizeTwips = TwipRect.A4_PAGE,
                    isReadOnly = readOnly,
                    isModified = false,
                    signatureState = SignatureState.NONE,
                ),
            )
        }

        override suspend fun createSecondaryView(sessionId: SessionId): Result<ViewId> = Result.success(ViewId(1))
        override suspend fun closeView(sessionId: SessionId, viewId: ViewId) = Unit
        override suspend fun closeSession(sessionId: SessionId) = Unit
        override suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit> = Result.success(Unit)
        override suspend fun renderTileToHardwareBuffer(sessionId: SessionId, key: TileKey, buffer: HardwareBuffer, isSpeculativePrefetch: Boolean): Result<Unit> = Result.success(Unit)
        override fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: TwipRect) = Unit
        override suspend fun postUnoCommand(sessionId: SessionId, viewId: ViewId, command: UnoCommand, args: Map<String, UnoArgValue>, notifyWhenFinished: Boolean) = Unit
        override suspend fun postTouchEvent(sessionId: SessionId, viewId: ViewId, action: LokEngineGateway.TouchAction, xTwip: Twip, yTwip: Twip, clickCount: Int, modifiers: Int) = Unit
        override suspend fun postImeExtTextInput(sessionId: SessionId, viewId: ViewId, phase: LokEngineGateway.ImeCompositionPhase, text: String) = Unit
        override suspend fun postKeyEvent(sessionId: SessionId, viewId: ViewId, type: LokEngineGateway.KeyAction, charCode: Int, keyCode: Int) = Unit
        override suspend fun sendJsDialogAction(sessionId: SessionId, viewId: ViewId, dialogId: String, widgetId: String, action: String, data: String?) = Unit
        override suspend fun saveWorkingCopy(sessionId: SessionId, exportFormatFilter: String?, targetPath: String?): Result<Unit> = Result.success(Unit)
        override suspend fun trimNativeMemory(level: Int) = Unit
    }
}
