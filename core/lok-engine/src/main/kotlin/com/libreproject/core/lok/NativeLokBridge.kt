package com.libreproject.core.lok

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.util.Log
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

/** Everything known about why the engine did not start, in the order the steps ran. */
internal fun describeEngineFailure(assetsUnpacked: Boolean, loadFailure: String?, startFailure: String?): String =
    listOfNotNull(
        "Unpacking the engine's files failed".takeUnless { assetsUnpacked },
        loadFailure?.ifBlank { null },
        startFailure?.ifBlank { null },
    ).distinct().joinToString("\n").ifEmpty { "Unknown error" }

internal interface LokNativeBackend {
    fun setCallbackListener(listener: (sessionId: String, viewId: Int, callbackType: Int, payload: String) -> Unit)
    fun initialize(nativeLibDir: String, userProfileDir: String): EngineRuntimeMode

    /** See [LokEngineGateway.lastInitDiagnostic]. */
    fun lastInitDiagnostic(): String? = null

    /** Last native error string from `LibreOfficeKit::getError()` on load/save failure (#47). */
    fun lastNativeError(): String? = null

    /** `true` when the engine runtime assets are bundled in this APK (#48). */
    fun isEngineBundled(): Boolean = false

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
        readOnly: Boolean = false,
        /** Import options for formats that need them ([DelimitedTextFormat.loadOptions]), else `null`. */
        loadOptions: String? = null,
        /** JSON arguments of LOK's `initializeForRendering`. */
        renderOptions: String = "",
    ): Long

    /** `true` when LibreOffice opened the document read-only (requested or modify-password declined). */
    fun isDocumentReadOnly(docHandle: Long): Boolean = false

    /** Switches view read-only mode on an open session via LOK `setViewReadOnly` (G9). */
    fun setViewReadOnly(docHandle: Long, readOnly: Boolean): Boolean = false

    /** Writer page rectangles (`x, y, w, h; ...`) from `getPartPageRectangles` (G14). */
    fun getPartPageRectangles(docHandle: Long): String? = null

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

    /** JSON about a sheet or slide (see [LokPartInfo]), or null in embedded preview. */
    fun getPartInfo(docHandle: Long, partIndex: Int): String? = null

    /** Shows the slides (0) or their notes pages (1). */
    fun setPartMode(docHandle: Long, partMode: Int) {}

    /** `[widthTwips, heightTwips]` as the engine reports it, or null when it cannot (embedded preview). */
    fun getDocumentSizeTwips(docHandle: Long): LongArray? = null

    /** Queries LibreOfficeKit `getCommandValues(command)` JSON payload, or null in embedded preview. */
    fun getCommandValues(docHandle: Long, command: String): String? = null

    /** The selection as [mimeType], or null when nothing is selected or it has no such form. */
    fun getTextSelection(docHandle: Long, mimeType: String): String? = null

    /** Puts the same content in several text formats on the engine's clipboard of this document. */
    fun setClipboard(docHandle: Long, mimeTypes: Array<String>, contents: Array<String>): Boolean = false

    fun paintTileToBitmap(
        docHandle: Long,
        partIndex: Int,
        editMode: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        bitmap: Bitmap,
    ): Boolean = false

    fun setPart(docHandle: Long, partIndex: Int)
    fun selectPart(docHandle: Long, partIndex: Int, selectMode: Int) {}
    fun moveSelectedParts(docHandle: Long, position: Int, duplicate: Boolean) {}
    fun setClientZoom(
        docHandle: Long,
        tilePixelWidth: Int,
        tilePixelHeight: Int,
        tileTwipWidth: Int,
        tileTwipHeight: Int,
    ) {}
    fun setClientVisibleArea(docHandle: Long, xTwip: Int, yTwip: Int, widthTwip: Int, heightTwip: Int) {}
    fun postUnoCommand(docHandle: Long, command: String, argsJson: String, notifyWhenFinished: Boolean)
    fun postMouseEvent(docHandle: Long, type: Int, xTwip: Int, yTwip: Int, count: Int, buttons: Int, modifier: Int)
    fun setTextSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {}
    fun setGraphicSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {}
    fun postKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int)
    fun postExtTextInput(docHandle: Long, phase: Int, text: String)
    fun sendDialogEvent(docHandle: Long, windowId: Long, argsJson: String)

    /** Fills the content control at the cursor. An item index the control does not have crashes the engine. */
    fun sendContentControlEvent(docHandle: Long, argsJson: String) {}

    /** [filterOptions] is passed to the engine's export filter as is; empty = the engine's defaults. */
    fun saveAs(docHandle: Long, targetPath: String, formatFilter: String, filterOptions: String): Boolean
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

    @Volatile
    private var preloadFailureDiagnostic: String? = null

    @Volatile
    private var lastInitDiagnosticMessage: String? = null

    private val embeddedStrategy = EmbeddedPreviewRuntimeStrategy()
    private val fullStrategy = FullLokRuntimeStrategy(
        paintBitmap = ::nativePaintTileToBitmap,
        queryCommandValues = ::nativeGetCommandValues,
    )

    @Volatile
    private var activeStrategy: LokRuntimeStrategy = embeddedStrategy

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
            var currentLib = ""
            try {
                for (lib in LOK_NATIVE_DEPENDENCIES) {
                    currentLib = lib
                    System.loadLibrary(lib)
                }
                currentLib = "lo-native-code"
                System.loadLibrary("lo-native-code")
                preloadFailureDiagnostic = null
                isFullLokPreloaded = true
            } catch (e: UnsatisfiedLinkError) {
                val detail = "System.loadLibrary($currentLib) failed: ${e.message ?: "UnsatisfiedLinkError"}"
                preloadFailureDiagnostic = detail
                Log.i(TAG, "Full LibreOffice preload skipped ($detail)")
            }
        }
    }

    override fun lastInitDiagnostic(): String? = lastInitDiagnosticMessage

    override fun lastNativeError(): String? =
        if (isLibraryLoaded) runCatching { nativeGetLastNativeError() }.getOrNull() else null

    override fun isEngineBundled(): Boolean = LokRuntimeAssetUnpacker.isEngineBundled(context)

    override fun setCallbackListener(listener: (String, Int, Int, String) -> Unit) {
        this.listener = listener
    }

    private var clearedTempFolder = false

    override fun initialize(nativeLibDir: String, userProfileDir: String): EngineRuntimeMode {
        ensureLibraryLoaded()
        val resolvedLibDir = nativeLibDir.ifBlank { context.applicationInfo.nativeLibraryDir.orEmpty() }
        val dataDir = context.applicationInfo.dataDir.orEmpty()
        val cacheDir = context.cacheDir.absolutePath
        val tempFolder = File(context.noBackupFilesDir, "lok_tmp")
        if (!clearedTempFolder) {
            // What a killed process left behind; Android does not empty this folder.
            tempFolder.deleteRecursively()
            clearedTempFolder = true
        }
        val tempDir = tempFolder.apply { mkdirs() }.absolutePath
        val apkFile = context.packageResourcePath.orEmpty()
        val profileDir = userProfileDir.takeIf { it.isNotBlank() }?.let(::File)
            ?: LokUserProfile.profileDir(context.filesDir)
        profileDir.mkdirs()
        // Fonts imported into the vault are mirrored here; fontconfig reads them at start-up.
        LokUserProfile.fontsDir(context.filesDir).mkdirs()

        // Extract assets/unpack (sofficerc, UNO .rdb, bundled fonts, rewritten fonts.conf) if bundled.
        val engineBundled = LokRuntimeAssetUnpacker.isEngineBundled(context)
        val unpacked = LokRuntimeAssetUnpacker.ensureUnpacked(context)
        if (engineBundled && !unpacked) {
            val detail = "Unpacking LibreOffice runtime assets failed (check available storage)"
            lastInitDiagnosticMessage = detail
            throw LokEngineOperationException(detail)
        }
        tryPreloadFullLibreOfficeLibraries()

        val allowedExtRefPaths = if (dataDir.isNotEmpty()) {
            LokExternalPathPolicy.buildAllowedExtRefPaths(
                dataDir = File(dataDir),
                filesDir = context.filesDir,
                cacheDir = context.cacheDir,
                tempDir = tempFolder,
                userProfileDir = profileDir,
            )
        } else {
            tempDir
        }

        val modeCode = nativeInitialize(
            resolvedLibDir,
            dataDir,
            cacheDir,
            apkFile,
            context.assets,
            LokUserProfile.profileUrl(profileDir),
            tempDir,
            allowedExtRefPaths,
        )
        val mode = if (modeCode == 0) {
            lastInitDiagnosticMessage = null
            activeStrategy = fullStrategy
            EngineRuntimeMode.FULL_LIBREOFFICE_KIT
        } else {
            val nativeDiag = runCatching { nativeGetLastInitError() }.getOrNull()
            val failure = describeEngineFailure(unpacked, preloadFailureDiagnostic, nativeDiag)
            // Without an engine to start, the failed library lookups are expected and no reason to show.
            lastInitDiagnosticMessage = failure.takeIf { engineBundled }
            Log.w(TAG, "Full LibreOfficeKit unavailable; using embedded preview: $failure")
            activeStrategy = embeddedStrategy
            EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE
        }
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
        readOnly: Boolean,
        loadOptions: String?,
        renderOptions: String,
    ): Long {
        ensureLibraryLoaded()
        val strategy = activeStrategy
        val target = strategy.resolveDocumentTarget(filePath)
        val handle = nativeOpenDocument(sessionId, target, password, readOnly, loadOptions, renderOptions)
        if (handle > 0L) {
            strategy.onDocumentOpened(
                docHandle = handle,
                title = title,
                familyOrdinal = familyOrdinal,
                widthTwips = widthTwips,
                heightTwips = heightTwips,
                partNames = partNames,
                partLineBlocks = partLineBlocks,
            )
        }
        return handle
    }

    override fun isDocumentReadOnly(docHandle: Long): Boolean {
        ensureLibraryLoaded()
        return nativeIsDocumentReadOnly(docHandle)
    }

    override fun setViewReadOnly(docHandle: Long, readOnly: Boolean): Boolean {
        ensureLibraryLoaded()
        return nativeSetViewReadOnly(docHandle, readOnly)
    }

    override fun getPartPageRectangles(docHandle: Long): String? {
        ensureLibraryLoaded()
        return nativeGetPartPageRectangles(docHandle)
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

    override fun getPartInfo(docHandle: Long, partIndex: Int): String? {
        ensureLibraryLoaded()
        return nativeGetPartInfo(docHandle, partIndex)
    }

    override fun setPartMode(docHandle: Long, partMode: Int) {
        ensureLibraryLoaded()
        nativeSetPartMode(docHandle, partMode)
    }

    override fun getDocumentSizeTwips(docHandle: Long): LongArray? {
        ensureLibraryLoaded()
        return nativeGetDocumentSize(docHandle)
    }

    override fun getCommandValues(docHandle: Long, command: String): String? {
        ensureLibraryLoaded()
        return activeStrategy.getCommandValues(docHandle, command)
    }

    override fun getTextSelection(docHandle: Long, mimeType: String): String? {
        ensureLibraryLoaded()
        return nativeGetTextSelection(docHandle, mimeType)
    }

    override fun setClipboard(docHandle: Long, mimeTypes: Array<String>, contents: Array<String>): Boolean {
        ensureLibraryLoaded()
        return nativeSetClipboard(docHandle, mimeTypes, contents)
    }

    override fun paintTileToBitmap(
        docHandle: Long,
        partIndex: Int,
        editMode: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        bitmap: Bitmap,
    ): Boolean {
        ensureLibraryLoaded()
        return activeStrategy.paintTileToBitmap(
            docHandle,
            partIndex,
            editMode,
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

    override fun selectPart(docHandle: Long, partIndex: Int, selectMode: Int) {
        ensureLibraryLoaded()
        nativeSelectPart(docHandle, partIndex, selectMode)
    }

    override fun moveSelectedParts(docHandle: Long, position: Int, duplicate: Boolean) {
        ensureLibraryLoaded()
        nativeMoveSelectedParts(docHandle, position, duplicate)
    }

    override fun setClientZoom(
        docHandle: Long,
        tilePixelWidth: Int,
        tilePixelHeight: Int,
        tileTwipWidth: Int,
        tileTwipHeight: Int,
    ) {
        ensureLibraryLoaded()
        nativeSetClientZoom(docHandle, tilePixelWidth, tilePixelHeight, tileTwipWidth, tileTwipHeight)
    }

    override fun setClientVisibleArea(docHandle: Long, xTwip: Int, yTwip: Int, widthTwip: Int, heightTwip: Int) {
        ensureLibraryLoaded()
        nativeSetClientVisibleArea(docHandle, xTwip, yTwip, widthTwip, heightTwip)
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

    override fun sendContentControlEvent(docHandle: Long, argsJson: String) {
        ensureLibraryLoaded()
        nativeSendContentControlEvent(docHandle, argsJson)
    }

    override fun saveAs(docHandle: Long, targetPath: String, formatFilter: String, filterOptions: String): Boolean {
        ensureLibraryLoaded()
        val target = activeStrategy.resolveDocumentTarget(targetPath)
        return nativeSaveAs(docHandle, target, formatFilter, filterOptions)
    }

    override fun trimMemory(level: Int) {
        activeStrategy.trimMemory()
        val target = LokMemoryTrim.targetFor(level)
        // Nothing to free before the engine ran, and low memory is no time to load its library.
        if (target == LokMemoryTrim.NONE || !isLibraryLoaded) return
        nativeTrimMemory(target)
    }

    override fun closeDocument(docHandle: Long) {
        ensureLibraryLoaded()
        activeStrategy.onDocumentClosed(docHandle)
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
        tempDir: String,
        allowedExtRefPaths: String,
    ): Int

    private external fun nativeGetLastInitError(): String?
    private external fun nativeGetLastNativeError(): String?

    private external fun nativeOpenDocument(
        sessionId: String,
        filePath: String,
        password: String?,
        readOnly: Boolean,
        loadOptions: String?,
        renderOptions: String,
    ): Long
    private external fun nativeIsDocumentReadOnly(docHandle: Long): Boolean
    private external fun nativeSetViewReadOnly(docHandle: Long, readOnly: Boolean): Boolean
    private external fun nativeGetPartPageRectangles(docHandle: Long): String?
    private external fun nativeGetDocumentType(docHandle: Long): Int
    private external fun nativeGetPartsCount(docHandle: Long): Int
    private external fun nativeGetCurrentPart(docHandle: Long): Int
    private external fun nativeGetPartName(docHandle: Long, partIndex: Int): String?
    private external fun nativeGetPartHash(docHandle: Long, partIndex: Int): String?
    private external fun nativeGetPartInfo(docHandle: Long, partIndex: Int): String?
    private external fun nativeSetPartMode(docHandle: Long, partMode: Int)
    private external fun nativeGetCommandValues(docHandle: Long, command: String): String?
    private external fun nativeGetTextSelection(docHandle: Long, mimeType: String): String?
    private external fun nativeSetClipboard(docHandle: Long, mimeTypes: Array<String>, contents: Array<String>): Boolean
    private external fun nativeGetDocumentSize(docHandle: Long): LongArray?
    private external fun nativePaintTileToBitmap(
        docHandle: Long,
        partIndex: Int,
        editMode: Int,
        tilePosXTwips: Long,
        tilePosYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        bitmap: Bitmap,
    ): Boolean

    private external fun nativeSetPart(docHandle: Long, partIndex: Int)
    private external fun nativeSelectPart(docHandle: Long, partIndex: Int, selectMode: Int)
    private external fun nativeMoveSelectedParts(docHandle: Long, position: Int, duplicate: Boolean)
    private external fun nativeSetClientZoom(
        docHandle: Long,
        tilePixelWidth: Int,
        tilePixelHeight: Int,
        tileTwipWidth: Int,
        tileTwipHeight: Int,
    )
    private external fun nativeSetClientVisibleArea(
        docHandle: Long,
        xTwip: Int,
        yTwip: Int,
        widthTwip: Int,
        heightTwip: Int,
    )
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
    private external fun nativeSendContentControlEvent(docHandle: Long, argsJson: String)
    private external fun nativeSaveAs(
        docHandle: Long,
        targetPath: String,
        formatFilter: String,
        filterOptions: String,
    ): Boolean
    private external fun nativeTrimMemory(target: Int)
    private external fun nativeCloseDocument(docHandle: Long)

    private companion object {
        const val TAG = "NativeLokBridge"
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
