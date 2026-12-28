package com.subhashh.lumen.ui

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.subhashh.lumen.data.vault.QuickHideStore
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.subhashh.lumen.R
import com.subhashh.lumen.data.CollectionKeys
import com.subhashh.lumen.data.HiddenFaceStore
import com.subhashh.lumen.data.HiddenFavorites
import com.subhashh.lumen.data.HiddenMedia
import com.subhashh.lumen.data.MediaActions
import com.subhashh.lumen.data.MediaFiles
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.edit.EditOriginals
import com.subhashh.lumen.data.vault.Vault
import com.subhashh.lumen.data.vault.VaultFolders
import com.subhashh.lumen.data.vault.VaultMigration
import com.subhashh.lumen.data.vault.VaultPlain
import com.subhashh.lumen.ui.components.Confirmation
import com.subhashh.lumen.ui.components.LumenTab
import com.subhashh.lumen.ui.hidden.HiddenLock
import com.subhashh.lumen.ui.hidden.LockFlow
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What [MainState.hiddenActions] hands back to [MainScaffold]. */
internal class HiddenActions(
    val needsAllFiles: () -> Boolean,
    val openHidden: () -> Unit,
    val showHidden: () -> Unit,
    val resetLock: () -> Unit,
    val unhide: (List<MediaItem>) -> Unit,
    val hide: (List<MediaItem>) -> Unit,
    /** Hides photos into the private vault, into [folder] ("" is the vault's root). */
    val hideInto: (List<MediaItem>, String) -> Unit,
    /**
     * Hides photos into the folder used last, with no sheet in the way: the one-tap hiding for
     * people who always file photos in the same place. A folder that has since been deleted falls
     * back to the vault's root.
     */
    val hideToLastFolder: (List<MediaItem>) -> Unit,
    /** The folder [hideToLastFolder] would use, or "" when there is none to offer. */
    val lastHiddenFolder: () -> String,
    val hideFolders: (List<MediaItem>) -> Unit,
    val runEncryption: (Boolean, String?) -> Unit,
    val shareHidden: (List<MediaItem>) -> Unit,
    val deleteHidden: (List<MediaItem>) -> Unit,
    val confirmDelete: (List<MediaItem>, Boolean, () -> Unit) -> Unit,
    /** A new folder inside Hidden, named [name], in [parent] ("" is the vault's root). */
    val createFolder: (String, String) -> Unit,
    val renameFolder: (String, String) -> Unit,
    val deleteFolder: (String) -> Unit,
    /** Moves hidden photos and videos into the folder [folder]. */
    val moveToFolder: (List<MediaItem>, String) -> Unit,
)

/**
 * Hidden, as [MainScaffold] drives it: opening it behind Lumen's lock, hiding and unhiding photos
 * and folders (into the private vault, encrypted when Encrypt Hidden is on), turning that
 * encryption on or off, the folders inside Hidden, sharing and deleting from Hidden, and locking it
 * again whenever it is left. Also the confirmation before Lumen itself trashes or deletes.
 */
