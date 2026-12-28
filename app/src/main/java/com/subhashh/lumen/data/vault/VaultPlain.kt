package com.subhashh.lumen.data.vault

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import com.subhashh.lumen.data.HiddenFaceStore
import com.subhashh.lumen.data.HiddenFavorites
import com.subhashh.lumen.data.HiddenMedia
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.ShizukuShell
import com.subhashh.lumen.data.edit.EditOriginals
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlin.coroutines.resume

/**
 * Hidden's plain vault: with Settings → Privacy → Encrypt Hidden turned off, hidden photos and
 * videos are moved into `.LumenAltVault` on shared storage, unencrypted, in the same folder [Vault]
 * keeps its encrypted files. A `.nomedia` inside is what keeps them out of every gallery and out of
 * MediaStore, so they appear in Lumen's Hidden and nowhere else.
 *
 * It sits outside Lumen's sandbox on purpose: uninstalling Lumen doesn't take the photos with it,
 * and another app hiding the folder the photos came from can't touch them either.
 *
 * Where each file came from is remembered in `.origins.tsv` beside them, so Unhide can put it back
 * exactly where it was. That note lives inside the vault rather than in Lumen's private storage
 * because [list], [renameFolder] and [deleteFolder] then need no Context, and because a backup or a
 * reinstall keeps it too.
 *
 * Items here are ordinary [MediaItem]s with `file:` Uris (so Coil and media3 need no special case),
 * negative ids, and the hidden grid's folder id from [VaultFolders.bucketId].
 *
 * Folders are named by their path inside the vault, with a trailing "/" ("Trip 2024/"); "" is the
 * vault's own root, which Hidden shows as "Hidden".
 */
object VaultPlain {

    /** The `.LumenAltVault` folder on shared storage; [Vault] keeps its encrypted files in here too. */
    const val DirName = ".LumenAltVault"

    /** What the folder was called before 0.6.0, still on phones that hid photos with an older Lumen. */
    private const val OldDirName = ".LumenVault"

    private const val NoMedia = ".nomedia"
    private const val Origins = ".origins.tsv"
    private const val Part = ".part"
    /** A photo's kept original (Revert's) travels with it as a file of its own. */
    private const val OriginalExtension = ".lumenoriginal"

    fun dir(): File = File(Environment.getExternalStorageDirectory(), DirName)

    /**
     * Moves a vault from the old folder name to the new one, once: the folder is renamed whole, so
     * both halves (plain and encrypted) travel together and their contents are never rewritten.
     * Does nothing when there's no old vault, or when a new one is already there too (the old one is
     * then left untouched rather than merged into it).
     */
    fun moveFromOldName(): Boolean {
        val old = File(Environment.getExternalStorageDirectory(), OldDirName)
        if (!old.isDirectory) return false
        val new = dir()
        if (new.exists()) return false
        return runCatching { old.renameTo(new) }.getOrDefault(false)
    }

    /** True for an item of this vault: a `file:` Uri pointing inside [dir]. */
    fun isPlain(item: MediaItem): Boolean {
        if (item.uri.scheme != "file") return false
        return inside(File(item.uri.path ?: return false))
    }

    /** Whether [file] is in the vault folder (or is the folder itself). */
    private fun inside(file: File): Boolean {
        val root = dir().absolutePath
        val path = file.absolutePath
        return path == root || path.startsWith("$root/")
    }

    /** Makes the folder and its `.nomedia` marker; false when storage refuses. */
    fun ensureNoMedia(): Boolean {
        val folder = dir()
        if (!folder.isDirectory && !folder.mkdirs()) return false
        val marker = File(folder, NoMedia)
        return marker.isFile || runCatching { marker.createNewFile() }.getOrDefault(false)
    }

