package com.subhashh.lumen.ui.library

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.subhashh.lumen.data.Exclusions
import com.subhashh.lumen.data.vault.Vault
import com.subhashh.lumen.data.vault.PlainIndex
import com.subhashh.lumen.data.vault.VaultPlain
import com.subhashh.lumen.data.HiddenMedia
import com.subhashh.lumen.data.LumenPrefs
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.MediaRepository
import com.subhashh.lumen.data.edit.EditOriginals
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

class LibraryViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = MediaRepository(application)
    private val prefs = LumenPrefs(application)

    /** Everything MediaStore has, excluded folders included (Settings needs them). */
    private val _allItems = MutableStateFlow<List<MediaItem>?>(null)
    val allItems: StateFlow<List<MediaItem>?> = _allItems.asStateFlow()

    private val _excluded = MutableStateFlow(prefs.exclusions)
    /** Folders (relative paths) Lumen ignores, each with its subfolders, and the exceptions. */
    val excluded: StateFlow<Exclusions> = _excluded.asStateFlow()

    /** The library as every screen sees it: excluded folders removed. Null until first loaded. */
    val items: StateFlow<List<MediaItem>?> = combine(_allItems, _excluded) { all, excluded ->
        all?.let { list -> if (excluded.isEmpty) list else list.filterNot { excluded.covers(it) } }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _trash = MutableStateFlow<List<MediaItem>>(emptyList())
    val trash: StateFlow<List<MediaItem>> = _trash.asStateFlow()

    private var reload: Job? = null
    private var watching = false
    private val mediaObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            // A burst of changes (the camera's pending file, then the saved one) is one reload.
            reload?.cancel()
            reload = viewModelScope.launch {
                delay(500)
                refresh()
            }
        }
    }

    /**
     * Reloads when MediaStore changes, while [on]: new photos and screenshots appear while Lumen is
     * on screen (a screenshot doesn't pause it), and a camera that finishes saving after Lumen came
     * back (#7). Off while Lumen isn't shown; coming back reloads anyway.
     */
    fun watchMedia(on: Boolean) {
        if (on == watching) return
        watching = on
        val resolver = getApplication<Application>().contentResolver
        if (on) {
            resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, mediaObserver)
            resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, mediaObserver)
        } else {
            resolver.unregisterContentObserver(mediaObserver)
            reload?.cancel()
        }
    }

    override fun onCleared() = watchMedia(false)

    fun refresh() {
        viewModelScope.launch {
            val library = async { repository.loadLibrary() }
            val trash = async { repository.loadTrash() }
            _allItems.value = library.await()
            _trash.value = trash.await()
            // Kept originals follow photos that got a new id (shown again after hiding, moved) and
            // let go of those that are gone (see EditOriginals.prune); only with the whole library
            // in view, never with "Select photos" access.
            val all = _allItems.value.orEmpty()
            if (all.isNotEmpty() && seesWholeLibrary()) {
                val trashed = _trash.value.mapTo(HashSet()) { it.id }
                withContext(Dispatchers.IO) {
                    runCatching { EditOriginals.prune(getApplication(), all, trashed) }
                    runCatching { com.subhashh.lumen.data.edit.EditRecipes.prune(getApplication(), all.mapTo(HashSet(trashed)) { it.id }) }
                }
            }
        }
    }

    /** Full photo access, not Android 14's "Select photos": only then is a missing photo really gone. */
    private fun seesWholeLibrary(): Boolean {
        val permission = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            android.Manifest.permission.READ_MEDIA_IMAGES
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return getApplication<Application>().checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /**
     * What's in the encrypted vault (Settings -> Encrypt Hidden), while it's open. Null while it's
     * open but not listed yet: Hidden then says it's unlocking, never "nothing hidden".
     */
    private val _vault = MutableStateFlow<List<MediaItem>?>(emptyList())

    /**
     * What's in the plain (unencrypted) half of the private vault: the photos Lumen moved into
     * `.LumenAltVault` because the user hid them. Null until listed.
     */
    private val _plain = MutableStateFlow<List<MediaItem>?>(null)

    /**
     * Hidden photos and videos: the plain vault and the encrypted vault together, minus excluded
     * folders. Null until first loaded (only once Hidden opens).
     */
    val hidden: StateFlow<List<MediaItem>?> = combine(_vault, _plain, _excluded) { vault, plain, excluded ->
        val both = mergedHidden(vault, plain) ?: return@combine null
        if (excluded.isEmpty) both else both.filterNot { excluded.covers(it) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Re-reads the vault (after adding, restoring or deleting); empty while it's closed. */
    fun loadVault() {
        viewModelScope.launch { _vault.value = Vault.list(getApplication()) }
    }

    /** Hidden locked: drop the vault's items along with its key. */
    fun clearVault() {
        hiddenSession = false
        hiddenLoad?.cancel()
        encryptedLoad?.cancel()
        _vault.value = emptyList()
        _plain.value = null
    }

    private var encryptedLoad: Job? = null
    private var hiddenLoad: Job? = null
    private var hiddenSession = false

    fun onHiddenUnlocked() {
        hiddenSession = true
        loadHidden()
    }

    /**
     * Lists both halves of the vault: the encrypted one at once with its cached list (null
     * meanwhile, so Hidden says "unlocking" rather than "nothing hidden"), then the folders
     * checked for changes, and the plain half read off disk.
     */
    fun loadHidden() {
        val unlocked = hiddenSession
        hiddenLoad?.cancel()
        val app = getApplication<Application>()
        encryptedLoad?.cancel()
        if (unlocked && Vault.isOpen) {
            encryptedLoad = viewModelScope.launch {
                if (_vault.value.isNullOrEmpty()) {
                    if (prefs.encryptHidden) _vault.value = null
                    Vault.listCached(app)?.let { _vault.value = it }
                }
                var listed = Vault.list(app)
                // Earlier versions encrypted Android's own trash files; give them back.
                if (Vault.releaseSystemFiles(app, listed) > 0) {
                    listed = Vault.list(app)
                    refresh() // they're back in Recently Deleted
                }
                _vault.value = listed
            }
        }
        hiddenLoad = viewModelScope.launch {
            // A hide from the public library may refresh the cache while locked.
            // Only an authenticated session may read it or publish media.
            val index = PlainIndex(app.noBackupFilesDir)
            val previous = if (unlocked) _plain.value ?: withContext(Dispatchers.IO) { index.read() } else null
            if (unlocked && previous != null) _plain.value = previous
            val listed = withContext(Dispatchers.IO) {
                val byPath = previous.orEmpty().associateBy { it.uri }
                VaultPlain.list().map { file ->
                    byPath[file.uri]?.takeIf {
                        it.size == file.size && it.takenAt == file.takenAt && it.mimeType == file.mimeType
                    } ?: file
                }
            }
            if (unlocked) _plain.value = listed
            if (listed == previous && listed.all { it.width > 0 && it.height > 0 }) return@launch
            // Commit membership before a long first EXIF pass so relocking mid-pass
            // cannot leave restored or deleted files in the next cold snapshot.
            if (listed != previous) withContext(Dispatchers.IO) {
                index.write(listed, VaultPlain.originsSnapshot())
            }
            val sized = HiddenMedia.withSizes(listed, java.io.File(app.noBackupFilesDir, "plain_sizes.tsv"))
            if (unlocked) _plain.value = sized
            if (sized != listed) withContext(Dispatchers.IO) {
                index.write(sized, VaultPlain.originsSnapshot())
            }
        }
    }

    /** Hides [folders] and everything in them (a folder shown anyway inside stays shown). */
    fun exclude(folders: Collection<String>) = set(_excluded.value.let { it.copy(excluded = it.excluded + folders, shown = it.shown - folders.toSet()) })

    /** Drops [folder]'s exclusion, and the exceptions that only made sense inside it. */
    fun include(folder: String) = set(
        _excluded.value.let { now ->
            val excluded = now.excluded - folder
            now.copy(excluded = excluded, shown = now.shown.filterTo(HashSet()) { s -> excluded.any { s.startsWith(it) } })
        },
    )

    /** Shows [folder] although a folder it's in is excluded (#45). */
    fun showAnyway(folder: String) = set(_excluded.value.let { it.copy(shown = it.shown + folder) })

    /** Hides [folder] again with the excluded folder it's in. */
    fun stopShowing(folder: String) = set(_excluded.value.let { it.copy(shown = it.shown - folder) })

    private fun set(exclusions: Exclusions) {
        prefs.excludedFolders = exclusions.excluded
        prefs.shownFolders = exclusions.shown
        _excluded.value = exclusions
    }
}

internal fun mergedHidden(vault: List<MediaItem>?, plain: List<MediaItem>?): List<MediaItem>? {
    if (vault == null || plain == null) return null
    if (vault.isEmpty()) return plain
    return (vault + plain).sortedWith(compareBy<MediaItem> { it.takenAt }.thenBy { it.id })
}
