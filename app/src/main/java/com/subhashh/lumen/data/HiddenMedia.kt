package com.subhashh.lumen.data

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

/**
 * Old-style hidden files: Android's own convention of a dot before the name, or a folder holding a
 * `.nomedia` file. Lumen no longer lists whole dot-folders — `.thumbnails`, `.cache` and the
 * system's `.trashed` folders are not anyone's private photos — but these helpers are what
 * unhiding an old hidden file needs, and what telling a hidden file apart from a normal one needs.
 * Reading them needs All files access.
 */
object HiddenMedia {

    private val Types = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
        "gif" to "image/gif", "heic" to "image/heic", "heif" to "image/heif", "avif" to "image/avif", "jxl" to "image/jxl",
        "mp4" to "video/mp4", "mkv" to "video/x-matroska", "webm" to "video/webm",
        "3gp" to "video/3gpp", "mov" to "video/quicktime",
        "dng" to "image/x-adobe-dng", "cr2" to "image/x-canon-cr2", "cr3" to "image/x-canon-cr3",
        "nef" to "image/x-nikon-nef", "arw" to "image/x-sony-arw", "raf" to "image/x-fuji-raf",
        "orf" to "image/x-olympus-orf", "rw2" to "image/x-panasonic-rw2", "pef" to "image/x-pentax-pef",
        "srw" to "image/x-samsung-srw",
    )

    fun available() = Environment.isExternalStorageManager()

    /**
     * Android's own dot-names, not something the user hid: ".trashed-<expiry>-name" is a file in
     * the system's Recently Deleted (any app's trash), ".pending-<expiry>-name" one still being
     * written. Hiding or encrypting them would pull them out of the trash.
     */
    fun isSystemFile(name: String) = name.startsWith(".trashed-") || name.startsWith(".pending-")

    /**
     * [items] with display dimensions (EXIF rotation applied, as MediaStore reports them) and,
     * for videos, durations. The open/close zoom needs the true shape: camera photos are often
     * stored sideways with a rotate tag. A separate pass, so the old hidden files can be listed
     * before their sizes are read.
     */
    suspend fun withSizes(items: List<MediaItem>, cache: File? = null): List<MediaItem> = withContext(Dispatchers.IO) {
        fun key(item: MediaItem) = "${Uri.encode(item.uri.path)}:${item.size}:${item.takenAt}"
        val previous = runCatching {
            cache?.readLines()?.associate { it.substringBefore('\t') to it.split('\t') }
        }.getOrNull().orEmpty()
        val sized = items.map { item ->
            ensureActive()
            previous[key(item)]?.let { fields ->
                val w = fields.getOrNull(1)?.toIntOrNull()
                val h = fields.getOrNull(2)?.toIntOrNull()
                val duration = fields.getOrNull(3)?.toLongOrNull()
                if (w != null && h != null && duration != null && w > 0 && h > 0) {
                    return@map item.copy(width = w, height = h, durationMs = duration)
                }
            }
            if (item.width > 0) return@map item
            val path = item.uri.path ?: return@map item
            runCatching { if (item.isVideo) videoInfo(item, path) else photoInfo(item, path) }.getOrDefault(item)
        }
        ensureActive()
        if (cache != null) runCatching {
            val temp = File.createTempFile("sizes", ".tmp", cache.parentFile)
            try {
                temp.bufferedWriter().use { out ->
                    for (item in sized) if (item.width > 0 && item.height > 0) {
                        out.write("${key(item)}\t${item.width}\t${item.height}\t${item.durationMs}\n")
                    }
                }
                temp.renameTo(cache)
            } finally {
                temp.delete()
            }
        }
        sized
    }

    private fun photoInfo(item: MediaItem, path: String): MediaItem {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val w = bounds.outWidth.coerceAtLeast(0)
        val h = bounds.outHeight.coerceAtLeast(0)
        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        // 90° and 270°, plain or mirrored.
        val sideways = orientation in setOf(
            ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_TRANSVERSE,
        )
        return item.copy(width = if (sideways) h else w, height = if (sideways) w else h)
    }

    private fun videoInfo(item: MediaItem, path: String): MediaItem {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            fun int(key: Int) = retriever.extractMetadata(key)?.toIntOrNull() ?: 0
            val w = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val h = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val sideways = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 == 90
            item.copy(
                width = if (sideways) h else w,
                height = if (sideways) w else h,
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
            )
        } finally {
            retriever.release()
        }
    }

    /** True when the whole folder is hidden (.nomedia or a dot-name here or above), not just some files in it. */
    fun isHiddenFolder(folder: File): Boolean {
        val root = Environment.getExternalStorageDirectory()
        return generateSequence(folder) { it.parentFile }
            .takeWhile { it != root }
            .any { it.name.startsWith('.') || File(it, NoMedia).exists() }
    }

    /** True for the old hidden files, which carry a file Uri rather than a MediaStore one. */
    fun isHidden(item: MediaItem) = item.uri.scheme == "file"

    fun file(item: MediaItem): File? = item.uri.path?.let(::File)

    /** What unhiding an item will actually do, so the UI can say so before doing it. */
    sealed interface Unhide {
        /** The file's own name is hidden: rename it back. */
        data class File(val file: java.io.File) : Unhide

        /** A `.nomedia` marker hides it, along with everything else in that folder. */
        data class Folder(val folder: java.io.File) : Unhide

        /** It lives in a dot-folder; Lumen won't rename folders other apps may depend on. */
        data class DotFolder(val folder: java.io.File) : Unhide
    }

    fun unhidePlan(item: MediaItem): Unhide? {
        val file = file(item) ?: return null
        if (file.name.startsWith('.')) return Unhide.File(file)
        var dir = file.parentFile
        val root = Environment.getExternalStorageDirectory()
        while (dir != null && dir != root) {
            if (File(dir, NoMedia).exists()) return Unhide.Folder(dir)
            if (dir.name.startsWith('.')) return Unhide.DotFolder(dir)
            dir = dir.parentFile
        }
        return null
    }

    /** Carries out [plans]; returns how many succeeded. */
    suspend fun unhide(context: Context, plans: Collection<Unhide>): Int = withContext(Dispatchers.IO) {
        var done = 0
        for (plan in plans) {
            when (plan) {
                is Unhide.File -> {
                    val target = File(plan.file.parentFile, plan.file.name.trimStart('.'))
                    if (!target.exists() && (plan.file.renameTo(target) || ShizukuShell.move(plan.file, target))) {
                        scan(context, listOf(target))
                        done++
                    }
                }
                is Unhide.Folder -> {
                    if (File(plan.folder, NoMedia).delete()) {
                        scan(context, plan.folder.listFiles()?.filter { it.isFile }.orEmpty())
                        done++
                    }
                }
                is Unhide.DotFolder -> Unit
            }
        }
        done
    }

    /** Permanent: hidden files have no system trash to go to. */
    suspend fun delete(items: List<MediaItem>): Int = withContext(Dispatchers.IO) {
        items.count { item ->
            val f = file(item) ?: return@count false
            f.delete() || ShizukuShell.delete(listOf(f))
        }
    }

    /** Type for a hidden file's extension, or null when it isn't a photo or video. */
    fun typeOf(file: File): String? = Types[file.extension.lowercase()]

    /** The item for a hidden [file]; [modified] in millis, sizes 0 when not read yet. */
    fun item(file: File, type: String, modified: Long, width: Int = 0, height: Int = 0, durationMs: Long = 0): MediaItem {
        val root = Environment.getExternalStorageDirectory()
        val folder = file.parentFile ?: root
        return MediaItem(
            // Negative, so it can never collide with a MediaStore id.
            id = -(file.absolutePath.hashCode().toLong() and 0x7fffffffL) - 1,
            uri = Uri.fromFile(file),
            mimeType = type,
            isVideo = type.startsWith("video/"),
            takenAt = modified,
            durationMs = durationMs,
            isFavorite = false,
            relativePath = folder.relativeTo(root).path.let { if (it.isEmpty()) "" else "$it/" },
            bucketId = folder.absolutePath.hashCode().toLong(),
            bucketName = folder.name,
            width = width,
            height = height,
            modified = modified / 1000,
            name = file.name,
        )
    }

    private suspend fun scan(context: Context, files: List<File>) {
        if (files.isEmpty()) return
        suspendCancellableCoroutine { cont ->
            var remaining = files.size
            MediaScannerConnection.scanFile(context, files.map { it.absolutePath }.toTypedArray(), null) { _, _ ->
                if (--remaining == 0 && cont.isActive) cont.resume(Unit)
            }
        }
    }

    private const val NoMedia = ".nomedia"
}