    /**
     * Everything in the vault, oldest first. Dimensions are left at 0 for speed; call
     * [HiddenMedia.withSizes] afterwards, the same way Hidden's own scan works.
     */
    fun list(): List<MediaItem> {
        val root = dir()
        if (!root.isDirectory) return emptyList()
        val found = ArrayList<MediaItem>()
        fun walk(folder: File) {
            for (file in folder.listFiles().orEmpty()) {
                if (file.isDirectory) {
                    walk(file)
                    continue
                }
                // Dot files are our own bookkeeping (or a stray .part); not photos to show.
                if (file.name.startsWith('.') || file.name.endsWith(Part)) continue
                val type = HiddenMedia.typeOf(file) ?: continue
                found += item(file, type)
            }
        }
        walk(root)
        return found.sortedWith(compareBy<MediaItem> { it.takenAt }.thenBy { it.id })
    }

    /**
     * [file] as a Hidden item: an ordinary file item (so Coil and media3 need no special case),
     * with a negative id and the folder it sits in, both as the Hidden grid expects them.
     */
    private fun item(file: File, type: String): MediaItem {
        val folder = folderOf(file)
        return MediaItem(
            id = plainId(file),
            uri = Uri.fromFile(file),
            mimeType = type,
            isVideo = type.startsWith("video/"),
            takenAt = file.lastModified(),
            durationMs = 0,
            isFavorite = false,
            // The folder in the vault, not the vault's own path on storage.
            relativePath = folder,
            bucketId = VaultFolders.bucketId(folder),
            bucketName = VaultFolders.name(folder),
            width = 0,
            height = 0,
            modified = file.lastModified() / 1000,
            name = file.name,
            size = file.length(),
        )
    }

    internal fun plainId(file: File) = -(file.absolutePath.hashCode().toLong() and 0x7fffffffL) - 1

    internal class Destinations(
        existing: Collection<String>,
        origins: Map<String, String>,
        emptyFolders: Collection<String> = emptySet(),
    ) {
        private val used = existing.mapTo(HashSet()) { it.lowercase() }
        private val empty = emptyFolders.mapTo(HashSet()) { it.lowercase() }
        private val claimed = HashSet<String>()
        private val assigned = HashMap<String, String>()

        init {
            for ((key, origin) in origins.toSortedMap()) {
                val folder = originFolder(key)
                if (folder.isEmpty() || folder.lowercase() !in used) continue
                val parent = originFolder(origin)
                val base = leaf(parent)
                if (folder == "$base/" || folder.startsWith("$base (")) {
                    if (assigned.putIfAbsent(parent, folder) == null) {
                        claimed.add(folder.lowercase())
                    }
                }
            }
        }

        private fun leaf(parent: String): String {
            val name = parent.trimEnd('/').substringAfterLast('/').trimStart('.')
                .replace(Regex("[\\t\\r\\n]"), "_")
            return VaultFolders.path(name)?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: "Hidden"
        }

        fun folder(parent: String): String = assigned.getOrPut(parent) {
            val base = leaf(parent)
            var candidate = "$base/"
            var suffix = 2
            while (candidate.lowercase() in used && (candidate.lowercase() !in empty || candidate.lowercase() in claimed)) {
                candidate = "$base (${suffix++})/"
            }
            val key = candidate.lowercase()
            used.add(key)
            claimed.add(key)
            candidate
        }
    }

    internal fun isDirectoryEmpty(folder: File): Boolean =
        folder.isDirectory && folder.listFiles()?.none { it.name != NoMedia || !it.isFile || it.length() != 0L } == true

    fun importFolders(
        context: Context,
        sources: List<File>,
        encryptedFolders: List<String> = emptyList(),
    ): List<String> = synchronized(notes) {
        loadNotes()
        val encSet = encryptedFolders.mapNotNull(VaultFolders::path).mapTo(HashSet()) { it.lowercase() }
        val allExisting = VaultFolders.folders(context) + encryptedFolders
        val emptyReusable = allExisting.filter { folder ->
            val key = folder.lowercase()
            folder.isNotEmpty() && key !in encSet &&
                allExisting.none { other -> other != folder && other.startsWith(folder, ignoreCase = true) } &&
                run {
                    val dir = folderDir(folder)
                    !dir.exists() || isDirectoryEmpty(dir)
                }
        }
        val names = Destinations(allExisting, notes, emptyReusable)
        sources.map { names.folder((place(it) ?: it.absolutePath).trimEnd('/') + "/") }
    }

