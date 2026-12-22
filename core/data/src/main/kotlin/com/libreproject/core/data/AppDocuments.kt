package com.libreproject.core.data

import java.io.File

/**
 * Folder of the documents created inside the app ("바로 만들기", templates). Other apps cannot see it,
 * so the recents list is the only way to reach these files: see [RecentDocumentsStore].
 */
internal fun DocumentOriginConnector.appDocumentsDir(): File =
    File(workingSessionsRootDir().parentFile, "local_documents")

/** The document still has edits that are only in its working copy; the user has to open and save it first. */
class UnsavedEditsPendingException(displayName: String) :
    IllegalStateException("$displayName has edits that were not saved to the file yet")
