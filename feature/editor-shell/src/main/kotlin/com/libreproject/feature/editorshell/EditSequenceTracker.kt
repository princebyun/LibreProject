package com.libreproject.feature.editorshell

/**
 * Monotonic edit bookkeeping for one editing session.
 *
 * Every edit bumps [editSequence]. A checkpoint or origin save captures the sequence *before* its
 * I/O starts and, on success, only acknowledges edits up to that snapshot. Edits made while the
 * write was in flight therefore stay dirty instead of being cleared by a boolean reset.
 *
 * Origin-dirtiness is tracked here rather than taken from LibreOfficeKit's `.uno:ModifiedStatus`,
 * because LOK reports "unmodified" after every working-copy checkpoint even though the origin
 * file has not been written yet.
 */
internal class EditSequenceTracker {
    private var editSequence = 0L
    private var checkpointedSequence = 0L
    private var originSavedSequence = 0L

    /**
     * Starts tracking a freshly opened session. [workingCopyAheadOfOrigin] is `true` for a session
     * recovered from a crash, whose working copy holds edits the origin does not have.
     */
    @Synchronized
    fun reset(workingCopyAheadOfOrigin: Boolean) {
        editSequence = if (workingCopyAheadOfOrigin) 1L else 0L
        checkpointedSequence = editSequence
        originSavedSequence = 0L
    }

    @Synchronized
    fun recordEdit(): Long = ++editSequence

    /** Sequence to capture right before a checkpoint/save starts. */
    @Synchronized
    fun snapshot(): Long = editSequence

    @Synchronized
    fun markCheckpointed(snapshot: Long) {
        checkpointedSequence = maxOf(checkpointedSequence, snapshot)
    }

    /** Writing the origin also writes the working copy, so it acknowledges both. */
    @Synchronized
    fun markOriginSaved(snapshot: Long) {
        originSavedSequence = maxOf(originSavedSequence, snapshot)
        checkpointedSequence = maxOf(checkpointedSequence, snapshot)
    }

    val hasUncheckpointedEdits: Boolean
        @Synchronized get() = editSequence > checkpointedSequence

    val hasUnsavedOriginChanges: Boolean
        @Synchronized get() = editSequence > originSavedSequence
}
