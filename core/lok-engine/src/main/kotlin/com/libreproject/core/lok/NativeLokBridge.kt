package com.libreproject.core.lok

import android.content.Context
import android.hardware.HardwareBuffer
import com.libreproject.core.model.EngineRuntimeMode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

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
    ): Long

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
        val resolvedProfile = userProfileDir.ifBlank {
            File(context.filesDir, "lo_user_profile").apply { mkdirs() }.absolutePath
        }
        val modeCode = nativeInitialize(resolvedLibDir, resolvedProfile)
        return if (modeCode == 0) {
            EngineRuntimeMode.FULL_LIBREOFFICE_KIT
        } else {
            EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE
        }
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
    ): Long {
        ensureLibraryLoaded()
        return nativeOpenDocument(
            sessionId,
            filePath,
            title,
            familyOrdinal,
            widthTwips,
            heightTwips,
            partNames,
            partLineBlocks,
        )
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
        nativeTrimMemory(level)
    }

    override fun closeDocument(docHandle: Long) {
        ensureLibraryLoaded()
        nativeCloseDocument(docHandle)
    }

    /** Invoked directly from C++ lok_bridge_jni.cpp trampoline. */
    @Suppress("unused")
    fun onNativeCallback(sessionId: String, viewId: Int, callbackType: Int, payload: String) {
        listener?.invoke(sessionId, viewId, callbackType, payload)
    }

    private external fun nativeInitialize(nativeLibDir: String, userProfileDir: String): Int
    private external fun nativeOpenDocument(
        sessionId: String,
        filePath: String,
        title: String,
        familyOrdinal: Int,
        widthTwips: Long,
        heightTwips: Long,
        partNames: Array<String>,
        partLineBlocks: Array<String>,
    ): Long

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

    private external fun nativePostKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int)
    private external fun nativePostExtTextInput(docHandle: Long, phase: Int, text: String)
    private external fun nativeSendDialogEvent(windowId: Long, argsJson: String)
    private external fun nativeSaveAs(docHandle: Long, targetPath: String, formatFilter: String): Boolean
    private external fun nativeTrimMemory(level: Int)
    private external fun nativeCloseDocument(docHandle: Long)
}
