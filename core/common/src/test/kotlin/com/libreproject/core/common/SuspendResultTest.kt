package com.libreproject.core.common

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SuspendResultTest {

    @Test
    fun suspendRunCatching_wrapsSuccessAndOrdinaryFailures() = runTest {
        val ok = suspendRunCatching { 42 }
        assertEquals(Result.success(42), ok)

        val boom = IllegalStateException("io failure")
        val failed = suspendRunCatching<Int> { throw boom }
        assertTrue(failed.isFailure)
        assertSame(boom, failed.exceptionOrNull())
    }

    @Test
    fun suspendRunCatching_rethrowsCancellationExceptionInsteadOfSwallowingIt() = runTest {
        val cancelled = CancellationException("caller cancelled")
        try {
            suspendRunCatching<Unit> { throw cancelled }
            fail("Expected CancellationException to propagate")
        } catch (actual: CancellationException) {
            assertSame(cancelled, actual)
        }
    }
}
