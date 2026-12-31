package com.hinnka.mycamera.gallery

import java.util.Locale

enum class SystemGalleryViewMode {
    PHOTOS,
    ALBUMS,
}

enum class SystemMediaKind {
    VIDEO,
    RAW,
    HEIC,
    JPEG,
    PNG,
    WEBP,
    GIF,
}

sealed interface SystemGalleryFilter {
    val key: String

    data object All : SystemGalleryFilter {
        override val key: String = "all"
    }

    data object Camera : SystemGalleryFilter {
        override val key: String = "camera"
    }

    data object Screenshots : SystemGalleryFilter {
        override val key: String = "screenshots"
    }

    data class Album(
        val bucketKey: String,
        val displayName: String,
    ) : SystemGalleryFilter {
        override val key: String = "album:$bucketKey"
    }

    data class MediaKind(
        val kind: SystemMediaKind,
    ) : SystemGalleryFilter {
        override val key: String = "kind:${kind.name}"
    }
}

data class SystemAlbumItem(
    val filter: SystemGalleryFilter,
    val count: Int,
    val coverPhoto: MediaData,
)

data class SystemMediaTypeItem(
    val kind: SystemMediaKind,
    val count: Int,
    val coverPhoto: MediaData,
)

data class SystemGalleryCatalog(
    val commonAlbums: List<SystemAlbumItem> = emptyList(),
    val otherAlbums: List<SystemAlbumItem> = emptyList(),
    val mediaTypes: List<SystemMediaTypeItem> = emptyList(),
) {
    val isEmpty: Boolean
        get() = commonAlbums.isEmpty() && otherAlbums.isEmpty() && mediaTypes.isEmpty()
}

object SystemGalleryClassifier {

    private class MutableBucket(
        val bucketKey: String,
        val displayName: String,
        val coverPhoto: MediaData,
        var count: Int = 1,
    )