    data class OrganizePlan internal constructor(
        internal val targets: Map<String, String>,
        val withoutOrigin: Int,
    ) {
        val counts = targets.values.groupingBy { it }.eachCount().toSortedMap()
    }

    internal fun plan(root: File, existing: List<String>, origins: Map<String, String>): OrganizePlan {
        val emptyReusable = existing.filter { folder ->
            folder.isNotEmpty() &&
                existing.none { other -> other != folder && other.startsWith(folder, ignoreCase = true) } &&
                File(root, folder).let { !it.exists() || isDirectoryEmpty(it) }
        }
        val names = Destinations(existing, origins, emptyReusable)
        val targets = linkedMapOf<String, String>()
        var unknown = 0
        val files = if (root.exists()) checkNotNull(root.listFiles()) else emptyArray()
        for (file in files.sortedBy { it.name }) {
            if (!file.isFile || file.name.startsWith('.') || HiddenMedia.typeOf(file) == null) continue
            val origin = origins[file.name]
            if (origin.isNullOrBlank()) unknown++
            else targets[file.name] = names.folder(originFolder(origin))
        }
        return OrganizePlan(targets, unknown)
    }

    fun planOrganizeRootByOrigin(): OrganizePlan = synchronized(notes) {
        loadNotes()
        plan(dir(), folders(), notes)
    }

    /** Keep both origin keys durable during renames. Never overwrite a file or alias a live ID. */
    fun organizeRootByOrigin(context: Context, expected: OrganizePlan = planOrganizeRootByOrigin()): Map<Long, Long> =
        synchronized(notes) {
            check(expected == planOrganizeRootByOrigin())
            val ids = list().groupingBy { it.id }.eachCount().toMutableMap()
            organize(dir(), expected, notes, ids, ::createFolder) {
                HiddenFaceStore.of(context).remapMedia(it)
            }.also { HiddenFavorites.remap(context, it) }
        }

    internal fun organize(
        root: File,
        expected: OrganizePlan,
        notes: MutableMap<String, String>,
        ids: MutableMap<Long, Int>,
        prepare: (String) -> Boolean,
        commitFaces: (Map<Long, Long>) -> Unit,
    ): Map<Long, Long> {
        val planned = linkedMapOf<File, File>()
        val reserved = HashSet<String>()
        val extras = listOf(OriginalExtension, OriginalExtension + ".json")
        for ((name, folder) in expected.targets) {
            val source = File(root, name)
            if (ids[plainId(source)] != 1 || !source.isFile) continue
            val dest = File(root, folder)
            if (!source.canonicalFile.startsWith(root.canonicalFile) || !dest.canonicalFile.startsWith(root.canonicalFile) ||
                source.canonicalFile.parentFile == dest.canonicalFile || !prepare(folder)) continue
            var target = unique(File(dest, source.name))
            var suffix = 2
            while (target.exists() || !reserved.add(target.path.lowercase())) {
                target = File(dest, source.nameWithoutExtension + " (" + suffix++ + ")." + source.extension)
            }
            if (plainId(target) in ids || target.relativeTo(root).invariantSeparatorsPath in notes ||
                extras.any { File(dest, target.name + it).exists() }) continue
            ids[plainId(target)] = 1
            planned[source] = target
        }
        if (planned.isEmpty()) return emptyMap()
        for ((source, target) in planned) {
            notes[source.relativeTo(root).invariantSeparatorsPath]?.let {
                notes[target.relativeTo(root).invariantSeparatorsPath] = it
            }
        }
        if (!writeNotes(root, notes)) {
            planned.values.forEach { notes.remove(it.relativeTo(root).invariantSeparatorsPath) }
            return emptyMap()
        }
        val moved = linkedMapOf<File, File>()
        val remap = linkedMapOf<Long, Long>()
        try {
            for ((source, target) in planned) {
                if (target.exists() || !source.renameTo(target)) continue
                moved[source] = target
                for (suffix in extras) {
                    val side = File(source.parentFile, source.name + suffix)
                    if (side.exists()) {
                        val newSide = File(target.parentFile, target.name + suffix)
                        check(!newSide.exists() && side.renameTo(newSide))
                        moved[side] = newSide
                    }
                }
                remap[plainId(source)] = plainId(target)
            }
            commitFaces(remap)
        } catch (_: Exception) {
            for ((source, target) in moved.entries.reversed()) {
                if (!source.exists()) target.renameTo(source)
            }
            remap.clear()
        }
        for ((source, target) in planned) {
            if (!source.exists() && target.exists()) notes.remove(source.relativeTo(root).invariantSeparatorsPath)
            else if (!target.exists()) notes.remove(target.relativeTo(root).invariantSeparatorsPath)
        }
        writeNotes(root, notes)
        return remap
    }
    /** The vault's folders, relative and with a trailing "/", in name order. */
    fun folders(): List<String> {
        val root = dir()
        if (!root.isDirectory) return emptyList()
        val found = ArrayList<String>()
        fun walk(folder: File) {
            for (child in folder.listFiles().orEmpty()) {
                if (!child.isDirectory || child.name.startsWith('.')) continue
                found += relative(child)
                walk(child)
            }
        }
        walk(root)
        return found.sorted()
    }