@Composable
internal fun MainState.hiddenActions(
    library: List<MediaItem>?,
    hidden: List<MediaItem>?,
    activity: Activity?,
    toast: (String) -> Unit,
    endSelection: () -> Unit,
): HiddenActions {
    /** Hidden content lives outside MediaStore; without All files access, explain and link to it. */
    val needsAllFiles: () -> Boolean = {
        val missing = !HiddenMedia.available()
        if (missing) {
            confirmation = Confirmation(
                title = context.getString(R.string.main_all_files_title),
                message = context.getString(R.string.main_all_files_message),
                confirm = context.getString(R.string.main_open_settings),
            ) {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${context.packageName}".toUri()),
                    )
                }
            }
        }
        missing
    }
    val openHidden: () -> Unit = open@{
        if (needsAllFiles()) return@open
        if (hiddenUnlocked) {
            settingsPage = null
            searching = false
            tab = LumenTab.Collections
            openCollection = CollectionKeys.Hidden
            return@open
        }
        // First time: set up Lumen's own lock; afterwards: unlock with it.
        lockFlow = if (lockStore.isSet) LockFlow.Unlock else LockFlow.Setup
    }
    val showHidden = {
        hiddenUnlocked = true
        // The vault (Encrypt Hidden) opens with Hidden: from the Keystore, or after a reinstall
        // from its recovery file with the lock just typed.
        Vault.open(appContext, enteredSecret)
        enteredSecret = null
        viewModel.onHiddenUnlocked()
        tab = LumenTab.Collections
        openCollection = CollectionKeys.Hidden
    }
    // Forgot the Lumen lock: the phone's own screen lock vouches for a reset.
    val resetLock: () -> Unit = reset@{
        val host = activity ?: return@reset
        val reset = {
            lockStore.clear()
            lockSet = false
            biometrics = false
            lockFlow = LockFlow.Setup
        }
        if (HiddenLock.deviceLockSet(host)) {
            HiddenLock.deviceCredential(host, onSuccess = reset)
        } else {
            confirmation = Confirmation(
                title = context.getString(R.string.main_reset_lock_title),
                message = context.getString(R.string.main_reset_lock_message),
                confirm = context.getString(R.string.main_reset),
                destructive = true,
            ) { reset() }
        }
    }
    val afterHiddenChange = { message: String ->
        viewModel.refresh()
        viewModel.loadHidden()
        scope.launch {
            hiddenFolders = withContext(Dispatchers.IO) { VaultFolders.folders(appContext) }
        }
        endSelection()
        toast(message)
    }
    /**
     * Puts photos into the private vault: `.LumenAltVault` on shared storage, encrypted when Encrypt
     * Hidden is on. They leave the folder they were in for good, so hiding that folder elsewhere
     * (another app) can't reach them; where they came from is remembered, so Unhide puts them back.
     */
    val hideInto: (List<MediaItem>, String) -> Unit = { items, folder ->
        scope.launch {
            var n = 0
            var encrypted = false
            try {
                val total = items.size
                if (total > 1) hiddenBatchProgress = HiddenBatchProgress(hiding = true, done = 0, total = total)
                val result = withContext(Dispatchers.IO) {
                    val enc = encryptHidden && Vault.open(appContext)
                    var moved = 0
                    if (enc) {
                        moved = VaultMigration.hideIntoVault(
                            context,
                            items,
                            folder,
                            onProgress = { done, count ->
                                if (count > 1) hiddenBatchProgress = HiddenBatchProgress(hiding = true, done = done, total = count)
                            },
                        ) { MediaFiles.filePath(context, it) }
                        if (!hiddenUnlocked) Vault.close()
                    } else {
                        val files = items.map { item -> MediaFiles.filePath(context, item)?.let(::File) }
                        val addedList = VaultPlain.addBatch(
                            context,
                            files.mapNotNull { it },
                            folder,
                            onProgress = { done, count ->
                                if (total > 1 && count > 0) {
                                    hiddenBatchProgress = HiddenBatchProgress(hiding = true, done = done, total = count)
                                }
                            },
                        )
                        var addedIdx = 0
                        items.forEachIndexed { itemIdx, item ->
                            if (files.getOrNull(itemIdx) == null) return@forEachIndexed
                            val added = addedList.getOrNull(addedIdx++) ?: return@forEachIndexed
                            // The photo's kept original (Revert) travels with it, unencrypted beside it.
                            val packed = EditOriginals.pack(context, item.id, item.relativePath, item.name, item.size, item.modified)
                            if (packed != null) {
                                VaultPlain.keepOriginal(added, packed.second)
                                EditOriginals.forget(context, packed.first)
                            }
                            moved++
                        }
                    }
                    enc to moved
                }
                encrypted = result.first
                n = result.second
                // Remembered so the next one-tap hide has somewhere to go.
                if (items.isNotEmpty()) prefs.lastHiddenFolder = folder
                afterHiddenChange(
                    when {
                        n != items.size -> context.getString(R.string.main_hid_n_of, n, items.size)
                        encrypted -> context.getString(R.string.main_hidden_encrypted_find)
                        else -> context.getString(R.string.main_hidden_find)
                    },
                )
            } finally {
                hiddenBatchProgress = null
            }
        }
    }
    // The folder the one-tap hide uses: the one used last, while it still exists.
    val lastHiddenFolder: () -> String = {
        val remembered = prefs.lastHiddenFolder
        if (remembered.isNotEmpty() && remembered !in VaultFolders.folders(appContext)) "" else remembered
    }
    val hideToLastFolder: (List<MediaItem>) -> Unit = { items ->
        if (!needsAllFiles()) hideInto(items, lastHiddenFolder())
    }
    val unhide: (List<MediaItem>) -> Unit = unhide@{ all ->
        // Three kinds of hidden item: encrypted in the vault, plain in the vault, and the old
        // dot-named files that were hidden before the vault existed.
        val (vaulted, rest) = all.partition(Vault::isVault)
        val (plain, legacy) = rest.partition(VaultPlain::isPlain)
        if (vaulted.isNotEmpty() || plain.isNotEmpty()) {
            scope.launch {
                val total = vaulted.size + plain.size
                try {
                    if (total > 1) hiddenBatchProgress = HiddenBatchProgress(hiding = false, done = 0, total = total)
                    val n = withContext(Dispatchers.IO) {
                        var done = 0
                        val ids = mutableListOf<Long>()
                        val emptiedCandidates = HashSet<String>()
                        for (item in vaulted) {
                            if (Vault.restore(context, item, hidden = false) != null) {
                                ids.add(item.id)
                                if (item.relativePath.isNotEmpty()) emptiedCandidates.add(item.relativePath)
                            }
                            done++
                            if (total > 1) hiddenBatchProgress = HiddenBatchProgress(hiding = false, done = done, total = total)
                        }
                        for (item in plain) {
                            if (VaultPlain.restore(context, item) != null) {
                                ids.add(item.id)
                                if (item.relativePath.isNotEmpty()) emptiedCandidates.add(item.relativePath)
                            }
                            done++
                            if (total > 1) hiddenBatchProgress = HiddenBatchProgress(hiding = false, done = done, total = total)
                        }
                        HiddenFaceStore.of(appContext).purgeMedia(ids)
                        HiddenFavorites.purge(appContext, ids)
                        if (emptiedCandidates.isNotEmpty()) VaultFolders.pruneEmpty(appContext, emptiedCandidates)
                        ids.size
                    }
                    afterHiddenChange(
                        if (n == total) context.getString(R.string.main_unhidden)
                        else context.getString(R.string.main_unhide_failed_count, total - n),
                    )
                } finally {
                    hiddenBatchProgress = null
                }
            }
            if (legacy.isEmpty()) return@unhide
        }
        val plans = legacy.mapNotNull(HiddenMedia::unhidePlan).distinct()
        val doable = plans.filterNot { it is HiddenMedia.Unhide.DotFolder }
        if (doable.isEmpty()) {
            val folder = plans.filterIsInstance<HiddenMedia.Unhide.DotFolder>().firstOrNull()?.folder?.name
            toast(context.getString(R.string.main_unhide_dot_folder, folder))
            return@unhide
        }
        val run = {
            scope.launch {
                val count = HiddenMedia.unhide(context, doable)
                withContext(Dispatchers.IO) {
                    val ids = legacy.map { it.id }
                    HiddenFaceStore.of(appContext).purgeMedia(ids)
                    HiddenFavorites.purge(appContext, ids)
                }
                afterHiddenChange(context.getString(if (count > 0) R.string.main_unhidden else R.string.main_unhide_failed))
            }
        }
        val folders = doable.filterIsInstance<HiddenMedia.Unhide.Folder>()
        if (folders.isEmpty()) {
            run()
        } else {
            val folderSet = folders.mapTo(HashSet()) { it.folder.absolutePath }
            val affected = hidden.orEmpty().count { HiddenMedia.file(it)?.parentFile?.absolutePath in folderSet }
            val name = folders.singleOrNull()?.folder?.name
            confirmation = Confirmation(
                title = if (name != null) context.getString(R.string.main_unhide_folder_title, name)
                else context.resources.getQuantityString(R.plurals.main_unhide_folders_title, folders.size, folders.size),
                message = context.resources.getQuantityString(R.plurals.main_unhide_folders_message, affected, affected),
                confirm = context.getString(R.string.common_unhide),
            ) { run() }
        }
    }
    val hide: (List<MediaItem>) -> Unit = hide@{ items ->
        if (needsAllFiles()) return@hide
        // With folders to choose from, the user picks where the photos go.
        val folders = VaultFolders.folders(appContext)
        hiddenFolders = folders
        if (folders.isNotEmpty()) {
            hiddenFolderRequest = HiddenFolderRequest(HiddenFolderRequest.Mode.Hide, items)
            return@hide
        }
        hideInto(items, "")
    }
    val hideFolders: (List<MediaItem>) -> Unit = hide@{ items ->
        if (needsAllFiles()) return@hide
        scope.launch {
            val folders = withContext(Dispatchers.IO) {
                items.mapNotNull { MediaFiles.filePath(context, it)?.let(::File)?.parentFile }.distinctBy { it.absolutePath }
            }
            if (folders.isEmpty()) return@launch
            val paths = folders.mapTo(HashSet()) { it.absolutePath }
            val root = Environment.getExternalStorageDirectory()
            val affected = library.orEmpty().count { File(root, it.relativePath).absolutePath in paths }
            val name = folders.singleOrNull()?.name
            val encrypt = encryptHidden
            confirmation = Confirmation(
                title = if (name != null) context.getString(R.string.main_hide_folder_title, name)
                else context.resources.getQuantityString(R.plurals.main_hide_folders_title, folders.size, folders.size),
                message = context.resources.getQuantityString(
                    when {
                        encrypt && name != null -> R.plurals.main_hide_folder_encrypt_message
                        encrypt -> R.plurals.main_hide_folders_encrypt_message
                        name != null -> R.plurals.main_hide_folder_message
                        else -> R.plurals.main_hide_folders_message
                    },
                    affected,
                    affected,
                ),
                confirm = context.getString(R.string.common_hide),
            ) {
                scope.launch {
                    try {
                        // The folder's own files move into the vault: where each came from is kept,
                        // so Unhide puts every one of them back where it was.
                        val perFolder = withContext(Dispatchers.IO) {
                            folders.map { folder ->
                                folder to folder.listFiles()?.filter { it.isFile && HiddenMedia.typeOf(it) != null }.orEmpty()
                            }
                        }
                        val total = perFolder.sumOf { it.second.size }
                        if (total > 1) hiddenBatchProgress = HiddenBatchProgress(hiding = true, done = 0, total = total)
                        val result = withContext(Dispatchers.IO) {
                            val encrypted = encrypt && Vault.open(appContext)
                            var n = 0
                            var failed = 0
                            var processed = 0
                            val encryptedFolders = if (encrypted) Vault.list().map { it.relativePath } else emptyList()
                            val targets = VaultPlain.importFolders(appContext, perFolder.map { it.first }, encryptedFolders)
                            for ((index, entry) in perFolder.withIndex()) {
                                val files = entry.second
                                var all = true
                                if (encrypted) {
                                    val vaultItems = files.mapNotNull { file ->
                                        val type = HiddenMedia.typeOf(file) ?: return@mapNotNull null
                                        HiddenMedia.item(file, type, file.lastModified())
                                    }
                                    val base = processed
                                    val moved = VaultMigration.hideIntoVault(
                                        context,
                                        vaultItems,
                                        folder = targets[index],
                                        onProgress = { done, _ ->
                                            if (total > 1) hiddenBatchProgress = HiddenBatchProgress(hiding = true, done = base + done, total = total)
                                        },
                                    ) { it.uri.path }
                                    processed += vaultItems.size
                                    n += moved
                                    if (moved != vaultItems.size) all = false
                                } else {
                                    val base = processed
                                    val addedList = VaultPlain.addBatch(
                                        context,
                                        files,
                                        folder = targets[index],
                                        onProgress = { done, _ ->
                                            if (total > 1) hiddenBatchProgress = HiddenBatchProgress(hiding = true, done = base + done, total = total)
                                        },
                                    )
                                    val moved = addedList.count { it != null }
                                    n += moved
                                    processed += files.size
                                    if (moved != files.size) all = false
                                }
                                // A folder that didn't make it whole is a folder that isn't hidden.
                                if (!all) failed++
                            }
                            if (encrypted && !hiddenUnlocked) Vault.close()
                            Triple(encrypted, n, failed)
                        }
                        val (encrypted, n, failed) = result
                        afterHiddenChange(
                            when {
                                failed > 0 -> context.getString(R.string.main_hide_some_folders_failed)
                                n != total -> context.getString(R.string.main_hid_n_of, n, total)
                                encrypted -> context.getString(R.string.main_hidden_and_encrypted)
                                else -> context.getString(R.string.main_hidden_find)
                            },
                        )
                    } finally {
                        hiddenBatchProgress = null
                    }
                }
            }
        }
    }
    /**
     * Encrypt Hidden switched on or off, once the lock is confirmed: moves everything into or out of
     * the encrypted vault with a progress screen. [secret] makes the vault's recovery key (or opens an
     * existing vault from an earlier install).
     */
    val runEncryption: (on: Boolean, secret: String?) -> Unit = { on, secret ->
        scope.launch {
            if (on && withContext(Dispatchers.IO) { runCatching { QuickHideStore(appContext.noBackupFilesDir).read().active }.getOrDefault(true) }) {
                toast(context.getString(R.string.quick_active))
                return@launch
            }
            val opened = when {
                Vault.open(appContext, secret) -> true
                on && secret != null && !Vault.exists(appContext) -> {
                    withContext(Dispatchers.Default) { Vault.create(appContext, secret) }
                    true
                }
                else -> false
            }
            if (!opened) {
                toast(context.getString(R.string.main_vault_wrong_lock))
                return@launch
            }
            vaultProgress = VaultProgress(encrypting = on, progress = null)
            var moved = 0
            var failed = 0
            if (on) {
                // Everything in the plain half goes into the encrypted half.
                val result = VaultMigration.encryptAll(context) { vaultProgress = VaultProgress(encrypting = true, progress = it) }
                moved = result.moved
                failed = result.failed
            } else {
                // They come out of the encrypted vault, but stay in the private vault: still out
                // of every gallery, and out of reach of anything that hides folders.
                val result = VaultMigration.decryptAll(context) { vaultProgress = VaultProgress(encrypting = false, progress = it) }
                moved = result.moved
                failed = result.failed
            }
            vaultProgress = null
            // On even with some failures: those photos stay in the plain half, nothing is lost.
            prefs.encryptHidden = on
            encryptHidden = on
            if (!hiddenUnlocked) Vault.close()
            viewModel.loadHidden()
            viewModel.refresh()
            hiddenFolders = withContext(Dispatchers.IO) { VaultFolders.folders(appContext) }
            toast(
                when {
                    failed > 0 -> context.getString(
                        if (on) R.string.main_vault_partial_encrypt else R.string.main_vault_partial_decrypt,
                        moved,
                        failed,
                    )
                    on -> if (moved == 0) context.getString(R.string.main_encrypt_hidden_on)
                    else context.resources.getQuantityString(R.plurals.main_encrypted_items, moved, moved)
                    else -> context.resources.getQuantityString(R.plurals.main_decrypted_items, moved, moved)
                },
            )
        }
    }
    /** Share from Hidden: encrypted items go out as decrypted copies in Lumen's private cache. */
    val shareHidden: (List<MediaItem>) -> Unit = { items ->
        scope.launch {
            val shareable = try {
                items.mapIndexedNotNull { index, item ->
                    hiddenBatchProgress = HiddenBatchProgress(false, index, items.size, R.string.common_share)
                    if (!Vault.isVault(item)) item
                    else Vault.cachedCopy(context, item)?.let { item.copy(uri = android.net.Uri.fromFile(it)) }
                }
            } finally {
                hiddenBatchProgress = null
            }
            MediaActions.share(context, shareable)
        }
    }
    val deleteHidden: (List<MediaItem>) -> Unit = { items ->
        val n = items.size
        confirmation = Confirmation(
            title = if (n == 1) context.getString(R.string.main_delete_this_item) else context.resources.getQuantityString(R.plurals.main_delete_items_title, n, n),
            message = context.getString(R.string.main_delete_hidden_message),
            confirm = context.getString(R.string.common_delete),
            destructive = true,
        ) {
            scope.launch {
                val (vaulted, rest) = items.partition(Vault::isVault)
                val (plain, legacy) = rest.partition(VaultPlain::isPlain)
                val deleted = try {
                    withContext(Dispatchers.IO) {
                        val ids = mutableListOf<Long>()
                        val emptiedCandidates = HashSet<String>()
                        for ((index, item) in (plain + vaulted + legacy).withIndex()) {
                            hiddenBatchProgress = HiddenBatchProgress(false, index, n, R.string.main_delete_forever)
                            val ok = when {
                                Vault.isVault(item) -> Vault.delete(item)
                                VaultPlain.isPlain(item) -> VaultPlain.delete(item)
                                else -> HiddenMedia.delete(listOf(item)) == 1
                            }
                            if (ok) {
                                ids.add(item.id)
                                if ((Vault.isVault(item) || VaultPlain.isPlain(item)) && item.relativePath.isNotEmpty()) {
                                    emptiedCandidates.add(item.relativePath)
                                }
                            }
                        }
                        HiddenFaceStore.of(appContext).purgeMedia(ids)
                        HiddenFavorites.purge(appContext, ids)
                        if (emptiedCandidates.isNotEmpty()) VaultFolders.pruneEmpty(appContext, emptiedCandidates)
                        ids.size
                    }
                } finally {
                    hiddenBatchProgress = null
                }
                afterHiddenChange(if (deleted == n) context.getString(R.string.main_deleted) else context.getString(R.string.main_delete_failed, n - deleted, n))
            }
        }
    }
    // With Media management on, Android trashes and deletes without asking, so Lumen asks instead.
    // Without it Android shows its own prompt; a second one from Lumen would be one too many.
    val confirmDelete: (List<MediaItem>, Boolean, () -> Unit) -> Unit = { items, forever, proceed ->
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S || !android.provider.MediaStore.canManageMedia(context)) {
            proceed()
        } else {
            val n = items.size
            confirmation = Confirmation(
                title = if (n == 1) context.getString(R.string.main_delete_this_item) else context.resources.getQuantityString(R.plurals.main_delete_items_title, n, n),
                message = when {
                    !forever -> context.resources.getQuantityString(R.plurals.main_trash_message, n, n)
                    n == 1 -> context.getString(R.string.main_empty_trash_message_one)
                    else -> context.resources.getQuantityString(R.plurals.main_delete_forever_message, n, n)
                },
                confirm = context.getString(if (forever) R.string.main_delete_forever_title_case else R.string.common_delete),
                destructive = true,
                onConfirm = proceed,
            )
        }
    }
    /** A new folder inside Hidden, in [parent] ("" is the vault's root). */
    val createFolder: (String, String) -> Unit = { name, parent ->
        scope.launch {
            val folder = withContext(Dispatchers.IO) { VaultFolders.create(appContext, name, parent) }
            if (folder == null) {
                toast(context.getString(R.string.main_hidden_folder_exists))
                return@launch
            }
            afterHiddenChange(context.getString(R.string.main_hidden_folder_created, VaultFolders.name(folder)))
        }
    }
    /** Renames the folder [from] to [to]; the photos in it go with it. */
    val renameFolder: (String, String) -> Unit = { from, to ->
        scope.launch {
            val ok = withContext(Dispatchers.IO) { VaultFolders.rename(appContext, from, to) }
            // The folder's page is keyed by its old id, so back to Hidden's own page.
            if (CollectionKeys.isHidden(openCollection)) openCollection = CollectionKeys.Hidden
            afterHiddenChange(
                context.getString(if (ok) R.string.main_hidden_folder_renamed else R.string.main_hidden_folder_rename_failed),
            )
        }
    }
    /** Deletes the folder [folder], if it's empty. */
    val deleteFolder: (String) -> Unit = { folder ->
        scope.launch {
            val ok = withContext(Dispatchers.IO) { VaultFolders.delete(appContext, folder) }
            if (CollectionKeys.isHidden(openCollection)) openCollection = CollectionKeys.Hidden
            afterHiddenChange(
                context.getString(if (ok) R.string.main_hidden_folder_deleted else R.string.main_hidden_folder_not_empty),
            )
        }
    }
    /** Moves hidden photos and videos into the folder [folder]. */
    val moveToFolder: (List<MediaItem>, String) -> Unit = { items, folder ->
        scope.launch {
            val n = withContext(Dispatchers.IO) {
                val dest = VaultFolders.path(folder).orEmpty()
                val sources = items.mapNotNull { it.relativePath.takeIf { p -> p.isNotEmpty() && p != dest } }.toSet()
                VaultFolders.move(appContext, items, folder).also {
                    if (sources.isNotEmpty()) VaultFolders.pruneEmpty(appContext, sources)
                }
            }
            afterHiddenChange(
                if (n == items.size) context.getString(R.string.main_hidden_moved_to_folder, VaultFolders.name(folder))
                else context.getString(R.string.main_hidden_moved_n_of, n, items.size),
            )
        }
    }
    // Re-lock when Hidden is left only if session-persistent unlock is turned off.
    val outsideHidden = !CollectionKeys.isHidden(openCollection) && !CollectionKeys.isHidden(viewerSource)
    val timeout = remember(settingsPage, outsideHidden) { prefs.hiddenTimeout }
    LaunchedEffect(outsideHidden, hiddenUnlocked, lockFlow, timeout) {
        if (hiddenUnlocked && timeout >= 0 && outsideHidden && lockFlow == null) {
            kotlinx.coroutines.delay(timeout * 1000L)
            hiddenUnlocked = false
        }
    }
    // Locking Hidden locks the vault too: key forgotten, decrypted share copies gone.
    LaunchedEffect(hiddenUnlocked) {
        if (!hiddenUnlocked) {
            hiddenTab = com.subhashh.lumen.ui.hidden.HiddenTab.Folders
            forgetVaultQuery()
            Vault.close()
            Vault.clearCache(appContext)
            viewModel.clearVault()
        }
    }
    // Leaving the app locks it too, closing anything that shows hidden photos (ignoring config changes and lock/biometric prompts).
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (hiddenUnlocked && lockFlow == null && activity?.isChangingConfigurations != true) {
            if (CollectionKeys.isHidden(viewerSource) ||
                (viewerSource == CollectionKeys.Search && CollectionKeys.isHidden(openCollection))) viewerSource = null
            if (CollectionKeys.isHidden(openCollection)) { searchQuery = ""; searching = false; openCollection = null }
            hiddenUnlocked = false
        }
    }
    // After a restart, never land inside Hidden without unlocking (its list is empty until then).
    LaunchedEffect(openCollection, hiddenUnlocked) {
        if (CollectionKeys.isHidden(openCollection) && !hiddenUnlocked) openCollection = null
    }
    return HiddenActions(
        needsAllFiles, openHidden, showHidden, resetLock, unhide, hide, hideInto, hideToLastFolder, lastHiddenFolder,
        hideFolders, runEncryption, shareHidden, deleteHidden, confirmDelete, createFolder, renameFolder,
        deleteFolder, moveToFolder,
    )
}
