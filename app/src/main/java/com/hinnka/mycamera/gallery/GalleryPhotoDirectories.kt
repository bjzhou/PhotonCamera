package com.hinnka.mycamera.gallery

import android.content.Context
import android.os.Environment
import com.hinnka.mycamera.utils.PLog
import java.io.File
import java.io.IOException

internal object GalleryPhotoDirectories {
    private const val TAG = "GalleryPhotoDirectories"
    private const val PHOTOS_DIR = "photos"

    private fun internalRoot(context: Context): File = File(context.filesDir, PHOTOS_DIR)

    private fun externalRoot(context: Context): File? =
        context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)?.resolve(PHOTOS_DIR)

    fun resolve(context: Context, photoId: String): File {
        val internalDir = internalRoot(context).resolve(photoId)
        // Once an entry uses internal storage, keep resolving it there after external storage returns.
        if (internalDir.isDirectory) return internalDir
        return externalRoot(context)?.resolve(photoId) ?: internalDir
    }

    @Synchronized
    fun create(context: Context, photoId: String): File {
        val internalDir = internalRoot(context).resolve(photoId)
        if (internalDir.isDirectory) return internalDir

        val externalDir = externalRoot(context)?.resolve(photoId)
        if (externalDir != null && createDirectory(externalDir)) return externalDir
        if (createDirectory(internalDir)) {
            PLog.w(TAG, "Using internal gallery storage for $photoId: external directory unavailable ($externalDir)")
            return internalDir
        }
        throw IOException("Cannot create gallery directory: external=$externalDir, internal=$internalDir")
    }

    fun list(context: Context): Sequence<File> =
        sequenceOf(internalRoot(context), externalRoot(context))
            .filterNotNull()
            .flatMap { it.listFiles().orEmpty().asSequence() }
            .filter { it.isDirectory }
            .distinctBy { it.name }

    private fun createDirectory(directory: File): Boolean =
        directory.isDirectory || directory.mkdirs() || directory.isDirectory
}
