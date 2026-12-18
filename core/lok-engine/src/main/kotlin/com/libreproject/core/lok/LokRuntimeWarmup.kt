package com.libreproject.core.lok

import android.content.Context

/**
 * Start-up pre-warm for the LibreOffice runtime. Unpacking `assets/unpack` (UNO registries,
 * fonts, `fonts.conf`) on a background thread at application start takes that cost off the
 * first document open. Safe to race with `NativeLokBridge.initialize`: both go through the same
 * single-flight, atomic-write unpacker.
 */
object LokRuntimeWarmup {
    /** Blocking file work: call it off the main thread. Returns false when no runtime is bundled. */
    fun unpackRuntimeAssets(context: Context): Boolean =
        LokRuntimeAssetUnpacker.ensureUnpacked(context.applicationContext)
}
