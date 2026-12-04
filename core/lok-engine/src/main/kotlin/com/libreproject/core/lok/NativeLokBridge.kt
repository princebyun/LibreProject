package com.libreproject.core.lok

import android.content.Context
import android.hardware.HardwareBuffer
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.EngineRuntimeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** [LokNativeBackend.openDocument] results other than a document handle (> 0). */
internal object LokOpenResult {
    const val FAILED = -1L
    const val PASSWORD_REQUIRED = -2L
    const val PASSWORD_TO_MODIFY_REQUIRED = -3L
    const val WRONG_PASSWORD = -4L
    const val WRONG_PASSWORD_TO_MODIFY = -5L
}

internal interface LokNativeBackend {
    fun setCallbackListener(listener: (sessionId: String, viewId: Int, callbackType: Int, payload: String) -> Unit)
    fun initialize(nativeLibDir: String, userProfileDir: String): EngineRuntimeMode
    fun openDocument(
        sessionId: String,
        filePath: String,
        title: String,
        familyOrdinal: Int,
        widthTwips: Long,
        heightTwips: Long,
        partNames: Array<String>,
        partLineBlocks: Array<String>,
        password: String? = null,
    ): Long

    /** `[widthTwips, heightTwips]` as the engine reports it, or null when it cannot (embedded preview). */
    fun getDocumentSizeTwips(docHandle: Long): LongArray? = null

    fun paintTileToHardwareBuffer(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        buffer: HardwareBuffer,
    ): Boolean

    fun setPart(docHandle: Long, partIndex: Int)
    fun postUnoCommand(docHandle: Long, command: String, argsJson: String, notifyWhenFinished: Boolean)
    fun postMouseEvent(docHandle: Long, type: Int, xTwip: Int, yTwip: Int, count: Int, buttons: Int, modifier: Int)
    fun setTextSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {}
    fun setGraphicSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {}
    fun postKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int)
    fun postExtTextInput(docHandle: Long, phase: Int, text: String)
    fun sendDialogEvent(windowId: Long, argsJson: String)
    fun saveAs(docHandle: Long, targetPath: String, formatFilter: String): Boolean
    fun trimMemory(level: Int)
    fun closeDocument(docHandle: Long)
}

