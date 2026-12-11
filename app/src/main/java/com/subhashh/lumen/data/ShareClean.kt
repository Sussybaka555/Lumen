package com.subhashh.lumen.data

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.util.UUID

/**
 * Sharing without the secrets a photo carries: where it was taken, which phone took it, its
 * serial numbers and when.
 *
 * A copy is written into the app's own cache, cleaned, and handed to the app the user picks.
 * The original file is never touched, and yesterday's copies are thrown away on the next share
 * (or whenever Android clears the cache).
 */
object ShareClean {

    /** Cache folder the cleaned copies live in; it is also a FileProvider path in file_paths.xml. */
    private const val Folder = "shared_clean"

    /**
     * Tags that stay: they describe how the picture looks, not who took it where. Orientation
     * matters most — without it a portrait photo shows up sideways.
     */
    private val Keep = setOf(
        ExifInterface.TAG_ORIENTATION,
        ExifInterface.TAG_IMAGE_WIDTH,
        ExifInterface.TAG_IMAGE_LENGTH,
    )

    /** ExifInterface's tag names, read once from its TAG_ constants (as AllMetadata does). */
    private val ExifTags: List<String> by lazy {
        ExifInterface::class.java.fields
            .filter { it.name.startsWith("TAG_") && it.type == String::class.java }
            .mapNotNull { runCatching { it.get(null) as String }.getOrNull() }
            .filterNot { it in Keep }
            .distinct()
    }

    /**
     * A cleaned copy of [item] for sharing, or null when one can't be made (a video, a file that
     * can't be read or rewritten). Callers fall back to the original in that case.
     */
    fun cleanCopy(context: Context, item: MediaItem): Uri? {
        if (item.isVideo) return null
        val folder = File(context.cacheDir, Folder)
        // Yesterday's copies are of no use to anyone, and nothing else deletes them.
        folder.listFiles()?.forEach { it.delete() }
        if (!folder.exists() && !folder.mkdirs()) return null
        val target = File(folder, "${UUID.randomUUID()}.${extensionOf(item.mimeType)}")
        val copied = runCatching {
            context.contentResolver.openInputStream(item.uri)?.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            } ?: error("no stream")
        }.isSuccess
        if (!copied) {
            target.delete()
            return null
        }
        if (runCatching { strip(target) }.isFailure) {
            target.delete()
            return null
        }
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.files", target)
        }.getOrNull()
    }

    /** Drops every tag but [Keep]; a tag the writer refuses to drop is ignored, not fatal. */
    private fun strip(file: File) {
        val exif = ExifInterface(file.absolutePath)
        for (tag in ExifTags) runCatching { exif.setAttribute(tag, null) }
        exif.saveAttributes()
    }

    // A mislabelled name makes some apps refuse the file, so follow the type we were given.
    private fun extensionOf(mimeType: String): String = when (mimeType.lowercase()) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/heic", "image/heif" -> "heic"
        "image/avif" -> "avif"
        "image/bmp" -> "bmp"
        else -> "jpg"
    }
}