    fun resolveMediaKind(media: MediaData): SystemMediaKind? {
        if (media.isVideo) return SystemMediaKind.VIDEO
        if (GalleryRawSource.isImportable(media.displayName, media.mimeType)) {
            return SystemMediaKind.RAW
        }

        val mime = media.mimeType?.lowercase(Locale.ROOT)?.trim()
        when (mime) {
            "image/heic", "image/heif", "image/heic-sequence", "image/heif-sequence" -> return SystemMediaKind.HEIC
            "image/jpeg", "image/jpg" -> return SystemMediaKind.JPEG
            "image/png" -> return SystemMediaKind.PNG
            "image/webp" -> return SystemMediaKind.WEBP
            "image/gif" -> return SystemMediaKind.GIF
        }

        val ext = media.displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "heic", "heif" -> SystemMediaKind.HEIC
            "jpg", "jpeg" -> SystemMediaKind.JPEG
            "png" -> SystemMediaKind.PNG
            "webp" -> SystemMediaKind.WEBP
            "gif" -> SystemMediaKind.GIF
            else -> null
        }
    }

    fun isCameraMedia(media: MediaData): Boolean {
        val path = normalizedRelativePath(media.relativePath)
        if (path == "dcim/camera" || path.startsWith("dcim/camera/")) {
            return true
        }
        val bucket = media.bucketDisplayName?.trim()
        return bucket.equals("Camera", ignoreCase = true) &&
            (path.isEmpty() || path.startsWith("dcim/"))
    }

    fun isScreenshotMedia(media: MediaData): Boolean {
        val path = normalizedRelativePath(media.relativePath)
        if (path == "pictures/screenshots" ||
            path.startsWith("pictures/screenshots/") ||
            path == "dcim/screenshots" ||
            path.startsWith("dcim/screenshots/") ||
            path.endsWith("/screenshots")
        ) {
            return true
        }
        val bucket = media.bucketDisplayName?.trim()
        return bucket.equals("Screenshots", ignoreCase = true)
    }

    fun matches(media: MediaData, filter: SystemGalleryFilter): Boolean {
        return when (filter) {
            SystemGalleryFilter.All -> true
            SystemGalleryFilter.Camera -> isCameraMedia(media)
            SystemGalleryFilter.Screenshots -> isScreenshotMedia(media)
            is SystemGalleryFilter.Album -> resolveBucketKey(media) == filter.bucketKey
            is SystemGalleryFilter.MediaKind -> resolveMediaKind(media) == filter.kind
        }
    }

    fun buildCatalog(systemPhotos: List<MediaData>): SystemGalleryCatalog {
        if (systemPhotos.isEmpty()) return SystemGalleryCatalog()

        var cameraCount = 0
        var cameraCover: MediaData? = null
        var screenshotCount = 0
        var screenshotCover: MediaData? = null

        val kindCounts = LinkedHashMap<SystemMediaKind, Pair<Int, MediaData>>()
        val otherBuckets = LinkedHashMap<String, MutableBucket>()

        for (media in systemPhotos) {
            val isCamera = isCameraMedia(media)
            if (isCamera) {
                cameraCount++
                if (cameraCover == null) cameraCover = media
            }

            val isScreenshot = isScreenshotMedia(media)
            if (isScreenshot) {
                screenshotCount++
                if (screenshotCover == null) screenshotCover = media
            }

            resolveMediaKind(media)?.let { kind ->
                val existing = kindCounts[kind]
                if (existing == null) {
                    kindCounts[kind] = 1 to media
                } else {
                    kindCounts[kind] = (existing.first + 1) to existing.second
                }
            }

            if (!isCamera && !isScreenshot) {
                val bucketKey = resolveBucketKey(media)
                if (bucketKey != null) {
                    val existing = otherBuckets[bucketKey]
                    if (existing == null) {
                        otherBuckets[bucketKey] = MutableBucket(
                            bucketKey = bucketKey,
                            displayName = resolveBucketDisplayName(media),
                            coverPhoto = media,
                        )
                    } else {
                        existing.count++
                    }
                }
            }
        }

        val commonAlbums = buildList {
            add(
                SystemAlbumItem(
                    filter = SystemGalleryFilter.All,
                    count = systemPhotos.size,
                    coverPhoto = systemPhotos.first(),
                )
            )
            if (cameraCount > 0 && cameraCover != null) {
                add(
                    SystemAlbumItem(
                        filter = SystemGalleryFilter.Camera,
                        count = cameraCount,
                        coverPhoto = cameraCover,
                    )
                )
            }
            kindCounts[SystemMediaKind.VIDEO]?.let { (count, cover) ->
                add(
                    SystemAlbumItem(
                        filter = SystemGalleryFilter.MediaKind(SystemMediaKind.VIDEO),
                        count = count,
                        coverPhoto = cover,
                    )
                )
            }
            kindCounts[SystemMediaKind.RAW]?.let { (count, cover) ->
                add(
                    SystemAlbumItem(
                        filter = SystemGalleryFilter.MediaKind(SystemMediaKind.RAW),
                        count = count,
                        coverPhoto = cover,
                    )
                )
            }
            if (screenshotCount > 0 && screenshotCover != null) {
                add(
                    SystemAlbumItem(
                        filter = SystemGalleryFilter.Screenshots,
                        count = screenshotCount,
                        coverPhoto = screenshotCover,
                    )
                )
            }
        }

        val otherAlbums = otherBuckets.values
            .sortedWith(
                compareByDescending<MutableBucket> {
                    it.displayName.equals("PhotonCamera", ignoreCase = true)
                }
                    .thenByDescending { it.coverPhoto.dateAdded }
                    .thenByDescending { it.count }
                    .thenBy { it.displayName.lowercase(Locale.ROOT) }
            )
            .map { bucket ->
                SystemAlbumItem(
                    filter = SystemGalleryFilter.Album(
                        bucketKey = bucket.bucketKey,
                        displayName = bucket.displayName,
                    ),
                    count = bucket.count,
                    coverPhoto = bucket.coverPhoto,
                )
            }

        val mediaTypes = SystemMediaKind.entries.mapNotNull { kind ->
            kindCounts[kind]?.let { (count, cover) ->
                SystemMediaTypeItem(
                    kind = kind,
                    count = count,
                    coverPhoto = cover,
                )
            }
        }

        return SystemGalleryCatalog(
            commonAlbums = commonAlbums,
            otherAlbums = otherAlbums,
            mediaTypes = mediaTypes,
        )
    }

    private fun normalizedRelativePath(relativePath: String?): String {
        return relativePath
            ?.replace('\\', '/')
            ?.trim('/')
            ?.lowercase(Locale.ROOT)
            .orEmpty()
    }

    private fun resolveBucketKey(media: MediaData): String? {
        media.bucketId?.trim()?.takeIf { it.isNotEmpty() }?.let { return "id:$it" }
        val path = normalizedRelativePath(media.relativePath)
        if (path.isNotEmpty()) return "path:$path"
        val name = media.bucketDisplayName?.trim()?.lowercase(Locale.ROOT)
        return name?.takeIf { it.isNotEmpty() }?.let { "name:$it" }
    }

    private fun resolveBucketDisplayName(media: MediaData): String {
        media.bucketDisplayName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val path = media.relativePath?.replace('\\', '/')?.trim('/')
        val leaf = path?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
        return leaf ?: "DCIM"
    }
}
