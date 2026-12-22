package com.libreproject.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DocumentWindowRegistryTest {

    private val uri = "content://provider/document/report.odt"

    @Test
    fun secondWindowForSameDocumentIsRedirectedToTheLiveOne() {
        val registry = DocumentWindowRegistry()

        assertNull(registry.claim(uri, taskId = 11) { true })
        assertEquals(11, registry.claim(uri, taskId = 22) { true })
    }

    @Test
    fun sameTaskReclaimingAfterRecreationIsAllowed() {
        val registry = DocumentWindowRegistry()
        registry.claim(uri, taskId = 11) { true }

        assertNull(registry.claim(uri, taskId = 11) { true })
    }

    @Test
    fun staleClaimOfAGoneTaskIsReplaced() {
        val registry = DocumentWindowRegistry()
        registry.claim(uri, taskId = 11) { true }

        assertNull(registry.claim(uri, taskId = 22) { id -> id != 11 })
        assertEquals(22, registry.claim(uri, taskId = 33) { true })
    }

    @Test
    fun releaseOnlyDropsTheOwnersClaim() {
        val registry = DocumentWindowRegistry()
        registry.claim(uri, taskId = 11) { true }

        registry.release(uri, taskId = 99) // not the owner: ignored
        assertEquals(11, registry.claim(uri, taskId = 22) { true })

        registry.release(uri, taskId = 11)
        assertNull(registry.claim(uri, taskId = 22) { true })
    }

    @Test
    fun ownerIsTheLiveWindowShowingTheDocument() {
        val registry = DocumentWindowRegistry()
        assertNull(registry.ownerOf(uri) { true })

        registry.claim(uri, taskId = 11) { true }
        assertEquals(11, registry.ownerOf(uri) { true })
        assertNull("A closed window owns nothing", registry.ownerOf(uri) { false })

        // Save As: the window moves on to another file and frees the first one.
        registry.release(uri, taskId = 11)
        assertNull(registry.ownerOf(uri) { true })
    }

    @Test
    fun differentDocumentsAreIndependent() {
        val registry = DocumentWindowRegistry()
        registry.claim(uri, taskId = 11) { true }

        assertNull(registry.claim("content://provider/document/other.ods", taskId = 22) { true })
    }
}
