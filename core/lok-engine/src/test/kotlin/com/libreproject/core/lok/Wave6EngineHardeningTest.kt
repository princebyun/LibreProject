package com.libreproject.core.lok

import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class Wave6EngineHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun commandDispatcherWatchdogReportsStallAndRecovery() = runBlocking {
        val dispatcher = LokCommandDispatcher(watchdogPollIntervalMs = 25L)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stalls = Channel<EngineWatchdogStall>(Channel.UNLIMITED)
        // Subscribed before the slow task starts: the flow does not replay.
        val collector = launch(Dispatchers.Unconfined) {
            dispatcher.stalls.collect { stalls.send(it) }
        }
        try {
            // Off this thread, which the latches below block.
            val task = async(Dispatchers.Default) {
                dispatcher.execute(
                    priority = LokCommandPriority.P0_REALTIME,
                    taskKind = "slow_test_op",
                    stallThresholdMs = 60L,
                ) {
                    started.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    42
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            val stall = withTimeout(5_000L) { stalls.receive() }
            assertFalse(stall.recovered)
            assertEquals("slow_test_op", stall.taskKind)
            release.countDown()
            assertEquals(42, task.await())
            val recovery = withTimeout(5_000L) { stalls.receive() }
            assertTrue(recovery.recovered)
        } finally {
            collector.cancel()
            dispatcher.shutdown()
        }
    }

    @Test
    fun assetUnpackerPrunesObsoleteFilesOnUpdate() {
        val targetRoot = tempFolder.newFolder("lok_data")
        val fontCache = tempFolder.newFolder("font_cache")
        val userFonts = tempFolder.newFolder("user_fonts")

        val v1Files = mapOf(
            "unpack/program/sofficerc" to "[Bootstrap]\n",
            "unpack/program/udkapi.rdb" to "udk1",
            "unpack/program/offapi.rdb" to "off1",
            "unpack/program/legacy_old.rdb" to "old",
            "unpack/etc/fonts/fonts.conf" to "<fontconfig><cachedir>@@FONT_CACHE_DIR@@</cachedir></fontconfig>",
        )
        fun listFrom(files: Map<String, String>): (String) -> Array<String>? = { dir ->
            val prefix = "$dir/"
            files.keys
                .filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix).substringBefore('/') }
                .distinct()
                .toTypedArray()
                .takeIf { it.isNotEmpty() }
        }

        assertTrue(
            LokRuntimeAssetUnpacker.unpackDirectoryTree(
                listAssets = listFrom(v1Files),
                openAsset = { path -> ByteArrayInputStream(v1Files.getValue(path).toByteArray()) },
                targetRoot = targetRoot,
                fontCacheDir = fontCache,
                userFontsDir = userFonts,
                stampContent = "v1",
            ),
        )
        assertTrue(File(targetRoot, "program/legacy_old.rdb").isFile)

        // Update to v2 without legacy_old.rdb -> obsolete file must be pruned (#48).
        val v2Files = v1Files - "unpack/program/legacy_old.rdb"
        assertTrue(
            LokRuntimeAssetUnpacker.unpackDirectoryTree(
                listAssets = listFrom(v2Files),
                openAsset = { path -> ByteArrayInputStream(v2Files.getValue(path).toByteArray()) },
                targetRoot = targetRoot,
                fontCacheDir = fontCache,
                userFontsDir = userFonts,
                stampContent = "v2",
            ),
        )
        assertFalse(File(targetRoot, "program/legacy_old.rdb").exists())
        assertTrue(File(targetRoot, "program/sofficerc").isFile)
    }

    @Test
    fun cancelledQueuedTileNeverInvokesDeferredBitmapProvider() = runBlocking {
        val dispatcher = LokCommandDispatcher()
        val blocking = CountDownLatch(1)
        val release = CountDownLatch(1)
        val allocations = AtomicInteger(0)
        try {
            val blocker = async(Dispatchers.Default) {
                dispatcher.execute(LokCommandPriority.P0_REALTIME) {
                    blocking.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }
            assertTrue(blocking.await(5, TimeUnit.SECONDS))

            val sid = SessionId("s1")
            val key = TileKey(
                viewId = ViewId(0),
                partIndex = 0,
                zoomMilli = 1000,
                tileTwipRect = TwipRect(Twip(5000), Twip(5000), Twip(1000), Twip(1000)),
                pixelSize = 256,
            )
            val queued = async(Dispatchers.Default) {
                runCatching {
                    dispatcher.execute(
                        priority = LokCommandPriority.P2_BACKGROUND,
                        tileTag = LokCommandDispatcher.TileTaskTag(sid, key),
                    ) {
                        allocations.incrementAndGet()
                        "painted"
                    }
                }
            }
            // Wait for the queued task to enter the priority queue, then cancel outside bounds.
            withTimeout(5_000L) { while (dispatcher.pendingCount() == 0) delay(5L) }
            dispatcher.cancelPendingTiles(
                sessionId = sid,
                keepZoomMilli = 1000,
                visibleBounds = listOf(TwipRect(Twip.ZERO, Twip.ZERO, Twip(500), Twip(500))),
            )
            release.countDown()
            blocker.await()
            val result = queued.await()
            assertTrue(result.isFailure)
            assertEquals(0, allocations.get())
        } finally {
            dispatcher.shutdown()
        }
    }

    @Test
    fun externalPathPolicyExcludesAppSecretsDatabasesAndLocalDocuments() {
        val dataDir = tempFolder.newFolder("app_data")
        val filesDir = File(dataDir, "files").apply { mkdirs() }
        val cacheDir = File(dataDir, "cache").apply { mkdirs() }
        val noBackupDir = File(dataDir, "no_backup").apply { mkdirs() }
        val tempDir = File(noBackupDir, "lok_tmp").apply { mkdirs() }
        val profileDir = LokUserProfile.profileDir(filesDir).apply { mkdirs() }

        val allowlist = LokExternalPathPolicy.buildAllowedExtRefPaths(
            dataDir = dataDir,
            filesDir = filesDir,
            cacheDir = cacheDir,
            tempDir = tempDir,
            userProfileDir = profileDir,
        )

        // Required engine paths are allowed.
        assertTrue(LokExternalPathPolicy.isPathAllowed(File(filesDir, "working_sessions/s1/doc.odt"), allowlist))
        assertTrue(LokExternalPathPolicy.isPathAllowed(File(filesDir, "working_sessions/compare_cache/img.png"), allowlist))
        assertTrue(LokExternalPathPolicy.isPathAllowed(File(tempDir, "tmp123.bin"), allowlist))
        assertTrue(LokExternalPathPolicy.isPathAllowed(File(cacheDir, "fontconfig/cache.bin"), allowlist))
        assertTrue(LokExternalPathPolicy.isPathAllowed(File(dataDir, "program/sofficerc"), allowlist))
        assertTrue(LokExternalPathPolicy.isPathAllowed(File(dataDir, "etc/fonts/fonts.conf"), allowlist))
        assertTrue(LokExternalPathPolicy.isPathAllowed(File(dataDir, "user/fonts/Carlito.ttf"), allowlist))
        assertTrue(LokExternalPathPolicy.isPathAllowed(File(profileDir, "user/fonts/Custom.ttf"), allowlist))

        // App root and sensitive private directories are strictly excluded (#46).
        assertFalse(LokExternalPathPolicy.isPathAllowed(dataDir, allowlist))
        assertFalse(LokExternalPathPolicy.isPathAllowed(filesDir, allowlist))
        assertFalse(LokExternalPathPolicy.isPathAllowed(File(dataDir, "databases/libre_project.db"), allowlist))
        assertFalse(LokExternalPathPolicy.isPathAllowed(File(dataDir, "shared_prefs/webdav_credentials.xml"), allowlist))
        assertFalse(LokExternalPathPolicy.isPathAllowed(File(filesDir, "datastore/libre_user_preferences.json"), allowlist))
        assertFalse(LokExternalPathPolicy.isPathAllowed(File(filesDir, "local_documents/secret.odt"), allowlist))
        assertFalse(LokExternalPathPolicy.isPathAllowed(File(filesDir, "templates_vault/t.ott"), allowlist))
        assertFalse(LokExternalPathPolicy.isPathAllowed(File(filesDir, "working_sessions_evil/x.odt"), allowlist))
    }
}
