package com.subhashh.lumen.data.vault

import android.content.Context
import com.subhashh.lumen.data.HiddenMedia
import com.subhashh.lumen.data.LumenPrefs
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.edit.EditOriginals

/**
 * Hidden's folders, over both halves of the vault: plain folders are real directories inside
 * [VaultPlain.dir], encrypted ones are a `folder` carried in each file's encrypted [Vault.Details],
 * and empty ones only exist in [LumenPrefs.hiddenFolders] so a folder doesn't vanish when its last
 * photo leaves.
 *
 * A folder is named by its path inside the vault, with a trailing "/" ("Trip 2024/"); "" is the
 * vault's root, which Hidden shows as "Hidden". [bucketId] turns either into the folder id the
 * Hidden grid already groups by, so plain and encrypted items in the same folder land in one place.
 *
 * Things that touch encrypted items are suspending, because their folder has to be rewritten in the
 * file itself.
 */
object VaultFolders {

    /**
     * The name to show for [folder]: its path inside the vault without the trailing slash
     * ("Trip 2024", "Trip/Day"), or "Hidden" for the root.
     */
    fun name(folder: String): String {
        val clean = folder.trim().trim('/')
        return if (clean.isEmpty()) "Hidden" else clean
    }

    /** The last part of [folder]'s name: what a rename changes. */
    fun leaf(folder: String): String = folder.trim('/').substringAfterLast('/').ifEmpty { "Hidden" }

    /** Every folder there is: plain directories, encrypted ones, and empty ones kept in the prefs. */
    fun folders(context: Context): List<String> =
        (VaultPlain.folders() + LumenPrefs(context).hiddenFolders)
            .mapNotNull(::path)
            .distinct()
            .sorted()

    /**
     * Creates the folder [name] inside [parent]; the folder path, or null when the name is unusable
     * or the folder is already there. The directory is made in the vault straight away so the empty
     * folder survives a restart without depending on the prefs.
     */
    fun create(context: Context, name: String, parent: String = ""): String? {
        val parentPath = path(parent) ?: return null
        val leaf = name.trim().trim('/')
        if (leaf.isEmpty() || leaf.contains('/') || leaf.startsWith('.')) return null
        val folder = parentPath + leaf + "/"
        if (folder in folders(context)) return null
        if (!VaultPlain.createFolder(folder)) return null
        remember(context, folder)
        return folder
    }

    /**
     * Renames [from] to [to], taking its files along: plain ones by moving the directory, encrypted
     * ones by rewriting their folder. [to] may be a full folder path or just the new name inside
     * [from]'s parent. False when it didn't work.
     */
    suspend fun rename(context: Context, from: String, to: String): Boolean {
        val source = path(from) ?: return false
        if (source.isEmpty()) return false
        val renamed = source.trim('/')
        val parent = renamed.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val target = if (to.contains('/')) path(to) else path(parent + to)
        if (target == null || target.isEmpty() || target == source) return false
        if (target in folders(context)) return false
        // Encrypted files hold their folder in their own header; plain ones are a directory move.
        if (runCatching { QuickHideStore(context.noBackupFilesDir).read().active }.getOrDefault(true)) return false
        val encrypted = Vault.list().count { it.relativePath.startsWith(source) }
        val plain = VaultPlain.list().filter { it.relativePath.startsWith(source) }
        val ids = plain.associate { item ->
            val name = target + item.relativePath.removePrefix(source) + item.name
            item.id to VaultPlain.plainId(java.io.File(VaultPlain.dir(), name))
        }
        if (VaultPlain.folderDir(source).exists()) {
            if (!VaultPlain.renameFolder(source, target)) return false
            com.subhashh.lumen.data.HiddenFaceStore.of(context).remapMedia(ids)
            com.subhashh.lumen.data.HiddenFavorites.remap(context, ids)
        }
        if (Vault.renameFolder(context, source, target) != encrypted) return false
        val prefs = LumenPrefs(context)
        runCatching {
            com.subhashh.lumen.data.HiddenIndex(context).use {
                it.move(com.subhashh.lumen.data.CollectionKeys.hiddenFolder(bucketId(source)),
                    com.subhashh.lumen.data.CollectionKeys.hiddenFolder(bucketId(target)))
            }
        }
        val registry = prefs.hiddenFolders
        if (registry.any { it == source || it.startsWith(source) }) {
            prefs.hiddenFolders = registry.mapTo(HashSet()) {
                if (it == source || it.startsWith(source)) target + it.removePrefix(source) else it
            }
        }
        return true
    }

