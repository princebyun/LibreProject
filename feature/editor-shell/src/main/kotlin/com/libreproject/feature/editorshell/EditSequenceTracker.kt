package com.libreproject.feature.editorshell

/**
 * Monotonic edit bookkeeping for one editing session.
 *
 * Every edit bumps [editSequence]. A checkpoint or origin save captures the sequence *before* its
 * I/O starts and, on success, only acknowledges edits up to that snapshot. Edits made while the
 * write was in flight therefore stay dirty instead of being cleared by a boolean reset.
 *
 * Origin-dirtiness is tracked here rather than taken from LibreOfficeKit's `.uno:ModifiedStatus`:
 * the engine reports the first change only and knows nothing of the origin. No save here ends its
 * "modified" state, so it stays silent about every later change, see [EditorPersistence].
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

    /** Takes back the edit [recordEdit] returned as [edit], unless there was another one since. */
    @Synchronized
    fun withdrawEdit(edit: Long) {
        if (editSequence != edit) return
        editSequence--
        checkpointedSequence = minOf(checkpointedSequence, editSequence)
    }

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
