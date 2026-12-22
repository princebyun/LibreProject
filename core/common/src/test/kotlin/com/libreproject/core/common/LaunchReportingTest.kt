package com.libreproject.core.common

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchReportingTest {

    @Test
    fun aFailureIsReported_andLeavesTheScopeUsable() = runTest {
        val seen = mutableListOf<String>()
        // A plain Job, unlike a ViewModel's supervisor: one uncaught failure would end it.
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        scope.launchReporting(onFailure = { seen += it.message!! }, onFinally = { seen += "finally" }) { error("disk full") }
        assertEquals(listOf("disk full", "finally"), seen)
        scope.launch { seen += "still alive" }
        assertEquals("still alive", seen.last())
    }

    @Test
    fun aCancellationIsNotAFailure() = runTest {
        val seen = mutableListOf<String>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val job = scope.launchReporting(onFailure = { seen += "failure" }, onFinally = { seen += "finally" }) { awaitCancellation() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(listOf("finally"), seen)
    }
}
