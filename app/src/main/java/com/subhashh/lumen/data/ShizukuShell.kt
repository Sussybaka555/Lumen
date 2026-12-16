package com.subhashh.lumen.data

import android.content.pm.PackageManager
import android.os.Environment
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.io.File

/**
 * Runs a few file operations as the shell user through Shizuku, when it is running and the user
 * has given Lumen its permission.
 *
 * All of this is optional. Every call answers null or false when Shizuku is missing, not running,
 * too old, or has not granted Lumen permission — and the caller then does the same work the
 * ordinary way, through MediaStore requests or plain files. Nothing here may ever lose a file:
 * a move counts only when the shell says it worked, and a failure leaves the original untouched.
 */
internal object ShizukuShell {

    /** True when commands will really run: server alive, Shizuku 11 or newer, permission given. */
    fun usable(): Boolean = present() && runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** True when Shizuku is installed, running and new enough — the permission may still be missing. */
    fun present(): Boolean = runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)

    /**
     * Gets the permission, answering on the main thread: true straight away when it is already
     * granted, otherwise Shizuku's own dialog goes up and [onResult] hears the answer later.
     * Returns false when there is no Shizuku to ask at all, so nothing is shown.
     */
    fun ask(onResult: (Boolean) -> Unit): Boolean {
        if (usable()) return true
        if (!present()) return false
        val listener = object : Shizuku.OnRequestPermissionResultListener {
            override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                Shizuku.removeRequestPermissionResultListener(this)
                onResult(grantResult == PackageManager.PERMISSION_GRANTED)
            }
        }
        // Listened for before asking: a fast answer would otherwise arrive before anyone waits.
        val listening = runCatching { Shizuku.addRequestPermissionResultListener(listener) }.isSuccess
        if (!listening) return false
        runCatching { Shizuku.requestPermission(0) }.onFailure {
            Shizuku.removeRequestPermissionResultListener(listener)
        }
        return true
    }

    /** The uid commands run as: 2000 for the shell, 0 for root. Null when nothing will run. */
    fun uid(): Int? = if (usable()) runCatching { Shizuku.getUid() }.getOrNull() else null

    /**
     * Shizuku keeps its own `newProcess` private, so it is reached by name. R8 must not rename it:
     * see the entry in `proguard-rules.pro`. When a future Shizuku removes it, this simply stays
     * null and every call below quietly falls back to the ordinary file APIs.
     */
    private val newProcess: java.lang.reflect.Method? by lazy {
        runCatching {
            Shizuku::class.java
                .getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java,
                )
                .apply { isAccessible = true }
        }.getOrNull()
    }

    /**
     * Runs [script] through `sh -c` as the shell user, with stderr folded into stdout so the two
     * pipes cannot deadlock: the exit code and the combined output, or null.
     */
    fun exec(script: String): Pair<Int, String>? {
        if (!usable()) return null
        val create = newProcess ?: return null
        val process = runCatching {
            create.invoke(null, arrayOf("sh", "-c", "{ $script ; } 2>&1"), null, null)
        }.getOrNull() as? ShizukuRemoteProcess ?: return null
        return runCatching {
            // Read to the end first: the pipe ends when the command exits, so this also waits.
            val text = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor() to text
        }.getOrNull()
    }

    /** A path as one shell word: single quotes, with any quote inside escaped the shell's way. */
    private fun quote(path: String): String = "'" + path.replace("'", "'\\''") + "'"

    /** Whether the shell can see [path]; null when Shizuku cannot be used at all. */
    fun exists(path: String): Boolean? = exec("test -e ${quote(path)}")?.let { it.first == 0 }

    /** Whether the shell sees [path] as a folder. */
    fun isFolder(path: String): Boolean? = exec("test -d ${quote(path)}")?.let { it.first == 0 }

    /** Makes [dir] and its parents as the shell user. */
    fun mkdirs(dir: File): Boolean = exec("mkdir -p ${quote(dir.absolutePath)}")?.first == 0

    /** Size in bytes of [path], or null. */
    fun size(path: String): Long? =
        exec("stat -c %s ${quote(path)}")?.let { (code, out) ->
            if (code == 0) out.trim().toLongOrNull() else null
        }

    /**
     * `mv -f` from [from] to [to] in a single shell call: an instant rename while both sit on the
     * same storage, which is always the case moving in or out of the vault. True only when the file
     * really arrived and the original is gone.
     */
    fun move(from: File, to: File): Boolean {
        if (!usable()) return false
        to.parentFile?.let { if (!it.isDirectory) mkdirs(it) }
        val f = quote(from.absolutePath)
        val t = quote(to.absolutePath)
        val result = exec("mv -f $f $t && test -e $t && test ! -e $f") ?: return false
        return result.first == 0
    }

    /**
     * Moves many `(from, to)` pairs in chunked shell calls (one `sh -c` per 40 files instead of
     * 3 per file), returning a per-pair success list.
     */
    fun moveBatch(pairs: List<Pair<File, File>>): List<Boolean> {
        if (pairs.isEmpty()) return emptyList()
        if (!usable()) return List(pairs.size) { false }
        val dirs = pairs.mapNotNull { it.second.parentFile }.distinctBy { it.absolutePath }
        val missingDirs = dirs.filter { !it.isDirectory }
        if (missingDirs.isNotEmpty()) {
            exec("mkdir -p " + missingDirs.joinToString(" ") { quote(it.absolutePath) })
        }
        val out = ArrayList<Boolean>(pairs.size)
        for (chunk in pairs.chunked(40)) {
            val script = chunk.joinToString("; ") { (from, to) ->
                val f = quote(from.absolutePath)
                val t = quote(to.absolutePath)
                "if mv -f $f $t && test -e $t && test ! -e $f; then echo 1; else echo 0; fi"
            }
            val res = exec(script)
            if (res == null) {
                repeat(chunk.size) { out.add(false) }
            } else {
                val lines = res.second.lineSequence().map { it.trim() }.filter { it == "0" || it == "1" }.toList()
                for (i in chunk.indices) {
                    out.add(lines.getOrNull(i) == "1")
                }
            }
        }
        return out
    }

    /** `cp -f`, for taking a copy of a file Lumen itself may not be able to read. */
    fun copy(from: File, to: File): Boolean {
        if (!usable()) return false
        to.parentFile?.let { if (!it.isDirectory) mkdirs(it) }
        val result = exec("cp -f ${quote(from.absolutePath)} ${quote(to.absolutePath)}") ?: return false
        return result.first == 0 && exists(to.absolutePath) == true
    }

    /** `rm -f`: true only when every one of [files] is gone afterwards. */
    fun delete(files: List<File>): Boolean {
        if (files.isEmpty() || !usable()) return false
        val words = files.joinToString(" ") { quote(it.absolutePath) }
        if (exec("rm -f $words")?.first != 0) return false
        return exec("for f in $words; do if [ -e \"\$f\" ]; then exit 1; fi; done")?.first == 0
    }

    /** The names inside [dir], folders and dot-files included. Null when it cannot be listed. */
    fun list(dir: File): List<String>? {
        val result = exec("ls -1A ${quote(dir.absolutePath)}") ?: return null
        if (result.first != 0) return null
        return result.second.lineSequence()
            .map { it.trimEnd('\r') }
            .filter { it.isNotBlank() }
            .toList()
    }

    /** One line of a folder listing: what it is called, where it sits, and its size in bytes. */
    internal data class BrowseEntry(val name: String, val file: File, val isFolder: Boolean, val size: Long)

    /**
     * What is inside [dir], folders first and then by name, dot-entries left out — the folders
     * `Android/data` and `Android/media` only the shell user can read. Null when it cannot be
     * listed at all, so the caller shows nothing rather than an empty folder.
     *
     * Done in one shell call: `cd` in, then one `printf` per entry with the name, size and kind,
     * tab-separated. Names holding a tab or a newline are rare enough to be skipped rather than
     * mis-parsed into the wrong file.
     */
    fun browse(dir: File): List<BrowseEntry>? {
        val script = "cd ${quote(dir.absolutePath)} && for f in *; do " +
            "[ -e \"\$f\" ] || continue; " +
            "printf '%s\\t%s\\t%s\\n' \"\$f\" \"\$(stat -c %s \"\$f\" 2>/dev/null || echo 0)\" " +
            "\"(\$(test -d \"\$f\" && echo d || echo f))\"; done"
        val result = exec(script) ?: return null
        if (result.first != 0) return null
        return result.second.lineSequence()
            .map { it.trimEnd('\r') }
            .filter { it.isNotBlank() }
            .mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size != 3) return@mapNotNull null
                val name = parts[0]
                if (name.isEmpty() || name.contains('\t')) return@mapNotNull null
                BrowseEntry(
                    name = name,
                    file = File(dir, name),
                    isFolder = parts[2].endsWith("(d)"),
                    size = parts[1].toLongOrNull() ?: 0L,
                )
            }
            .sortedWith(compareBy<BrowseEntry> { !it.isFolder }.thenBy { it.name.lowercase() })
            .toList()
    }

    /**
     * The two places only the shell user can look into, in the order a picker shows them:
     * `Android/media` (where apps keep the photos and videos they show their own way) and
     * `Android/data` (each app's own files). Both sit on shared storage, so nothing here needs a
     * path outside it.
     */
    fun browsableRoots(): List<File> {
        val android = File(Environment.getExternalStorageDirectory(), "Android")
        return listOf(File(android, "media"), File(android, "data"))
    }
}