    /** [item]'s folder in the vault, with a trailing "/"; "" for the root. */
    fun folderOf(item: MediaItem): String {
        val file = item.uri.path?.let(::File) ?: return ""
        return folderOf(file)
    }

    /** [file]'s folder in the vault, with a trailing "/"; "" for the root. */
    fun folderOf(file: File): String = relative(file.parentFile ?: dir())

    /** The folder [folder] names ("", "Trip 2024/", "Trip 2024"); the root for "". */
    fun folderDir(folder: String): File {
        val clean = clean(folder) ?: return dir()
        return if (clean.isEmpty()) dir() else File(dir(), clean)
    }

    /**
     * Moves [source] into the vault's [folder]: copied to a `.part` file first and checked against
     * the original by SHA-256, so a full card never costs the only copy. [origin] is where the file
     * came from on storage ("Pictures/hot/a.jpg"), when that isn't simply where it is now (a file
     * coming back from the encrypted vault). Null when it failed, and then [source] is left exactly
     * where it was.
     */
    suspend fun add(context: Context, source: File, folder: String = "", origin: String? = null): File? = withContext(Dispatchers.IO) {
        if (!source.isFile) return@withContext null
        // Only photos and videos; the vault isn't a place for .txt files or stray lock files.
        if (HiddenMedia.typeOf(source) == null) return@withContext null
        val clean = clean(folder) ?: return@withContext null
        if (!createFolder(clean)) return@withContext null
        val dest = if (clean.isEmpty()) dir() else File(dir(), clean)
        // Where it came from, so Unhide can put it back; a move inside the vault keeps nothing new.
        val from = origin ?: place(source)?.takeIf { !inside(source) }
        val modified = source.lastModified()
        val target = unique(File(dest, source.name.trimStart('.')))
        // The vault sits on the same storage as the photos, so with Shizuku this is a single atomic
        // rename: no bytes are copied, so a full card can't leave half a photo behind, and the
        // copy-and-check dance below isn't needed at all.
        if (ShizukuShell.move(source, target)) {
            target.setLastModified(modified)
            if (from != null) note(target, from)
            scan(context, listOf(source.absolutePath))
            return@withContext target
        }
        val part = File(target.parentFile, target.name + Part)
        val ok = runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(source.inputStream().buffered(), digest).use { input ->
                part.outputStream().buffered().use { out -> input.copyTo(out) }
            }
            val written = digest.digest()
            val check = MessageDigest.getInstance("SHA-256")
            DigestInputStream(part.inputStream().buffered(), check).use { it.copyTo(Sink) }
            check.digest().contentEquals(written) && part.renameTo(target)
        }.getOrDefault(false)
        if (!ok) {
            part.delete()
            return@withContext null
        }
        target.setLastModified(source.lastModified())
        if (from != null) note(target, from)
        source.delete()
        // MediaStore forgets the original if it knew it (a visible photo hidden straight into the vault).
        scan(context, listOf(source.absolutePath))
        target
    }

    /**
     * Batch version of [add] for folders and multi-item selections: creates the destination once,
     * uses [ShizukuShell.moveBatch] in chunked shell calls when available, falls back to SHA-256
     * copy+verify otherwise, and runs a single MediaStore scan at the end.
     */
    suspend fun addBatch(
        context: Context,
        sources: List<File>,
        folder: String = "",
        beforeMove: (Map<File, File>) -> Unit = {},
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): List<File?> = withContext(Dispatchers.IO) {
        if (sources.isEmpty()) return@withContext emptyList()
        val clean = clean(folder) ?: return@withContext List(sources.size) { null }
        if (!createFolder(clean)) return@withContext List(sources.size) { null }
        val dest = if (clean.isEmpty()) dir() else File(dir(), clean)

        val reserved = HashSet<String>()
        data class Entry(val index: Int, val source: File, val target: File, val origin: String?, val modified: Long)
        val valid = ArrayList<Entry>(sources.size)
        val results = arrayOfNulls<File>(sources.size)

        sources.forEachIndexed { index, source ->
            if (!source.isFile || HiddenMedia.typeOf(source) == null) return@forEachIndexed
            val from = place(source)?.takeIf { !inside(source) }
            val modified = source.lastModified()
            var candidate = File(dest, source.name.trimStart('.'))
            if (candidate.exists() || candidate.absolutePath.lowercase() in reserved) {
                val base = candidate.nameWithoutExtension
                val ext = candidate.extension.let { if (it.isEmpty()) "" else ".$it" }
                candidate = generateSequence(1) { it + 1 }
                    .map { File(dest, "$base ($it)$ext") }
                    .first { !it.exists() && it.absolutePath.lowercase() !in reserved }
            }
            reserved.add(candidate.absolutePath.lowercase())
            valid.add(Entry(index, source, candidate, from, modified))
        }

        val movedPaths = ArrayList<String>(valid.size)
        if (valid.isNotEmpty()) {
            beforeMove(valid.associate { it.target to it.source })
            val batchOk = if (ShizukuShell.usable()) {
                ShizukuShell.moveBatch(valid.map { it.source to it.target })
            } else {
                List(valid.size) { false }
            }
            valid.forEachIndexed { i, entry ->
                var doneTarget: File? = null
                if (batchOk.getOrElse(i) { false }) {
                    entry.target.setLastModified(entry.modified)
                    if (entry.origin != null) note(entry.target, entry.origin)
                    doneTarget = entry.target
                } else {
                    val part = File(entry.target.parentFile, entry.target.name + Part)
                    val ok = runCatching {
                        val digest = MessageDigest.getInstance("SHA-256")
                        DigestInputStream(entry.source.inputStream().buffered(), digest).use { input ->
                            part.outputStream().buffered().use { out -> input.copyTo(out) }
                        }
                        val written = digest.digest()
                        val check = MessageDigest.getInstance("SHA-256")
                        DigestInputStream(part.inputStream().buffered(), check).use { it.copyTo(Sink) }
                        check.digest().contentEquals(written) && part.renameTo(entry.target)
                    }.getOrDefault(false)
                    if (ok) {
                        entry.target.setLastModified(entry.modified)
                        if (entry.origin != null) note(entry.target, entry.origin)
                        entry.source.delete()
                        doneTarget = entry.target
                    } else {
                        part.delete()
                    }
                }
                if (doneTarget != null) {
                    results[entry.index] = doneTarget
                    movedPaths.add(entry.source.absolutePath)
                }
                onProgress(i + 1, valid.size)
            }
            scan(context, movedPaths)
        }
        results.toList()
    }

    /**
     * Puts [item] back on shared storage and out of the vault: where it came from when that's known
     * and isn't itself a hidden folder, else Pictures/Restored, then tells MediaStore so galleries
     * pick it up again. Null when it couldn't be moved.
     */
    suspend fun restore(context: Context, item: MediaItem): File? = withContext(Dispatchers.IO) {
        if (!isPlain(item)) return@withContext null
        val file = item.uri.path?.let(::File) ?: return@withContext null
        if (!file.isFile) return@withContext null
        val root = Environment.getExternalStorageDirectory()
        var folder = originOf(file)?.let { File(root, it).parentFile } ?: File(root, "Pictures/Restored")
        // Restoring into a folder that is itself hidden would leave the photo just as invisible.
        if (inside(folder) || HiddenMedia.isHiddenFolder(folder)) folder = File(root, "Pictures/Restored")
        folder.mkdirs()
        val modified = file.lastModified()
        val target = unique(File(folder, file.name.trimStart('.')))
        val ok = runCatching {
            if (ShizukuShell.move(file, target)) return@runCatching true
            if (file.renameTo(target)) return@runCatching true
            file.copyTo(target)
            file.delete()
        }.getOrDefault(false)
        if (!ok) return@withContext null
        target.setLastModified(modified)
        forget(file)
        // Its kept original (Revert) comes back out with it.
        releaseOriginal(context, file, target)
        scan(context, listOf(target.absolutePath))
        target
    }

    /** Deletes [item] from the vault for good. */
    fun delete(item: MediaItem): Boolean {
        if (!isPlain(item)) return false
        val file = item.uri.path?.let(::File) ?: return false
        // Its kept original goes with it, as does its note; both are ours, never the user's.
        val original = File(file.parentFile, file.name + OriginalExtension)
        val header = File(file.parentFile, file.name + OriginalExtension + ".json")
        forget(file)
        // One shell call removes the photo and its extras together, and reports whether they went.
        if (ShizukuShell.delete(listOf(file, original, header))) return true
        removeOriginal(file)
        return file.delete()
    }

    /** Moves [items] into the vault's [folder]; returns how many got there. */
    suspend fun move(context: Context, items: List<MediaItem>, folder: String): Int = withContext(Dispatchers.IO) {
        val clean = clean(folder) ?: return@withContext 0
        if (!createFolder(clean)) return@withContext 0
        synchronized(notes) {
            loadNotes()
            val sources = items.filter(::isPlain)
            val targets = sources.mapNotNull { item ->
                val file = item.uri.path?.let(::File) ?: return@mapNotNull null
                if (item.relativePath == VaultFolders.path(clean) || !inside(file)) null
                else relative(file) to clean
            }.toMap()
            val ids = list().groupingBy { it.id }.eachCount().toMutableMap()
            val moves = organize(dir(), OrganizePlan(targets, 0), notes, ids, ::createFolder) {
                HiddenFaceStore.of(context).remapMedia(it)
            }
            HiddenFavorites.remap(context, moves)
            moves.size + sources.count { it.relativePath == VaultFolders.path(clean) }
        }
    }

    /** Creates [relative] (with its `.nomedia`); false when the name is unsafe or storage refuses. */
    fun createFolder(relative: String): Boolean {
        val clean = clean(relative) ?: return false
        if (!ensureNoMedia()) return false
        if (clean.isEmpty()) return true
        val folder = File(dir(), clean)
        if (!folder.isDirectory && !folder.mkdirs()) return false
        // Its own marker too: a folder in the vault must stay out of every gallery on its own.
        val marker = File(folder, NoMedia)
        if (!marker.isFile) runCatching { marker.createNewFile() }
        return true
    }

    /**
     * Renames the folder [from] to [to], taking its files' origin notes with it. False when [from]
     * is missing, [to] already exists, or either name is unsafe.
     */
    fun renameFolder(from: String, to: String): Boolean {
        val source = clean(from) ?: return false
        val dest = clean(to) ?: return false
        if (source.isEmpty() || dest.isEmpty() || source == dest) return false
        val folder = File(dir(), source)
        if (!folder.isDirectory) return false
        val target = File(dir(), dest)
        if (target.exists()) return false
        val parent = target.parentFile
        if (parent != null && !parent.isDirectory && !parent.mkdirs()) return false
        return synchronized(notes) {
            loadNotes()
            val updated = renamedOrigins(notes, source, dest)
            // Keep both sets of origins durable until the directory rename succeeds.
            if (!writeNotes(dir(), notes + updated)) return@synchronized false
            if (!folder.renameTo(target)) {
                saveNotes()
                return@synchronized false
            }
            notes.clear()
            notes.putAll(updated)
            saveNotes()
            true
        }
    }

    internal fun renamedOrigins(old: Map<String, String>, from: String, to: String): Map<String, String> {
        val prefix = from.trim('/') + "/"
        return old.mapKeys { (key, _) ->
            if (key.startsWith(prefix)) to.trim('/') + "/" + key.removePrefix(prefix) else key
        }
    }

    /** Deletes a folder; false when it still holds something (or the vault root is asked for). */
    fun deleteFolder(relative: String): Boolean {
        val clean = clean(relative) ?: return false
        if (clean.isEmpty()) return false
        val folder = File(dir(), clean)
        if (!folder.isDirectory) return false
        // The .nomedia marker is ours, not content.
        if (!isDirectoryEmpty(folder)) return false
        File(folder, NoMedia).delete()
        return folder.delete()
    }

    /** Where the item came from, as a storage-relative path ("Pictures/hot/IMG_1.jpg"); null if unknown. */
    fun originOf(item: MediaItem): String? = item.uri.path?.let(::File)?.let(::originOf)

    fun originOf(file: File): String? = synchronized(notes) {
        loadNotes()
        notes[relative(file)]
    }

    /** [origin]'s folder with a trailing "/": "Pictures/hot/a.jpg" → "Pictures/hot/", "a.jpg" → "". */
    fun originFolder(origin: String): String {
        val cut = origin.lastIndexOf('/')
        return if (cut < 0) "" else origin.substring(0, cut + 1)
    }

    /** Forgets where [file] came from: it's leaving the vault, or was deleted. */
    fun forget(file: File) = synchronized(notes) {
        loadNotes()
        if (notes.remove(relative(file)) != null) saveNotes()
    }

    /** Remember where [file] came from (it just moved to [file]'s place inside the vault). */
    private fun note(file: File, origin: String) = synchronized(notes) {
        loadNotes()
        notes[relative(file)] = origin
        saveNotes()
    }

    /**
     * Keeps [packed] (a photo's kept original, see EditOriginals) beside the photo in the vault,
     * unencrypted, the way the encrypted vault keeps it: the photo's own file name with
     * [OriginalExtension] after it, and its details beside that.
     */
    fun keepOriginal(file: File, packed: EditOriginals.Packed): Boolean = runCatching {
        val original = File(file.parentFile, file.name + OriginalExtension)
        val header = File(file.parentFile, file.name + OriginalExtension + ".json")
        packed.file.inputStream().buffered().use { input ->
            original.outputStream().buffered().use { out -> input.copyTo(out) }
        }
        header.writeText(packed.header)
        true
    }.getOrDefault(false)

    /** The kept original that travels with [file], packed for the vault; null when it has none. */
    fun packedOriginal(file: File): EditOriginals.Packed? {
        val original = File(file.parentFile, file.name + OriginalExtension)
        val header = File(file.parentFile, file.name + OriginalExtension + ".json")
        if (!original.isFile || !header.isFile) return null
        return EditOriginals.Packed(header.readText(), original)
    }

    /** Takes the kept original back out of the vault, to where the photo was restored. */
    internal fun releaseOriginal(context: Context, file: File, restored: File) {
        val packed = packedOriginal(file) ?: return
        val root = Environment.getExternalStorageDirectory()
        val relative = restored.parentFile?.relativeTo(root)?.invariantSeparatorsPath
            ?.let { if (it.isEmpty()) "" else "$it/" }
            ?: ""
        runCatching { EditOriginals.unpack(context, packed.header, packed.file, relative, restored.name) }
            .onFailure { android.util.Log.w("VaultPlain", "Couldn't bring back the kept original of ${file.name}", it) }
        // Whether it made it out or not, the copy in the vault is no longer needed.
        removeOriginal(file)
    }

    /** Deletes a photo's kept original, if it has one. */
    fun removeOriginal(file: File) {
        File(file.parentFile, file.name + OriginalExtension).delete()
        File(file.parentFile, file.name + OriginalExtension + ".json").delete()
    }

    /** Origin notes by path inside the vault, read once from [Origins] and written back on change. */
    private val notes = HashMap<String, String>()
    private var notesRead = false

    private fun loadNotes() {
        if (notesRead) return
        notesRead = true
        val text = runCatching { File(dir(), Origins).readText() }.getOrDefault("")
        for (line in text.lineSequence()) {
            val cut = line.indexOf('\t')
            if (cut <= 0) continue
            notes[line.substring(0, cut)] = line.substring(cut + 1)
        }
    }

    internal fun originsSnapshot(): Map<String, String> = synchronized(notes) {
        loadNotes()
        notes.toMap()
    }

    private fun saveNotes() { writeNotes(dir(), notes) }

    private fun writeNotes(folder: File, notes: Map<String, String>): Boolean = runCatching {
        folder.mkdirs()
        val text = notes.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        val temp = File(folder, "$Origins.tmp")
        temp.writeText(text)
        temp.renameTo(File(folder, Origins))
    }.getOrDefault(false)

    /** [file]'s path inside the vault, with a trailing "/" for folders; "" for the vault itself. */
    private fun relative(file: File): String {
        val root = dir()
        if (file.absolutePath == root.absolutePath) return ""
        val path = runCatching { file.relativeTo(root).invariantSeparatorsPath }.getOrDefault("")
        if (path.isEmpty() || path.startsWith("..")) return ""
        return if (file.isDirectory) "$path/" else path
    }

    /** [file]'s path relative to shared storage ("Pictures/hot/a.jpg"); null when it's outside it. */
    private fun place(file: File): String? {
        val root = Environment.getExternalStorageDirectory()
        val path = runCatching { file.relativeTo(root).invariantSeparatorsPath }.getOrNull() ?: return null
        return path.takeIf { it.isNotEmpty() && !it.startsWith("..") }
    }

    /** [folder] without leading or trailing slashes; null when it tries to climb out of the vault. */
    private fun clean(folder: String): String? {
        val parts = folder.trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.any { it == "." || it == ".." }) return null
        return parts.joinToString("/")
    }

    internal fun unique(file: File): File {
        if (!file.exists()) return file
        val base = file.nameWithoutExtension
        val ext = file.extension.let { if (it.isEmpty()) "" else ".$it" }
        return generateSequence(1) { it + 1 }.map { File(file.parentFile, "$base ($it)$ext") }.first { !it.exists() }
    }

    private suspend fun scan(context: Context, paths: List<String>) {
        if (paths.isEmpty()) return
        suspendCancellableCoroutine { cont ->
            var remaining = paths.size
            MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { _, _ ->
                if (--remaining == 0 && cont.isActive) cont.resume(Unit)
            }
        }
    }

    /** An OutputStream that only throws bytes away: checking a copy without writing another one. */
    private object Sink : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }
}
