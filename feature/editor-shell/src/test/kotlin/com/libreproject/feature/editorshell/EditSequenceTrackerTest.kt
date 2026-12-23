package com.libreproject.feature.editorshell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditSequenceTrackerTest {

    @Test
    fun editsMadeWhileASaveIsInFlightStayDirty() {
        val tracker = EditSequenceTracker().apply { reset(workingCopyAheadOfOrigin = false) }
        tracker.recordEdit()
        val snapshot = tracker.snapshot()

        tracker.recordEdit() // typed while the origin write was running
        tracker.markOriginSaved(snapshot)

        assertTrue(tracker.hasUnsavedOriginChanges)
        assertTrue(tracker.hasUncheckpointedEdits)
    }

    @Test
    fun saveWithoutConcurrentEditsCleansEverything() {
        val tracker = EditSequenceTracker().apply { reset(workingCopyAheadOfOrigin = false) }
        tracker.recordEdit()
        tracker.recordEdit()

        tracker.markOriginSaved(tracker.snapshot())

        assertFalse(tracker.hasUnsavedOriginChanges)
        assertFalse(tracker.hasUncheckpointedEdits)
    }

    @Test
    fun checkpointOnlyCleansWorkingCopyNotOrigin() {
        val tracker = EditSequenceTracker().apply { reset(workingCopyAheadOfOrigin = false) }
        tracker.recordEdit()

        tracker.markCheckpointed(tracker.snapshot())

        assertFalse(tracker.hasUncheckpointedEdits)
        assertTrue(tracker.hasUnsavedOriginChanges)
    }

    @Test
    fun staleSnapshotNeverRollsAcknowledgementBack() {
        val tracker = EditSequenceTracker().apply { reset(workingCopyAheadOfOrigin = false) }
        tracker.recordEdit()
        val older = tracker.snapshot()
        tracker.recordEdit()
        tracker.markOriginSaved(tracker.snapshot())

        tracker.markCheckpointed(older) // a slower, older checkpoint completing late

        assertFalse(tracker.hasUncheckpointedEdits)
        assertFalse(tracker.hasUnsavedOriginChanges)
    }

    @Test
    fun withdrawnEditLeavesNoTraceButTheEditsAroundIt() {
        val tracker = EditSequenceTracker().apply { reset(workingCopyAheadOfOrigin = false) }
        val alone = tracker.recordEdit()
        tracker.markCheckpointed(alone)
        tracker.withdrawEdit(alone)
        assertFalse(tracker.hasUnsavedOriginChanges)
        assertFalse(tracker.hasUncheckpointedEdits)

        tracker.recordEdit()
        assertTrue("the next edit is a new one", tracker.hasUncheckpointedEdits)

        val overtaken = tracker.recordEdit()
        tracker.recordEdit()
        tracker.markOriginSaved(overtaken)
        tracker.withdrawEdit(overtaken)
        assertTrue("typed meanwhile", tracker.hasUncheckpointedEdits)
    }

    @Test
    fun recoveredSessionStartsAheadOfOriginButCheckpointed() {
        val tracker = EditSequenceTracker().apply { reset(workingCopyAheadOfOrigin = true) }

        assertTrue(tracker.hasUnsavedOriginChanges)
        assertFalse(tracker.hasUncheckpointedEdits)

        tracker.markOriginSaved(tracker.snapshot())
        assertFalse(tracker.hasUnsavedOriginChanges)
    }
}
