package com.subhashh.lumen.data.vault

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import java.io.IOException
import com.subhashh.lumen.data.HiddenFaceStore
import com.subhashh.lumen.data.HiddenFavorites
import com.subhashh.lumen.data.HiddenMedia
import com.subhashh.lumen.data.LumenPrefs
import com.subhashh.lumen.data.ShizukuShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal class QuickHideStore(private val dir: File) {
    // A leading slash identifies a vault folder, never an absolute source path.
    data class Profile(val folders: Set<String> = emptySet(), val movedFiles: Map<String, String> = emptyMap()) {
        fun updated(paths: Set<String>, remove: Boolean): Profile {
            check(!active)
            return copy(folders = if (remove) folders - paths else folders + paths)
        }
        val active get() = movedFiles.isNotEmpty()
    }

    private val file = File(dir, "quick_hide.json")

    fun read(): Profile {
        if (!file.exists()) return Profile()
        val json = JSONObject(file.readText())
        val folders = json.getJSONArray("folders")
        val moves = json.getJSONObject("movedFiles")
        return Profile((0 until folders.length()).map { folders.getString(it) }.toSet(),
            moves.keys().asSequence().associateWith { moves.getString(it) })
    }

    fun save(profile: Profile) {
        val temp = File(dir, "quick_hide.json.tmp")
        val json = JSONObject().put("folders", JSONArray(profile.folders.toList()))
            .put("movedFiles", JSONObject(profile.movedFiles))
        temp.outputStream().use {
            it.write(json.toString().toByteArray())
            it.fd.sync()
        }
        check(temp.renameTo(file))
    }

    suspend fun update(expected: Profile, folders: Set<String>): Profile = withContext(Dispatchers.IO) {
        lock.withLock {
            check(!expected.active && read() == expected)
            Profile(folders).also(::save)
        }
    }

    suspend fun toggle(context: Context, expected: Profile, progress: (Int, Int) -> Unit): Pair<Int, Int> =
        withContext(Dispatchers.IO) {
            lock.withLock {
                check(allowed(LumenPrefs(context).encryptHidden) && read() == expected)
                val root = Environment.getExternalStorageDirectory()
                val vault = VaultPlain.dir()
                val moves = expected.movedFiles.toMutableMap()
                val folders = expected.folders.filterNot { it.startsWith('/') }.toMutableSet()
                val skipped = mutableSetOf<String>()
                var done = 0
                var success = 0
                fun checkpoint() = save(Profile(folders, moves))
                if (!expected.active) {
                    val visible = folders.toList()
                    val sources = visible.map { File(root, it) }
                    val targets = VaultPlain.importFolders(context, sources)
                    val groups = sources.map { media(root, it) }
                    for (key in expected.folders.filter { it.startsWith('/') }) {
                        val hidden = media(vault, File(vault, key.drop(1)))
                        if (hidden.isEmpty()) skipped.add(key)
                        for (source in hidden) {
                            val origin = VaultPlain.originOf(source)
                            if (origin == null || !safe(root, File(root, origin))) {
                                skipped.add(key)
                                continue
                            }
                            folders.add(VaultPlain.originFolder(origin))
                            moves[source.absolutePath] = origin
                            success++
                        }
                    }
                    val total = groups.sumOf { it.size }
                    if (moves.isNotEmpty()) checkpoint()
                    groups.forEachIndexed { i, files ->
                        if (files.isEmpty()) skipped.add(visible[i])
                        for (chunk in files.chunked(40)) {
                            val planned = mutableListOf<File>()
                            VaultPlain.addBatch(context, chunk, targets[i], beforeMove = { pairs ->
                                for ((target, source) in pairs) {
                                    moves[target.absolutePath] = source.relativeTo(root).path
                                    planned.add(target)
                                }
                                checkpoint()
                            }, onProgress = { n, _ -> progress(done + n, total) })
                            val moved = reconcile(moves, planned, root)
                            if (moved != chunk.size) skipped.add(visible[i])
                            success += moved
                            done += chunk.size
                            checkpoint()
                        }
                    }
                } else {
                    val emptiedCandidates = HashSet<String>()
                    for (chunk in expected.movedFiles.entries.chunked(40)) {
                        if (!HiddenMedia.available() || !root.canRead()) throw IOException("Storage unavailable")
                        val paths = mutableListOf<String>()
                        val ids = mutableListOf<Long>()
                        for ((path, origin) in chunk) {
                            val source = File(path)
                            val dest = File(root, origin)
                            val key = VaultPlain.originFolder(origin)
                            if (!safe(vault, source) || !safe(root, dest)) {
                                skipped.add(key)
                                continue
                            }
                            val note = VaultPlain.originOf(source)
                            if (!source.isFile || (note != null && note != origin)) {
                                skipped.add(key)
                                if (!source.exists()) {
                                    if (source.parentFile?.let { it.exists() && !it.canRead() } == true) continue
                                    emptiedCandidates.add(VaultPlain.folderOf(source))
                                    ids.add(VaultPlain.plainId(source))
                                    VaultPlain.forget(source)
                                }
                                moves.remove(path)
                            } else {
                                dest.parentFile?.mkdirs()
                                val target = VaultPlain.unique(dest)
                                if (!target.exists() && (source.renameTo(target) || ShizukuShell.move(source, target))) {
                                    val vaultFolder = VaultPlain.folderOf(source)
                                    if (vaultFolder.isNotEmpty()) emptiedCandidates.add(vaultFolder)
                                    paths.add(target.absolutePath)
                                    VaultPlain.forget(source)
                                    VaultPlain.releaseOriginal(context, source, target)
                                    ids.add(VaultPlain.plainId(source))
                                    moves.remove(path)
                                    success++
                                } else skipped.add(key)
                            }
                            progress(++done, expected.movedFiles.size)
                        }
                        if (paths.isNotEmpty()) MediaScannerConnection.scanFile(context, paths.toTypedArray(), null, null)
                        HiddenFavorites.purge(context, ids)
                        HiddenFaceStore.of(context).purgeMedia(ids)
                        checkpoint()
                    }
                    if (emptiedCandidates.isNotEmpty()) {
                        VaultFolders.pruneEmpty(context, emptiedCandidates)
                    }
                }
                success to skipped.size
            }
        }

    companion object {
        private val lock = Mutex()
        fun allowed(encrypted: Boolean) = !encrypted
        private fun safe(root: File, file: File): Boolean {
            val path = file.canonicalFile
            return path != root.canonicalFile && path.startsWith(root.canonicalFile) &&
                (root == VaultPlain.dir() || !path.startsWith(VaultPlain.dir().canonicalFile))
        }

        fun media(root: File, folder: File): List<File> {
            if (folder != root && !safe(root, folder)) return emptyList()
            return folder.listFiles().orEmpty().filter {
                it.isFile && !it.name.startsWith('.') && HiddenMedia.typeOf(it) != null && safe(root, it)
            }
        }

        fun reconcile(moves: MutableMap<String, String>, planned: List<File>, root: File): Int =
            planned.count { target ->
                val origin = moves.getValue(target.absolutePath)
                if (!target.isFile) moves.remove(target.absolutePath)
                target.isFile && !File(root, origin).exists()
            }
    }
}
