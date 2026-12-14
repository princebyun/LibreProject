package com.libreproject.core.lok

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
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

/** Upstream LibreOfficeKitDocumentType values matching `lok_abi.h` (libreoffice-26.2.7.3). */
internal object LokDocumentType {
    const val UNKNOWN = -1
    const val TEXT = 0
    const val SPREADSHEET = 1
    const val PRESENTATION = 2
    const val DRAWING = 3
    const val OTHER = 4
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

    /** Upstream `LibreOfficeKitDocumentType` (0..4), or [LokDocumentType.UNKNOWN] in embedded preview. */
    fun getDocumentType(docHandle: Long): Int = LokDocumentType.UNKNOWN

    /** Authentic LOK part count (> 0), or -1 in embedded preview. */
    fun getPartsCount(docHandle: Long): Int = -1

    /** Authentic active 0-based part index, or -1 in embedded preview. */
    fun getCurrentPart(docHandle: Long): Int = -1

    /** Authentic LOK part name, or null in embedded preview. */
    fun getPartName(docHandle: Long, partIndex: Int): String? = null

    /** Authentic LOK part hash, or null in embedded preview. */
    fun getPartHash(docHandle: Long, partIndex: Int): String? = null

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

    fun paintTileToBitmap(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        bitmap: Bitmap,
    ): Boolean = false

