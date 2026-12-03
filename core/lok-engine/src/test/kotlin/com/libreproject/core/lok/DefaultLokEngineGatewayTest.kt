package com.libreproject.core.lok

import android.hardware.HardwareBuffer
import app.cash.turbine.test
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SessionId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DefaultLokEngineGatewayTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = LokCommandDispatcher()

    @After
    fun tearDown() {
        dispatcher.shutdown()
    }

    @Test
    fun openSessionAndSelectPart_emitsEventsAndUpdatesActivePart() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())

        val csv = tempFolder.newFile("data.csv").apply {
            writeText("Name,Score\nAlice,95\nBob,88")
        }

        gateway.events.test {
            val session = gateway.openSession(
                sessionId = SessionId("sess-1"),
                workingFilePath = csv.absolutePath,
                displayName = "data.csv",
                mimeType = "text/csv",
                originUriRaw = csv.toURI().toString(),
            ).getOrThrow()

            assertEquals(EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE, session.runtimeMode)
            assertEquals(1, session.pageOrPartCount)

            val ctxEvent = awaitItem()
            assertTrue(ctxEvent is LokCallbackEvent.ContextChanged)

            val switchRes = gateway.selectPart(SessionId("sess-1"), 0)
            assertTrue(switchRes.isSuccess)
            assertTrue(awaitItem() is LokCallbackEvent.DocumentSizeOrPartsChanged)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            gateway.closeSession(SessionId("sess-1"))
            assertEquals(1, fakeBackend.closedHandles.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private class FakeLokNativeBackend : LokNativeBackend {
        val closedHandles = mutableListOf<Long>()
        private var cb: ((String, Int, Int, String) -> Unit)? = null

        override fun setCallbackListener(listener: (String, Int, Int, String) -> Unit) {
            cb = listener
        }

        override fun initialize(nativeLibDir: String, userProfileDir: String): EngineRuntimeMode =
            EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE

        override fun openDocument(
            sessionId: String,
            filePath: String,
            title: String,
            familyOrdinal: Int,
            widthTwips: Long,
            heightTwips: Long,
            partNames: Array<String>,
            partLineBlocks: Array<String>,
        ): Long = 101L

        override fun paintTileToHardwareBuffer(
            docHandle: Long,
            partIndex: Int,
            tilePosXTwips: Long,
            tilePosYTwips: Long,
            tileWidthTwips: Long,
            tileHeightTwips: Long,
            buffer: HardwareBuffer,
        ): Boolean = true

        override fun setPart(docHandle: Long, partIndex: Int) = Unit
        override fun postUnoCommand(docHandle: Long, command: String, argsJson: String, notifyWhenFinished: Boolean) = Unit
        override fun postMouseEvent(docHandle: Long, type: Int, xTwip: Int, yTwip: Int, count: Int, buttons: Int, modifier: Int) = Unit
        override fun postKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int) = Unit
        override fun postExtTextInput(docHandle: Long, phase: Int, text: String) = Unit
        override fun sendDialogEvent(windowId: Long, argsJson: String) = Unit
        override fun saveAs(docHandle: Long, targetPath: String, formatFilter: String): Boolean = true
        override fun trimMemory(level: Int) = Unit
        override fun closeDocument(docHandle: Long) {
            closedHandles += docHandle
        }
    }
}