@Singleton
internal class NativeLokBridge @Inject constructor(
    @ApplicationContext private val context: Context,
) : LokNativeBackend {

    @Volatile
    private var listener: ((String, Int, Int, String) -> Unit)? = null

    @Volatile
    private var isLibraryLoaded: Boolean = false

    /** Documents of the embedded preview runtime, rendered here instead of in native code. */
    private val embeddedModels = java.util.concurrent.ConcurrentHashMap<Long, EmbeddedPreviewModel>()
    private val embeddedRenderer = EmbeddedPreviewRenderer()

    @Volatile
    private var runtimeMode: EngineRuntimeMode? = null

    private fun ensureLibraryLoaded() {
        if (!isLibraryLoaded) {
            synchronized(this) {
                if (!isLibraryLoaded) {
                    System.loadLibrary("lok_bridge")
                    isLibraryLoaded = true
                }
            }
        }
    }

    override fun setCallbackListener(listener: (String, Int, Int, String) -> Unit) {
        this.listener = listener
    }

    override fun initialize(nativeLibDir: String, userProfileDir: String): EngineRuntimeMode {
        ensureLibraryLoaded()
        val resolvedLibDir = nativeLibDir.ifBlank { context.applicationInfo.nativeLibraryDir.orEmpty() }
        val profileDir = userProfileDir.takeIf { it.isNotBlank() }?.let(::File)
            ?: LokUserProfile.profileDir(context.filesDir)
        profileDir.mkdirs()
        // Fonts imported into the vault are mirrored here; LibreOffice reads them at start-up.
        LokUserProfile.fontsDir(context.filesDir).mkdirs()
        val modeCode = nativeInitialize(resolvedLibDir, LokUserProfile.profileUrl(profileDir))
        val mode = if (modeCode == 0) {
            EngineRuntimeMode.FULL_LIBREOFFICE_KIT
        } else {
            EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE
        }
        runtimeMode = mode
        return mode
    }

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
    ): Long {
        ensureLibraryLoaded()
        val handle = nativeOpenDocument(sessionId, filePath, password)
        if (handle > 0L && runtimeMode != EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            embeddedModels[handle] = EmbeddedPreviewModel(
                family = DocumentFamily.entries.getOrElse(familyOrdinal) { DocumentFamily.WRITER },
                title = title,
                widthTwips = widthTwips,
                heightTwips = heightTwips,
                parts = partNames.mapIndexed { index, name ->
                    EmbeddedPreviewModel.Part(
                        name = name,
                        lines = partLineBlocks.getOrNull(index)?.split('\n').orEmpty(),
                    )
                },
            )
        }
        return handle
    }

    override fun getDocumentSizeTwips(docHandle: Long): LongArray? {
        ensureLibraryLoaded()
        return nativeGetDocumentSize(docHandle)
    }

    override fun paintTileToHardwareBuffer(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        buffer: HardwareBuffer,
    ): Boolean {
        ensureLibraryLoaded()
        val embedded = embeddedModels[docHandle]
        if (embedded != null) {
            val bitmap = embeddedRenderer.renderTile(
                docHandle = docHandle,
                model = embedded,
                partIndex = partIndex,
                tileXTwips = tilePosXTwips,
                tileYTwips = tilePosYTwips,
                tileWidthTwips = tileWidthTwips,
                tileHeightTwips = tileHeightTwips,
                widthPx = buffer.width,
                heightPx = buffer.height,
            )
            return nativeBlitBitmapToHardwareBuffer(bitmap, buffer)
        }
        return nativePaintTileToHardwareBuffer(
            docHandle,
            partIndex,
            tilePosXTwips,
            tilePosYTwips,
            tileWidthTwips,
            tileHeightTwips,
            buffer,
        )
    }

    override fun setPart(docHandle: Long, partIndex: Int) {
        ensureLibraryLoaded()
        nativeSetPart(docHandle, partIndex)
    }

    override fun postUnoCommand(docHandle: Long, command: String, argsJson: String, notifyWhenFinished: Boolean) {
        ensureLibraryLoaded()
        nativePostUnoCommand(docHandle, command, argsJson, notifyWhenFinished)
    }

    override fun postMouseEvent(
        docHandle: Long,
        type: Int,
        xTwip: Int,
        yTwip: Int,
        count: Int,
        buttons: Int,
        modifier: Int,
    ) {
        ensureLibraryLoaded()
        nativePostMouseEvent(docHandle, type, xTwip, yTwip, count, buttons, modifier)
    }

    override fun setTextSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {
        ensureLibraryLoaded()
        nativeSetTextSelection(docHandle, type, xTwip, yTwip)
    }

    override fun setGraphicSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {
        ensureLibraryLoaded()
        nativeSetGraphicSelection(docHandle, type, xTwip, yTwip)
    }

    override fun postKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int) {
        ensureLibraryLoaded()
        nativePostKeyEvent(docHandle, type, charCode, keyCode)
    }

    override fun postExtTextInput(docHandle: Long, phase: Int, text: String) {
        ensureLibraryLoaded()
        nativePostExtTextInput(docHandle, phase, text)
    }

    override fun sendDialogEvent(windowId: Long, argsJson: String) {
        ensureLibraryLoaded()
        nativeSendDialogEvent(windowId, argsJson)
    }

    override fun saveAs(docHandle: Long, targetPath: String, formatFilter: String): Boolean {
        ensureLibraryLoaded()
        return nativeSaveAs(docHandle, targetPath, formatFilter)
    }

    override fun trimMemory(level: Int) {
        ensureLibraryLoaded()
        embeddedRenderer.trimMemory()
        nativeTrimMemory(level)
    }

    override fun closeDocument(docHandle: Long) {
        ensureLibraryLoaded()
        embeddedModels.remove(docHandle)
        embeddedRenderer.forget(docHandle)
        nativeCloseDocument(docHandle)
    }

    /** Invoked directly from C++ lok_bridge_jni.cpp trampoline. */
    @Suppress("unused")
    fun onNativeCallback(sessionId: String, viewId: Int, callbackType: Int, payload: String) {
        listener?.invoke(sessionId, viewId, callbackType, payload)
    }

    private external fun nativeInitialize(nativeLibDir: String, userProfileDir: String): Int
    private external fun nativeOpenDocument(sessionId: String, filePath: String, password: String?): Long
    private external fun nativeGetDocumentSize(docHandle: Long): LongArray?
    private external fun nativeBlitBitmapToHardwareBuffer(bitmap: android.graphics.Bitmap, buffer: HardwareBuffer): Boolean

    private external fun nativePaintTileToHardwareBuffer(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        buffer: HardwareBuffer,
    ): Boolean

    private external fun nativeSetPart(docHandle: Long, partIndex: Int)
    private external fun nativePostUnoCommand(
        docHandle: Long,
        command: String,
        argsJson: String,
        notifyWhenFinished: Boolean,
    )

    private external fun nativePostMouseEvent(
        docHandle: Long,
        type: Int,
        xTwip: Int,
        yTwip: Int,
        count: Int,
        buttons: Int,
        modifier: Int,
    )

    private external fun nativeSetTextSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int)
    private external fun nativeSetGraphicSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int)
    private external fun nativePostKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int)
    private external fun nativePostExtTextInput(docHandle: Long, phase: Int, text: String)
    private external fun nativeSendDialogEvent(windowId: Long, argsJson: String)
    private external fun nativeSaveAs(docHandle: Long, targetPath: String, formatFilter: String): Boolean
    private external fun nativeTrimMemory(level: Int)
    private external fun nativeCloseDocument(docHandle: Long)
}