    fun setPart(docHandle: Long, partIndex: Int)
    fun postUnoCommand(docHandle: Long, command: String, argsJson: String, notifyWhenFinished: Boolean)
    fun postMouseEvent(docHandle: Long, type: Int, xTwip: Int, yTwip: Int, count: Int, buttons: Int, modifier: Int)
    fun setTextSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {}
    fun setGraphicSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {}
    fun postKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int)
    fun postExtTextInput(docHandle: Long, phase: Int, text: String)
    fun sendDialogEvent(docHandle: Long, windowId: Long, argsJson: String)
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

    @Volatile
    private var isFullLokPreloaded: Boolean = false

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

    /**
     * Loads the NSS/NSPR runtime libraries and `liblo-native-code.so` via `System.loadLibrary` in
     * upstream dependency order so Android triggers `liblo-native-code.so`'s `JNI_OnLoad` and
     * binds all `DT_NEEDED` dependencies inside the app linker namespace.
     * Fails silently on preview-only builds where `liblo-native-code.so` is not packaged.
     */
    private fun tryPreloadFullLibreOfficeLibraries() {
        if (isFullLokPreloaded) return
        synchronized(this) {
            if (isFullLokPreloaded) return
            try {
                for (lib in LOK_NATIVE_DEPENDENCIES) {
                    System.loadLibrary(lib)
                }
                System.loadLibrary("lo-native-code")
                isFullLokPreloaded = true
            } catch (_: UnsatisfiedLinkError) {
                // Full LibreOffice core is not bundled in this build; nativeInitialize falls back cleanly.
            }
        }
    }

    override fun setCallbackListener(listener: (String, Int, Int, String) -> Unit) {
        this.listener = listener
    }

    override fun initialize(nativeLibDir: String, userProfileDir: String): EngineRuntimeMode {
        ensureLibraryLoaded()
        val resolvedLibDir = nativeLibDir.ifBlank { context.applicationInfo.nativeLibraryDir.orEmpty() }
        val dataDir = context.applicationInfo.dataDir.orEmpty()
        val cacheDir = context.cacheDir.absolutePath
        val apkFile = context.packageResourcePath.orEmpty()
        val profileDir = userProfileDir.takeIf { it.isNotBlank() }?.let(::File)
            ?: LokUserProfile.profileDir(context.filesDir)
        profileDir.mkdirs()
        // Fonts imported into the vault are mirrored here; fontconfig reads them at start-up.
        LokUserProfile.fontsDir(context.filesDir).mkdirs()

        // Extract assets/unpack (sofficerc, UNO .rdb, bundled fonts, rewritten fonts.conf) if bundled.
        LokRuntimeAssetUnpacker.ensureUnpacked(context)
        tryPreloadFullLibreOfficeLibraries()

        val modeCode = nativeInitialize(
            resolvedLibDir,
            dataDir,
            cacheDir,
            apkFile,
            context.assets,
            LokUserProfile.profileUrl(profileDir),
        )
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
        val target = if (runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            LokRuntimeAssetUnpacker.toLokFileUrl(filePath)
        } else {
            filePath
        }
        val handle = nativeOpenDocument(sessionId, target, password)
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

    override fun getDocumentType(docHandle: Long): Int {
        ensureLibraryLoaded()
        return nativeGetDocumentType(docHandle)
    }

    override fun getPartsCount(docHandle: Long): Int {
        ensureLibraryLoaded()
        return nativeGetPartsCount(docHandle)
    }

    override fun getCurrentPart(docHandle: Long): Int {
        ensureLibraryLoaded()
        return nativeGetCurrentPart(docHandle)
    }

    override fun getPartName(docHandle: Long, partIndex: Int): String? {
        ensureLibraryLoaded()
        return nativeGetPartName(docHandle, partIndex)
    }

    override fun getPartHash(docHandle: Long, partIndex: Int): String? {
        ensureLibraryLoaded()
        return nativeGetPartHash(docHandle, partIndex)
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

    override fun paintTileToBitmap(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        bitmap: Bitmap,
    ): Boolean {
        ensureLibraryLoaded()
        val embedded = embeddedModels[docHandle]
        if (embedded != null) {
            val rendered = embeddedRenderer.renderTile(
                docHandle = docHandle,
                model = embedded,
                partIndex = partIndex,
                tileXTwips = tilePosXTwips,
                tileYTwips = tilePosYTwips,
                tileWidthTwips = tileWidthTwips,
                tileHeightTwips = tileHeightTwips,
                widthPx = bitmap.width,
                heightPx = bitmap.height,
            )
            Canvas(bitmap).drawBitmap(rendered, 0f, 0f, null)
            return true
        }
        return nativePaintTileToBitmap(
            docHandle,
            partIndex,
            tilePosXTwips,
            tilePosYTwips,
            tileWidthTwips,
            tileHeightTwips,
            bitmap,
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

    override fun sendDialogEvent(docHandle: Long, windowId: Long, argsJson: String) {
        ensureLibraryLoaded()
        nativeSendDialogEvent(docHandle, windowId, argsJson)
    }

    override fun saveAs(docHandle: Long, targetPath: String, formatFilter: String): Boolean {
        ensureLibraryLoaded()
        val target = if (runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT) {
            LokRuntimeAssetUnpacker.toLokFileUrl(targetPath)
        } else {
            targetPath
        }
        return nativeSaveAs(docHandle, target, formatFilter)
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

    private external fun nativeInitialize(
        nativeLibDir: String,
        dataDir: String,
        cacheDir: String,
        apkFile: String,
        assetManager: AssetManager,
        userProfileDir: String,
    ): Int

    private external fun nativeOpenDocument(sessionId: String, filePath: String, password: String?): Long
    private external fun nativeGetDocumentType(docHandle: Long): Int
    private external fun nativeGetPartsCount(docHandle: Long): Int
    private external fun nativeGetCurrentPart(docHandle: Long): Int
    private external fun nativeGetPartName(docHandle: Long, partIndex: Int): String?
    private external fun nativeGetPartHash(docHandle: Long, partIndex: Int): String?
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

    private external fun nativePaintTileToBitmap(
        docHandle: Long,
        partIndex: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        bitmap: Bitmap,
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
    private external fun nativeSendDialogEvent(docHandle: Long, windowId: Long, argsJson: String)
    private external fun nativeSaveAs(docHandle: Long, targetPath: String, formatFilter: String): Boolean
    private external fun nativeTrimMemory(level: Int)
    private external fun nativeCloseDocument(docHandle: Long)

    private companion object {
        // Matches upstream android/Bootstrap/src/org/libreoffice/kit/LibreOfficeKit.java load order.
        val LOK_NATIVE_DEPENDENCIES = listOf(
            "nspr4",
            "plds4",
            "plc4",
            "nssutil3",
            "freebl3",
            "sqlite3",
            "softokn3",
            "nss3",
            "nssckbi",
            "nssdbm3",
            "smime3",
            "ssl3",
            "c++_shared",
        )
    }
}
