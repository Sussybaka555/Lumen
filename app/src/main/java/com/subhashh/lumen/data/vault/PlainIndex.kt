package com.subhashh.lumen.data.vault

import android.net.Uri
import com.subhashh.lumen.data.MediaItem
import java.io.File

/** Disposable UI cache. Restore destinations always come from the vault's own origin notes. */
internal class PlainIndex(private val directory: File, private val root: File = VaultPlain.dir()) {
    private val file = File(directory, "plain_index.tsv")

    fun read(): List<MediaItem>? = runCatching {
        file.bufferedReader().use { input ->
            val count = requireNotNull(input.readLine()).toInt()
            buildList {
                val buckets = HashMap<String, Long>()
                repeat(count) {
                    val fields = requireNotNull(input.readLine()).split('\t')
                    require(fields.size == 11)
                    val path = Uri.decode(fields[0])
                    val name = Uri.decode(fields[1])
                    val folder = Uri.decode(fields[2])
                    require(path == folder + name && !path.startsWith('/') && ".." !in path.split('/'))
                    val source = File(root, path)
                    add(MediaItem(
                        id = VaultPlain.plainId(source), uri = Uri.fromFile(source),
                        name = name, relativePath = folder, size = fields[3].toLong(),
                        modified = fields[4].toLong(), mimeType = fields[5],
                        isVideo = fields[5].startsWith("video/"), width = fields[6].toInt(),
                        height = fields[7].toInt(), takenAt = fields[8].toLong(),
                        durationMs = fields[10].toLong(), isFavorite = false,
                        bucketId = buckets.getOrPut(folder) { VaultFolders.bucketId(folder) },
                        bucketName = VaultFolders.name(folder),
                    ))
                }
                require(input.readLine() == null)
            }
        }
    }.getOrNull()

    fun write(items: List<MediaItem>, origins: Map<String, String>) {
        runCatching {
            val temp = File.createTempFile("plain_index", ".tmp", directory)
            try {
                temp.bufferedWriter().use { out ->
                    out.appendLine(items.size.toString())
                    for (item in items) {
                        val path = item.relativePath + item.name
                        out.appendLine(listOf(
                            Uri.encode(path), Uri.encode(item.name), Uri.encode(item.relativePath),
                            item.size, item.modified, item.mimeType, item.width, item.height,
                            item.takenAt, Uri.encode(origins[path].orEmpty()), item.durationMs,
                        ).joinToString("\t"))
                    }
                }
                check(temp.renameTo(file))
            } finally {
                temp.delete()
            }
        }.onFailure { android.util.Log.w("PlainIndex", "Cache update failed", it) }
    }
}
