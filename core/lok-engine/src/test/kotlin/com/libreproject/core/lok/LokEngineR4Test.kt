package com.libreproject.core.lok

import android.hardware.HardwareBuffer
import app.cash.turbine.test
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LokEngineR4Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = LokCommandDispatcher()

    @After
    fun tearDown() {
        dispatcher.shutdown()
    }

    @Test
    fun callbackTypeConstants_andUnoCommandResultRouting_matchUpstreamLokAbi() {
        assertEquals(16, LokCallbackType.UNO_COMMAND_RESULT)
        assertEquals(32, LokCallbackType.COMMENT)
        assertEquals(46, LokCallbackType.JSDIALOG)
        assertEquals(50, LokCallbackType.INVALIDATE_SHEET_GEOMETRY)

        val emitted = mutableListOf<LokCallbackEvent>()
        val router = LokNativeCallbackRouter(emit = { emitted += it })
        router.route(
            sessionId = SessionId("s1"),
            viewId = ViewId(0),
            record = null,
            callbackType = LokCallbackType.UNO_COMMAND_RESULT,
            payload = """{"commandName":".uno:Save","success":true,"result":{"type":"boolean","value":"true"}}""",
        )

        val event = emitted.single() as LokCallbackEvent.UnoCommandResult
        assertEquals(".uno:Save", event.commandName)
        assertTrue(event.success)
        assertTrue(event.resultJson.contains("boolean"))
    }

    @Test
    fun getCommandValues_returnsPayloadInFullModeAndFailsCleanlyWhenUnavailable() = runTest {
        val valuesByCmd = mutableMapOf(".uno:CharFontName" to """{"commandValues":{"Liberation Sans":[]}}""")
        val fakeBackend = object : LokNativeBackend {
            private var listener: ((String, Int, Int, String) -> Unit)? = null
            override fun setCallbackListener(listener: (String, Int, Int, String) -> Unit) {
                this.listener = listener
            }
            override fun initialize(nativeLibDir: String, userProfileDir: String) = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            override fun openDocument(
                sessionId: String,
                filePath: String,
                title: String,
                familyOrdinal: Int,
                widthTwips: Long,
                heightTwips: Long,
                partNames: Array<String>,
                partLineBlocks: Array<String>,
                password: String?,
                readOnly: Boolean,
            ): Long = 77L
            override fun getCommandValues(docHandle: Long, command: String): String? = valuesByCmd[command]
            override fun paintTileToHardwareBuffer(docHandle: Long, partIndex: Int, tilePosXTwips: Long, tilePosYTwips: Long, tileWidthTwips: Long, tileHeightTwips: Long, buffer: HardwareBuffer) = true
            override fun setPart(docHandle: Long, partIndex: Int) = Unit
            override fun postUnoCommand(docHandle: Long, command: String, argsJson: String, notifyWhenFinished: Boolean) = Unit
            override fun postMouseEvent(docHandle: Long, type: Int, xTwip: Int, yTwip: Int, count: Int, buttons: Int, modifier: Int) = Unit
            override fun postKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int) = Unit
            override fun postExtTextInput(docHandle: Long, phase: Int, text: String) = Unit
            override fun sendDialogEvent(docHandle: Long, windowId: Long, argsJson: String) = Unit
            override fun saveAs(docHandle: Long, targetPath: String, formatFilter: String) = true
            override fun trimMemory(level: Int) = Unit
            override fun closeDocument(docHandle: Long) = Unit

            fun fireUnoResult(sessionId: String, payload: String) {
                listener?.invoke(sessionId, 0, LokCallbackType.UNO_COMMAND_RESULT, payload)
            }
        }

        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val doc = tempFolder.newFile("sample.odt").apply { writeText("stub") }
        val session = gateway.openSession(
            sessionId = SessionId("s-cmd"),
            workingFilePath = doc.absolutePath,
            displayName = "sample.odt",
            mimeType = "application/vnd.oasis.opendocument.text",
            originUriRaw = doc.toURI().toString(),
        ).getOrThrow()

        val found = gateway.getCommandValues(session.sessionId, ".uno:CharFontName")
        assertTrue(found.isSuccess)
        assertTrue(found.getOrThrow().contains("Liberation Sans"))

        val missing = gateway.getCommandValues(session.sessionId, ".uno:UnknownCommand")
        assertTrue(missing.isFailure)

        gateway.events.test {
            fakeBackend.fireUnoResult(
                session.sessionId.value,
                """{"commandName":".uno:Bold","success":false}""",
            )
            val evt = awaitItem() as LokCallbackEvent.UnoCommandResult
            assertEquals(".uno:Bold", evt.commandName)
            assertFalse(evt.success)
        }
    }
}