    /**
     * Deletes the folder [folder], if it is empty in both halves and has no subfolders. False
     * otherwise: the photos in it are the user's, never something to delete along with a folder.
     */
    suspend fun delete(context: Context, folder: String): Boolean {
        val target = path(folder) ?: return false
        if (target.isEmpty()) return false
        val dir = VaultPlain.folderDir(target)
        // The .nomedia marker doesn't count as content.
        if (dir.listFiles()?.any { it.name != ".nomedia" } == true) return false
        if (Vault.list().any { it.relativePath == target || it.relativePath.startsWith(target) }) return false
        if (folders(context).any { it != target && it.startsWith(target) }) return false
        if (dir.exists() && !VaultPlain.deleteFolder(target)) return false
        val prefs = LumenPrefs(context)
        prefs.hiddenFolders = prefs.hiddenFolders - target
        return true
    }

    /** Moves [items] into the vault's [folder], whichever half of the vault they're in. */
    suspend fun move(context: Context, items: List<MediaItem>, folder: String): Int {
        val target = path(folder) ?: return 0
        if (runCatching { QuickHideStore(context.noBackupFilesDir).read().active }.getOrDefault(true)) return 0
        var done = VaultPlain.move(context, items.filter(VaultPlain::isPlain), target)
        for (item in items) {
            if (Vault.isVault(item) && Vault.moveToFolder(context, item, target)) done++
        }
        // A folder that only holds encrypted photos still needs a name to be listed under.
        if (done > 0) remember(context, target)
        return done
    }

    /**
     * The id the Hidden grid groups a folder's items by, for both halves: the absolute path of the
     * folder inside the vault, hashed — the same id [HiddenMedia.item] gives plain files there.
     */
    fun bucketId(folder: String): Long {
        val target = path(folder) ?: ""
        return VaultPlain.folderDir(target).absolutePath.hashCode().toLong()
    }

    /**
     * Encrypts everything in the plain half, keeping each file's folder and its place on storage
     * (so Unhide still restores it exactly). Returns how many went in.
     */
    suspend fun plainToEncrypted(context: Context, progress: ((Int, Int, String) -> Unit)? = null): Int {
        val items = HiddenMedia.withSizes(VaultPlain.list())
        var done = 0
        for (item in items) {
            progress?.invoke(done, items.size, item.name)
            val file = HiddenMedia.file(item) ?: continue
            val folder = VaultPlain.folderOf(item)
            // Where it came from: Unhide puts it back exactly there.
            val home = VaultPlain.originOf(file)?.let { VaultPlain.originFolder(it) } ?: "Pictures/Restored/"
            val details = Vault.Details.of(item, file, visible = false, folder = folder, origin = home)
            val packed = VaultPlain.packedOriginal(file)
            val vaultFile = Vault.add(context, file, details) ?: continue
            // Its kept original travels with it, encrypted beside it.
            packed?.let { Vault.addOriginal(vaultFile, it.header, it.file) }
            VaultPlain.forget(file)
            VaultPlain.removeOriginal(file)
            remember(context, folder)
            done++
        }
        return done
    }

    /**
     * Brings everything in the encrypted half back out as plain vault files, still hidden and still
     * in its folder, keeping each file's place on storage. Returns how many came out.
     */
    suspend fun encryptedToPlain(context: Context, progress: ((Int, Int, String) -> Unit)? = null): Int {
        val items = Vault.list()
        var done = 0
        for ((i, item) in items.withIndex()) {
            progress?.invoke(i, items.size, item.name)
            val details = Vault.details(item) ?: continue
            val temp = Vault.cachedCopy(context, item) ?: continue
            val origin = details.path + details.visibleName
            val plain = VaultPlain.add(context, temp, details.folder, origin) ?: continue
            // Its kept original travels with it, unencrypted beside it now.
            val packed = Vault.packedOriginal(context, item)
            if (packed != null) {
                VaultPlain.keepOriginal(plain, EditOriginals.Packed(packed.first, packed.second))
                packed.second.delete()
            }
            Vault.delete(item)
            remember(context, details.folder)
            done++
        }
        return done
    }

