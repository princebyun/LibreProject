package com.libreproject.core.lok

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LokRuntimeAssetUnpackerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun buildFontConfigXml_rewritesHardcodedCacheDirRegistersFontDirsAndAddsMetricKoreanAliases() {
        val raw = """
            <?xml version="1.0"?>
            <fontconfig>
                <dir>/system/fonts</dir>
                <cachedir>/data/data/org.documentfoundation.libreoffice/fontconfig</cachedir>
            </fontconfig>
        """.trimIndent()

        val cacheDir = File("/data/user/0/com.libreproject.app/cache/fontconfig")
        val bundledDir = File("/data/user/0/com.libreproject.app/user/fonts")
        val userDir = File("/data/user/0/com.libreproject.app/files/lo_user_profile/user/fonts")

        val rewritten = LokRuntimeAssetUnpacker.buildFontConfigXml(raw, cacheDir, bundledDir, userDir)

        assertFalse(rewritten.contains("org.documentfoundation.libreoffice"))
        assertTrue(rewritten.contains("<cachedir>${cacheDir.absolutePath}</cachedir>"))
        assertTrue(rewritten.contains("<dir>/system/fonts</dir>"))
        assertTrue(rewritten.contains("<dir>${bundledDir.absolutePath}</dir>"))
        assertTrue(rewritten.contains("<dir>${userDir.absolutePath}</dir>"))
        assertTrue(rewritten.contains("<family>Calibri</family><prefer><family>Carlito</family>"))
        assertTrue(rewritten.contains("<family>맑은 고딕</family><prefer><family>Noto Sans CJK KR</family>"))
    }

    @Test
    fun buildFontConfigXml_isIdempotentWhenReapplied() {
        val raw = "<fontconfig>\n\t<dir>/system/fonts</dir>\n\t<cachedir>/tmp/old</cachedir>\n</fontconfig>"
        val cacheDir = File("/app/cache/fontconfig")
        val bundledDir = File("/app/user/fonts")
        val userDir = File("/app/files/user/fonts")

        val once = LokRuntimeAssetUnpacker.buildFontConfigXml(raw, cacheDir, bundledDir, userDir)
        val twice = LokRuntimeAssetUnpacker.buildFontConfigXml(once, cacheDir, bundledDir, userDir)

        assertEquals(once, twice)
    }

    @Test
    fun toLokFileUrl_percentEncodesSpacesHangulAndUriDelimiters() {
        assertEquals(
            "file:///data/user/0/app/My%20Doc%20%231%2520%3Fv2.docx",
            LokRuntimeAssetUnpacker.toLokFileUrl("/data/user/0/app/My Doc #1%20?v2.docx"),
        )
        assertEquals(
            "file:///data/work/%ED%95%9C%EA%B8%80.odt",
            LokRuntimeAssetUnpacker.toLokFileUrl("/data/work/한글.odt"),
        )
        assertEquals(
            "file:///already/encoded.odt",
            LokRuntimeAssetUnpacker.toLokFileUrl("file:///already/encoded.odt"),
        )
    }

    @Test
    fun unpackDirectoryTree_extractsFilesRewritesFontsConfSkipsWhenCurrentAndUpdatesOnNewStamp() {
        val tree = mapOf(
            "unpack" to arrayOf("program", "etc"),
            "unpack/program" to arrayOf("sofficerc", "udkapi.rdb", "offapi.rdb"),
            "unpack/etc" to arrayOf("fonts"),
            "unpack/etc/fonts" to arrayOf("fonts.conf"),
        )
        var openCount = 0
        val payloads = mutableMapOf(
            "unpack/program/sofficerc" to "[Bootstrap]\nURE_BOOTSTRAP=file:///assets/program/fundamentalrc\n",
            "unpack/program/udkapi.rdb" to "UDK",
            "unpack/program/offapi.rdb" to "OFF",
            "unpack/etc/fonts/fonts.conf" to "<fontconfig><dir>/system/fonts</dir><cachedir>/data/data/org.documentfoundation.libreoffice/fontconfig</cachedir></fontconfig>",
        )

        val targetRoot = tempFolder.newFolder("dataDir")
        val cacheDir = tempFolder.newFolder("fontCache")
        val userFontsDir = tempFolder.newFolder("userFonts")

        val first = LokRuntimeAssetUnpacker.unpackDirectoryTree(
            listAssets = { tree[it] ?: emptyArray() },
            openAsset = { path ->
                openCount++
                ByteArrayInputStream(payloads.getValue(path).toByteArray(Charsets.UTF_8))
            },
            targetRoot = targetRoot,
            fontCacheDir = cacheDir,
            userFontsDir = userFontsDir,
            stampContent = "26.2.7.3-v1",
        )
        assertTrue(first)
        assertEquals(4, openCount)
        assertTrue(File(targetRoot, "program/sofficerc").isFile)
        val unpackedFontsConf = File(targetRoot, "etc/fonts/fonts.conf").readText()
        assertFalse(unpackedFontsConf.contains("org.documentfoundation.libreoffice"))
        assertTrue(unpackedFontsConf.contains(cacheDir.absolutePath))

        // Second call with identical stamp must hit the fast path without opening any assets.
        val second = LokRuntimeAssetUnpacker.unpackDirectoryTree(
            listAssets = { tree[it] ?: emptyArray() },
            openAsset = { path ->
                openCount++
                ByteArrayInputStream(payloads.getValue(path).toByteArray(Charsets.UTF_8))
            },
            targetRoot = targetRoot,
            fontCacheDir = cacheDir,
            userFontsDir = userFontsDir,
            stampContent = "26.2.7.3-v1",
        )
        assertTrue(second)
        assertEquals(4, openCount)

        // New stamp (app/engine upgrade) must refresh unpacked files.
        payloads["unpack/program/udkapi.rdb"] = "UDK-V2"
        val third = LokRuntimeAssetUnpacker.unpackDirectoryTree(
            listAssets = { tree[it] ?: emptyArray() },
            openAsset = { path ->
                openCount++
                ByteArrayInputStream(payloads.getValue(path).toByteArray(Charsets.UTF_8))
            },
            targetRoot = targetRoot,
            fontCacheDir = cacheDir,
            userFontsDir = userFontsDir,
            stampContent = "26.2.7.3-v2",
        )
        assertTrue(third)
        assertEquals(8, openCount)
        assertEquals("UDK-V2", File(targetRoot, "program/udkapi.rdb").readText())
    }

    @Test
    fun unpackDirectoryTree_concurrentCallersUnpackOnce() {
        val tree = mapOf(
            "unpack" to arrayOf("program", "etc"),
            "unpack/program" to arrayOf("sofficerc", "udkapi.rdb", "offapi.rdb"),
            "unpack/etc" to arrayOf("fonts"),
            "unpack/etc/fonts" to arrayOf("fonts.conf"),
        )
        val payloads = mapOf(
            "unpack/program/sofficerc" to "[Bootstrap]",
            "unpack/program/udkapi.rdb" to "UDK".repeat(10_000),
            "unpack/program/offapi.rdb" to "OFF".repeat(10_000),
            "unpack/etc/fonts/fonts.conf" to "<fontconfig><dir>/system/fonts</dir></fontconfig>",
        )
        val opens = AtomicInteger()
        val targetRoot = tempFolder.newFolder("raceData")
        val cacheDir = tempFolder.newFolder("raceCache")
        val userFontsDir = tempFolder.newFolder("raceFonts")
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(6)
        try {
            val results = (1..6).map {
                pool.submit<Boolean> {
                    start.await()
                    LokRuntimeAssetUnpacker.unpackDirectoryTree(
                        listAssets = { tree[it] ?: emptyArray() },
                        openAsset = { path ->
                            opens.incrementAndGet()
                            ByteArrayInputStream(payloads.getValue(path).toByteArray(Charsets.UTF_8))
                        },
                        targetRoot = targetRoot,
                        fontCacheDir = cacheDir,
                        userFontsDir = userFontsDir,
                        stampContent = "race-v1",
                    )
                }
            }
            start.countDown()
            assertTrue(results.all { it.get(10, TimeUnit.SECONDS) })
        } finally {
            pool.shutdownNow()
        }
        // One caller copied the four files; the others waited and took the fast path.
        assertEquals(4, opens.get())
        assertEquals("UDK".repeat(10_000), File(targetRoot, "program/udkapi.rdb").readText())
        assertTrue(targetRoot.walkTopDown().none { it.name.endsWith(".unpack-tmp") })
    }

    @Test
    fun writeAtomically_replacesWholeFileOrKeepsThePreviousOne() {
        val target = tempFolder.newFile("offapi.rdb").apply { writeText("OLD") }

        LokRuntimeAssetUnpacker.writeAtomically(target) { it.write("NEW".toByteArray()) }
        assertEquals("NEW", target.readText())

        val failure = runCatching {
            LokRuntimeAssetUnpacker.writeAtomically(target) {
                it.write("PART".toByteArray())
                throw java.io.IOException("asset stream broke")
            }
        }
        assertTrue(failure.isFailure)
        assertEquals("NEW", target.readText())
        assertFalse(File(target.parentFile, "offapi.rdb.unpack-tmp").exists())
    }
}
