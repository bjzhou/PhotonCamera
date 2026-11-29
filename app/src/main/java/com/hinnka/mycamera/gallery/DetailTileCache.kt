package com.hinnka.mycamera.gallery

import android.content.Context
import android.net.Uri
import com.hinnka.mycamera.utils.PLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal data class DetailTileSource(
    val uri: Uri,
    val isHdr: Boolean,
    val fallbackUris: List<Uri> = emptyList(),
    /** Returns null if the cache entry was evicted before the viewer opened it. */
    val retain: () -> Closeable? = { Closeable {} },
)

internal class DetailTileCache(context: Context) {
    private val directory = File(context.cacheDir, "gallery_detail_tiles_v1")

    /** Looks up or builds a JPEG for [key], which identifies an immutable photo revision. */
    suspend fun getOrRender(
        key: String,
        isHdr: Boolean,
        allowRender: Boolean,
        isCurrent: suspend () -> Boolean,
        write: suspend (File) -> Boolean,
    ): DetailTileSource? = withContext(Dispatchers.IO) {
        if (!isCurrent()) return@withContext null
        val file = cacheFile(key, isHdr)
        find(file, isHdr)?.let { return@withContext it }
        if (!allowRender) return@withContext null

        renderMutex.withLock {
            if (!isCurrent()) return@withLock null
            find(file, isHdr) ?: writeAndPublish(file, isHdr, isCurrent, write)
        }
    }

    private fun cacheFile(key: String, isHdr: Boolean): File {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(if (isHdr) 1.toByte() else 0.toByte())
        return File(directory, "${digest.digest(key.toByteArray(Charsets.UTF_8)).toHexString()}.jpg")
    }

    private fun find(file: File, isHdr: Boolean): DetailTileSource? = synchronized(fileLock) {
        if (!file.isFile || file.length() == 0L) return@synchronized null
        file.setLastModified(System.currentTimeMillis())
        tileSource(file, isHdr)
    }

    private fun tileSource(file: File, isHdr: Boolean): DetailTileSource =
        DetailTileSource(Uri.fromFile(file), isHdr, retain = { retain(file) })

    private fun retain(file: File): Closeable? = synchronized(fileLock) {
        if (!file.isFile || file.length() == 0L) return@synchronized null
        readers[file] = (readers[file] ?: 0) + 1
        var released = false
        Closeable {
            synchronized(fileLock) {
                if (!released) {
                    released = true
                    val count = readers.getValue(file)
                    if (count == 1) readers.remove(file) else readers[file] = count - 1
                }
            }
        }
    }

    private suspend fun writeAndPublish(
        file: File,
        isHdr: Boolean,
        isCurrent: suspend () -> Boolean,
        write: suspend (File) -> Boolean,
    ): DetailTileSource? {
        var temp: File? = null
        return try {
            if (!directory.mkdirs() && !directory.isDirectory) {
                throw IOException("Cannot create gallery detail cache directory")
            }
            directory.listFiles { orphan ->
                orphan.name.startsWith(TEMP_PREFIX) && orphan.extension == "tmp"
            }?.forEach { it.delete() }

            currentCoroutineContext().ensureActive()
            val output = File.createTempFile(TEMP_PREFIX, ".tmp", directory)
            temp = output
            if (!write(output)) return null
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) return null
            val coroutineContext = currentCoroutineContext()
            val size = output.length()
            synchronized(fileLock) {
                coroutineContext.ensureActive()
                if (size !in 1L..MAX_BYTES || !makeRoom(size)) {
                    PLog.w(TAG, "Cannot reserve gallery detail cache space for $size bytes")
                    return@synchronized null
                }
                Files.move(output.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)
                PLog.d(TAG, "Published gallery detail cache, bytes=$size hdr=$isHdr")
                tileSource(file, isHdr)
            }
        } catch (error: IOException) {
            PLog.w(TAG, "Failed to write gallery detail cache", error)
            null
        } finally {
            temp?.delete()
        }
    }

    private fun makeRoom(requiredBytes: Long): Boolean {
        val files = directory.listFiles { file -> file.isFile && file.extension == "jpg" } ?: return false
        var currentBytes = files.sumOf(File::length)
        if (currentBytes + requiredBytes <= MAX_BYTES) return true

        val candidates = files.asSequence().filterNot(readers::containsKey).sortedBy(File::lastModified)
        for (file in candidates) {
            val size = file.length()
            if (file.delete()) currentBytes -= size
            if (currentBytes + requiredBytes <= MAX_BYTES) return true
        }
        return false
    }

    private companion object {
        const val TAG = "DetailTileCache"
        const val TEMP_PREFIX = "detail_tiles_"
        const val MAX_BYTES = 256L * 1024 * 1024
        val renderMutex = Mutex()
        val fileLock = Any()
        val readers = mutableMapOf<File, Int>()
    }
}