    /**
     * Empty, unpinned vault folders with no subfolders and no pending Quick Hide manifest entries.
     * When [candidates] is non-null, checks only those folders (plus any parent folders they leave
     * empty). When [LumenPrefs.encryptHidden] is on and [Vault] is not open, returns empty so
     * encrypted-only folders are never dropped accidentally.
     */
    suspend fun removableEmptyFolders(context: Context, candidates: Collection<String>? = null): List<String> {
        val prefs = LumenPrefs(context)
        val encrypted = if (prefs.encryptHidden) {
            if (!Vault.isOpen) return emptyList()
            Vault.list().mapTo(HashSet()) { it.relativePath.lowercase() }
        } else {
            emptySet()
        }
        val pins = context.getSharedPreferences("hidden_display", Context.MODE_PRIVATE)
            .getStringSet("pins", emptySet()).orEmpty()
        val quickMoved = runCatching {
            QuickHideStore(context.noBackupFilesDir).read().movedFiles
        }.getOrElse { return emptyList() }
        val vaultRoot = VaultPlain.dir().canonicalPath.trimEnd('/') + "/"
        val protectedByQuick = quickMoved.keys.mapNotNullTo(HashSet()) { raw ->
            val path = runCatching { java.io.File(raw).canonicalPath }.getOrDefault(raw)
            if (path.startsWith(vaultRoot)) path.removePrefix(vaultRoot).substringBeforeLast('/', "").let {
                if (it.isEmpty()) null else "$it/".lowercase()
            } else null
        }
        val all = folders(context)
        val pool = if (candidates == null) all else candidates.mapNotNull(::path).filter { it in all }.distinct()
        return removableEmptyFrom(
            pool = pool,
            allFolders = all,
            isDirEmpty = { folder ->
                val dir = VaultPlain.folderDir(folder)
                !dir.exists() || VaultPlain.isDirectoryEmpty(dir)
            },
            encryptedPaths = encrypted,
            pinnedKeys = pins,
            protectedPaths = protectedByQuick,
        )
    }

    internal fun removableEmptyFrom(
        pool: Collection<String>,
        allFolders: Collection<String>,
        isDirEmpty: (String) -> Boolean,
        encryptedPaths: Set<String> = emptySet(),
        pinnedKeys: Set<String> = emptySet(),
        protectedPaths: Set<String> = emptySet(),
    ): List<String> {
        val allLower = allFolders.map { it.lowercase() }
        return pool
            .filter { it.isNotEmpty() }
            .distinct()
            .filter { folder ->
                val lower = folder.lowercase()
                if (com.subhashh.lumen.data.CollectionKeys.hiddenFolder(bucketId(folder)) in pinnedKeys) return@filter false
                if (encryptedPaths.any { it == lower || it.startsWith(lower) }) return@filter false
                if (protectedPaths.any { it == lower || it.startsWith(lower) }) return@filter false
                if (allLower.any { it != lower && it.startsWith(lower) }) return@filter false
                isDirEmpty(folder)
            }
            .sorted()
    }

    /** Deletes empty folders from [targets] and removes them from [LumenPrefs.hiddenFolders]. */
    fun deleteEmpty(context: Context, targets: Collection<String>): Int {
        val clean = targets.mapNotNull(::path).filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) return 0
        val prefs = LumenPrefs(context)
        val removed = HashSet<String>()
        for (folder in clean) {
            val dir = VaultPlain.folderDir(folder)
            if (dir.exists()) {
                if (!VaultPlain.isDirectoryEmpty(dir)) continue
                if (!VaultPlain.deleteFolder(folder)) continue
            }
            removed.add(folder)
        }
        if (removed.isNotEmpty()) {
            prefs.hiddenFolders = prefs.hiddenFolders - removed
        }
        return removed.size
    }

    /** Deletes any plain vault subfolder in [candidates] that became empty after an edit. */
    suspend fun pruneEmpty(context: Context, candidates: Collection<String>): Int {
        if (candidates.isEmpty()) return 0
        val paths = candidates.mapNotNull(::path).flatMap { folder ->
            generateSequence(folder) { it.trimEnd('/').substringBeforeLast('/', "").takeIf(String::isNotEmpty)?.plus("/") }.toList()
        }.toSet()
        var removed = 0
        for (level in paths.groupBy { it.count { c -> c == '/' } }.toSortedMap(reverseOrder()).values) {
            removed += deleteEmpty(context, removableEmptyFolders(context, level))
        }
        return removed
    }

    /** Keeps [folder] listed even while it's empty. */
    private fun remember(context: Context, folder: String) {
        if (folder.isEmpty()) return
        val prefs = LumenPrefs(context)
        prefs.hiddenFolders = prefs.hiddenFolders + folder
    }

    /**
     * [folder] in the one form everything else uses: a trailing "/" when it has a name, "" for the
     * root, and null for a name that tries to climb out of the vault.
     */
    internal fun path(folder: String): String? {
        val parts = folder.trim().trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.any { it == "." || it == ".." || it.startsWith('.') }) return null
        if (parts.isEmpty()) return ""
        return parts.joinToString("/") + "/"
    }
}
