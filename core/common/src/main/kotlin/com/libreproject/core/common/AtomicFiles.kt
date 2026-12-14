package com.libreproject.core.common

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Durable atomic file utilities ensuring data reaches storage (`FileDescriptor.sync()`) before
 * replacing target paths via same-directory `ATOMIC_MOVE` (falling back to `REPLACE_EXISTING`).
 */
object AtomicFiles {

    /** Atomically moves [source] over [target], falling back to `REPLACE_EXISTING` on filesystems without atomic rename. */
    fun replaceAtomically(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    /**
     * Writes [target] through a sibling temp file, flushes + `fsync`s its [FileOutputStream],
     * and atomically renames it over [target]. Cleans up the temp file on any failure.
     */
    fun writeAtomically(target: File, writer: (FileOutputStream) -> Unit) {
        val parent = target.absoluteFile.parentFile
            ?: throw IOException("No parent directory for ${target.absolutePath}")
        parent.mkdirs()
        val temp = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            FileOutputStream(temp).use { fos ->
                writer(fos)
                fos.flush()
                fos.fd.sync()
            }
            replaceAtomically(temp, target)
        } finally {
            if (temp.exists()) {
                runCatching { temp.delete() }
            }
        }
    }

    /** Copies [source] over [target] atomically with `fsync`. */
    fun copyFileAtomically(source: File, target: File): Long {
        var copied = 0L
        writeAtomically(target) { fos ->
            FileInputStream(source).use { input ->
                copied = input.copyTo(fos)
            }
        }
        return copied
    }

    /** Copies [input] directly to [target] and `fsync`s the descriptor before closing. */
    fun copyStreamWithSync(input: InputStream, target: File): Long {
        target.absoluteFile.parentFile?.mkdirs()
        var copied = 0L
        FileOutputStream(target).use { fos ->
            copied = input.copyTo(fos)
            fos.flush()
            fos.fd.sync()
        }
        return copied
    }
}
