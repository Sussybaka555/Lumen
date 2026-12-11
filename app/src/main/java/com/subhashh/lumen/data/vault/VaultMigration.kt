package com.subhashh.lumen.data.vault

import android.content.Context
import com.subhashh.lumen.data.HiddenMedia
import com.subhashh.lumen.data.MediaItem
import java.io.File

/**
 * Moving photos into the private vault: hiding a visible photo (a straight move out of MediaStore),
 * turning Encrypt Hidden on or off, and carrying a photo's kept original along, so Revert survives
 * the move.
 */
object VaultMigration {

    data class Result(val moved: Int, val failed: Int)

    /** Where a move is: files and bytes done of the total, and the file being worked on now. */
    data class Progress(val done: Int, val total: Int, val bytesDone: Long, val bytesTotal: Long, val current: String)

    /**
     * Encrypts the plain half of the vault, which must be open. Each file is verified before its
     * plain copy is deleted, so a failure leaves that photo where it was.
     */
    suspend fun encryptAll(context: Context, progress: (Progress) -> Unit): Result {
        val items = VaultPlain.list()
        val sizes = items.map { it.size }
        val bytesTotal = sizes.sum()
        val before = LongArray(sizes.size + 1)
        for (i in sizes.indices) before[i + 1] = before[i] + sizes[i]
        val moved = VaultFolders.plainToEncrypted(context) { done, _, name ->
            progress(Progress(done, items.size, before[done.coerceIn(0, sizes.size)], bytesTotal, name))
        }
        progress(Progress(items.size, items.size, bytesTotal, bytesTotal, ""))
        return Result(moved, items.size - moved)
    }

    /** Brings the whole encrypted vault back out, still hidden: still out of every gallery. */
    suspend fun decryptAll(context: Context, progress: (Progress) -> Unit): Result {
        val items = Vault.list()
        val sizes = items.map { it.size }
        val bytesTotal = sizes.sum()
        val before = LongArray(sizes.size + 1)
        for (i in sizes.indices) before[i + 1] = before[i] + sizes[i]
        val moved = VaultFolders.encryptedToPlain(context) { done, _, name ->
            progress(Progress(done, items.size, before[done.coerceIn(0, sizes.size)], bytesTotal, name))
        }
        progress(Progress(items.size, items.size, bytesTotal, bytesTotal, ""))
        return Result(moved, items.size - moved)
    }

    /**
     * Hides visible photos straight into the vault (Encrypt Hidden on), into [folder] ("Trip 2024/";
     * "" is the vault's root). Returns how many went in.
     */
    suspend fun hideIntoVault(
        context: Context,
        items: List<MediaItem>,
        folder: String = "",
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        path: (MediaItem) -> String?,
    ): Int {
        var moved = 0
        items.forEachIndexed { index, item ->
            val file = path(item)?.let { File(it) }
            val vaultFile = if (file != null) Vault.add(context, file, Vault.Details.of(item, file, visible = true, folder = folder)) else null
            if (vaultFile != null) {
                carryOriginal(context, item.id, item, vaultFile)
                moved++
            }
            onProgress(index + 1, items.size)
        }
        return moved
    }

    /**
     * The photo's kept original (Revert's, see EditOriginals), found by [id] or by the photo's
     * place, goes into the vault with it, encrypted beside [vaultFile]; only once that worked is the
     * plain copy deleted. If it can't be encrypted, it stays where it was: Revert is never lost.
     */
    internal suspend fun carryOriginal(context: Context, id: Long?, item: MediaItem, vaultFile: java.io.File) {
        // By id (a visible photo), else by place, only if it's the same file (size and modified time).
        val (found, packed) = com.subhashh.lumen.data.edit.EditOriginals.pack(
            context, id, item.relativePath, item.name, size = item.size, modified = item.modified,
        ) ?: return
        if (Vault.addOriginal(vaultFile, packed.header, packed.file)) {
            com.subhashh.lumen.data.edit.EditOriginals.forget(context, found)
        } else {
            android.util.Log.w("VaultMigration", "Kept original of ${item.name} stays outside the vault: it couldn't be encrypted")
        }
    }
}
