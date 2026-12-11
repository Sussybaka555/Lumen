package com.subhashh.lumen.ui

import android.app.Activity
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.subhashh.lumen.R
import com.subhashh.lumen.ai.HfTokenStore
import com.subhashh.lumen.data.AlbumSettings
import com.subhashh.lumen.data.AlbumStackStore
import com.subhashh.lumen.data.CollectionKeys
import com.subhashh.lumen.data.MediaCollection
import com.subhashh.lumen.data.MediaFiles
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.vault.Vault
import com.subhashh.lumen.data.vault.VaultFolders
import com.subhashh.lumen.data.vault.VaultPlain
import com.subhashh.lumen.ui.albums.AlbumPicker
import com.subhashh.lumen.ui.albums.AlbumTarget
import com.subhashh.lumen.ui.albums.StackPicker
import com.subhashh.lumen.ui.components.ConfirmDialog
import com.subhashh.lumen.ui.components.Confirmation
import com.subhashh.lumen.ui.components.DialogAction
import com.subhashh.lumen.ui.components.DialogActionList
import com.subhashh.lumen.ui.components.DialogScrim
import com.subhashh.lumen.ui.components.DialogTitle
import com.subhashh.lumen.ui.components.RenameDialog
import com.subhashh.lumen.ui.components.dialogAlignment
import com.subhashh.lumen.ui.components.dialogCard
import com.subhashh.lumen.ui.components.dialogWidth
import com.subhashh.lumen.ui.components.materialSurface
import com.subhashh.lumen.ui.theme.Lumen
import com.subhashh.lumen.ui.hidden.HiddenFolderPicker
import com.subhashh.lumen.ui.hidden.HiddenLockScreen
import com.subhashh.lumen.ui.hidden.LockFlow
import com.subhashh.lumen.ui.hidden.HiddenAddPicker
import com.subhashh.lumen.ui.hidden.VaultProgressScreen
import com.subhashh.lumen.ui.people.MergePeopleDialog
import com.subhashh.lumen.ui.people.PersonPickOption
import com.subhashh.lumen.ui.people.PersonPickerDialog
import com.subhashh.lumen.ui.settings.SettingsCategory
import com.subhashh.lumen.ui.settings.UpdateSession
import com.subhashh.lumen.ui.transition.CoverTransition
import com.subhashh.lumen.ui.transition.CoverTransitionOverlay
import com.subhashh.lumen.ui.editor.PhotoEditorScreen
import com.subhashh.lumen.ui.editor.VideoEditorScreen
import com.subhashh.lumen.ui.viewer.WallpaperScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * The dialogs and sheets [MainScaffold] puts over everything else: album pickers, Hidden's lock,
 * confirmations, the rename and name prompts, wallpaper, resize, dates and reminders.
 */
@NonRestartableComposable
@Composable
internal fun BoxScope.MainDialogs(
    s: MainState,
    pick: PickRequest?,
    library: List<MediaItem>?,
    folders: List<MediaCollection>,
    /** Every album on the device, stacks included: a stack's members must stay pickable. */
    deviceFolders: List<MediaCollection>,
    allPeople: List<Pair<com.subhashh.lumen.ai.Person, MediaItem>>,
    customPeople: List<Pair<com.subhashh.lumen.data.CustomPerson, MediaItem>>,
    hiddenPeople: List<Pair<com.subhashh.lumen.data.HiddenPerson, MediaItem>>,
    coverTransition: CoverTransition,
    viewerOpen: Boolean,
    selecting: Boolean,
    activity: Activity?,
    toast: (String) -> Unit,
    endSelection: () -> Unit,
    finish: (String?) -> Unit,
    withWriteAccess: (List<MediaItem>, () -> Unit) -> Unit,
    toAlbum: (AlbumRequest, AlbumTarget) -> Unit,
    updateAlbums: ((AlbumSettings) -> AlbumSettings) -> Unit,
    regroup: () -> kotlinx.coroutines.Job,
    resetLock: () -> Unit,
    runEncryption: (Boolean, String?) -> Unit,
    showHidden: () -> Unit,
    /** The items in Hidden, for the folder picker's counts. */
    hidden: List<MediaItem>?,
    /** Hides photos into the private vault, into a folder ("" is its root). */
    hideInto: (List<MediaItem>, String) -> Unit,
    /** Moves hidden photos and videos into a folder. */
    moveToFolder: (List<MediaItem>, String) -> Unit,
    /** A new folder inside Hidden, in a parent ("" is the vault's root). */
    createFolder: (String, String) -> Unit,
    /** Renames a folder inside Hidden. */
    renameFolder: (String, String) -> Unit,
) {
    with(s) {
        // The folders inside Hidden, and how many items each holds (the root is "").
        val vaultItems = remember(hidden) {
            hidden.orEmpty().filter { Vault.isVault(it) || VaultPlain.isPlain(it) }
        }
        val vaultCounts = remember(vaultItems) { vaultItems.groupingBy { it.relativePath }.eachCount() }
        HiddenFolderPicker(
            open = hiddenFolderRequest != null,
            title = stringResource(
                if (hiddenFolderRequest?.mode == HiddenFolderRequest.Mode.Move) R.string.main_hidden_move_to_folder
                else R.string.main_hide_to_folder,
            ),
            folders = hiddenFolders,
            counts = vaultCounts,
            onPick = { folder ->
                val request = hiddenFolderRequest
                hiddenFolderRequest = null
                request?.let {
                    if (it.mode == HiddenFolderRequest.Mode.Move) moveToFolder(it.items, folder)
                    else hideInto(it.items, folder)
                }
            },
            onNewFolder = {
                hiddenFolderNameRequest = HiddenFolderNameRequest(folder = null, parent = hiddenFolderRequest?.parent ?: "")
            },
            onDismiss = { hiddenFolderRequest = null },
        )
        AlbumPicker(
            open = albumRequest != null,
            title = stringResource(if (albumRequest?.move == true) R.string.main_move_to_album else R.string.main_copy_to_album),
            albums = deviceFolders,
            onPick = { target ->
                albumRequest?.let { toAlbum(it, target) }
                albumRequest = null
            },
            onDismiss = { albumRequest = null },
            newAlbumPath = MediaFiles::newAlbumPath,
        )

        AlbumPicker(
            open = excludePicker,
            title = stringResource(R.string.main_exclude_folder),
            albums = deviceFolders,
            onPick = { target ->
                excludePicker = false
                viewModel.exclude(listOf(target.relativePath))
            },
            onDismiss = { excludePicker = false },
            newAlbumPath = MediaFiles::newAlbumPath,
            allowNewAlbum = false,
        )

        lockFlow?.let { flow ->
            HiddenLockScreen(
                flow = flow,
                store = lockStore,
                onSecret = { secret ->
                    enteredSecret = secret
                    // A new lock (set up, changed, or after Forgot) reseals the vault's recovery copy;
                    // entering the current one upgrades an older copy to Argon2id. Both take a
                    // second or two, so they run in the background.
                    kotlinx.coroutines.CoroutineScope(Vault.keyWork).launch {
                        runCatching {
                            if (flow == LockFlow.Setup || flow == LockFlow.Change) Vault.changeSecret(appContext, secret)
                            else Vault.upgradeRecovery(appContext, secret)
                        }.onFailure { android.util.Log.w("LumenVault", "Couldn't update the recovery file", it) }
                    }
                },
                onDone = {
                    lockFlow = null
                    lockSet = lockStore.isSet
                    biometrics = lockStore.biometrics
                    // Changing the lock from Settings doesn't open Hidden; setting up or unlocking does.
                    when {
                        pendingEncryption != null -> {
                            val on = pendingEncryption!!
                            pendingEncryption = null
                            runEncryption(on, enteredSecret)
                            enteredSecret = null
                        }
                        setupForAppLock -> {
                            setupForAppLock = false
                            if (lockStore.isSet) {
                                prefs.appLock = true
                                appLockOn = true
                                activity?.let(AppLock::settingsChanged)
                                toast(context.getString(R.string.main_app_lock_on))
                            }
                        }
                        flow != LockFlow.Change -> showHidden()
                        else -> toast(context.getString(R.string.main_lock_changed))
                    }
                },
                onCancel = {
                    lockFlow = null
                    pendingEncryption = null
                    enteredSecret = null
                },
                onForgot = resetLock,
            )
        }

        // A face in the viewer's sheet flying to or from its person's page: above the viewer.
        if (coverTransition.overViewer) CoverTransitionOverlay(coverTransition)

        // A newer Lumen from the daily check: announced once per version, when nothing else is up.
        val announce = UpdateSession.announce
        if (announce != null && confirmation == null && !viewerOpen && !selecting && settingsPage == null && pick == null) {
            LaunchedEffect(announce) {
                UpdateSession.announce = null
                prefs.announcedUpdate = announce.version
                confirmation = Confirmation(
                    title = context.getString(R.string.settings_update_available, announce.version),
                    message = context.getString(R.string.main_update_message),
                    details = com.subhashh.lumen.ui.components.releaseChanges(announce.notes).ifBlank { null },
                    confirm = context.getString(R.string.main_update_view),
                    cancel = context.getString(R.string.main_update_later),
                ) {
                    settingsHighlight = "software-update"
                    settingsPage = settingsCategoryPage(SettingsCategory.About)
                }
            }
        }
        // Hidden on screen (its grid, a folder, or the viewer opened from it): no screenshots unless allowed.
        com.subhashh.lumen.ui.hidden.SecureWhile(
            hiddenUnlocked && (CollectionKeys.isHidden(openCollection) || CollectionKeys.isHidden(viewerSource)) && !prefs.hiddenScreenshots,
        )
        com.subhashh.lumen.ui.components.FaceUpgradeRequest(
            prefs,
            canShow = announce == null && confirmation == null && !viewerOpen && !selecting && settingsPage == null && pick == null,
            show = { confirmation = it },
        )
        com.subhashh.lumen.ui.components.DiscordRequest(
            prefs,
            canShow = announce == null && confirmation == null && !viewerOpen && !selecting && settingsPage == null && pick == null,
            show = { confirmation = it },
        )
        com.subhashh.lumen.ui.components.StarRequest(
            prefs,
            canShow = announce == null && confirmation == null && !viewerOpen && !selecting && settingsPage == null && pick == null,
            show = { confirmation = it },
        )
        ConfirmDialog(confirmation, onDismiss = { confirmation = null })

        RenameDialog(
            currentName = if (enteringHfToken) "" else null,
            title = stringResource(R.string.main_hf_token_title),
            confirm = stringResource(R.string.common_save),
            keepExtension = false,
            onRename = { token ->
                enteringHfToken = false
                HfTokenStore(context).token = token
                hfTokenVersion++
            },
            onDismiss = { enteringHfToken = false },
        )

        // Details → All Metadata: change a field, or empty it to remove it (#9).
        RenameDialog(
            currentName = metadataEdit?.value,
            title = metadataEdit?.tag.orEmpty(),
            confirm = stringResource(R.string.common_save),
            keepExtension = false,
            freeText = true,
            onRename = { text ->
                val edit = metadataEdit
                metadataEdit = null
                if (edit != null) {
                    val value = text.trim().ifEmpty { null }
                    withWriteAccess(listOf(edit.item)) {
                        scope.launch {
                            val ok = com.subhashh.lumen.data.AllMetadata.write(context, edit.item, edit.tag, value)
                            finish(
                                when {
                                    !ok -> context.getString(R.string.main_metadata_failed, edit.tag)
                                    value == null -> context.getString(R.string.main_metadata_removed, edit.tag)
                                    else -> context.getString(R.string.main_metadata_changed, edit.tag)
                                },
                            )
                        }
                    }
                }
            },
            onDismiss = { metadataEdit = null },
        )

        RenameDialog(
            currentName = renameName,
            onRename = { newName ->
                val item = renameItem
                renameItem = null
                if (item != null) {
                    withWriteAccess(listOf(item)) {
                        scope.launch {
                            val ok = MediaFiles.rename(context, item, newName)
                            finish(if (ok) context.getString(R.string.main_renamed_to, newName) else context.getString(R.string.main_rename_failed))
                        }
                    }
                }
            },
            onDismiss = { renameItem = null },
        )

        RenameDialog(
            currentName = personNameRequest?.let { it.name ?: personNameSuggestion ?: "" },
            title = stringResource(if (personNameRequest?.name == null) R.string.main_add_name else R.string.common_rename),
            confirm = stringResource(R.string.common_done),
            keepExtension = false,
            acceptUnchanged = personNameRequest?.name == null,
            onRename = { name ->
                val person = personNameRequest
                personNameRequest = null
                personNameSuggestion = null
                val started = faceStarted != null
                faceStarted = null
                val proposal = person?.let { mergeProposalFor(it, name, allPeople) }
                if (proposal != null) mergeProposal = proposal
                else if (person != null) scope.launch(Dispatchers.IO) {
                    com.subhashh.lumen.ai.FaceStore.of(context).rename(person.id, name)
                    if (started) regroup()
                }
            },
            onDismiss = {
                personNameRequest = null
                personNameSuggestion = null
                // A face made into a person only to be named, and not named after all: it waits again.
                faceStarted?.let { id -> scope.launch(Dispatchers.IO) { com.subhashh.lumen.ai.FaceStore.of(context).unstartPerson(id) } }
                faceStarted = null
            },
        )
        MergePeopleDialog(
            proposal = mergeProposal,
            onMerge = { p ->
                mergeProposal = null
                // Its page becomes the merged person's.
                if (openCollection == CollectionKeys.person(p.person.id)) openCollection = CollectionKeys.person(p.match.id)
                scope.launch(Dispatchers.IO) {
                    com.subhashh.lumen.ai.FaceStore.of(context).merge(keep = p.match.id, gone = p.person.id)
                    regroup()
                }
            },
            onKeepSeparate = { p ->
                mergeProposal = null
                scope.launch(Dispatchers.IO) { com.subhashh.lumen.ai.FaceStore.of(context).rename(p.person.id, p.name) }
            },
            onDismiss = { mergeProposal = null },
        )
        RenameDialog(
            currentName = albumNameRequest?.let { it.album?.title ?: "" },
            title = stringResource(if (albumNameRequest?.album == null) R.string.main_new_album else R.string.main_rename_album),
            confirm = stringResource(if (albumNameRequest?.album == null) R.string.main_create else R.string.common_rename),
            keepExtension = false,
            onRename = { name ->
                val album = albumNameRequest?.album
                albumNameRequest = null
                val clean = name.trim().replace('/', '_')
                if (album == null) {
                    // New albums go in Pictures/, where any app may add photos without All files access.
                    val path = MediaFiles.newAlbumPath(clean)
                    if (deviceFolders.any { it.relativePath.equals(path, ignoreCase = true) }) {
                        toast(context.getString(R.string.main_album_exists, clean))
                    } else {
                        updateAlbums { it.copy(created = it.created + path) }
                        collectionsMenuOpen = false
                        openCollection = CollectionKeys.emptyAlbum(path)
                    }
                } else {
                    val parent = album.relativePath.trimEnd('/').substringBeforeLast('/', "")
                    val newPath = (if (parent.isEmpty()) "" else "$parent/") + clean + "/"
                    when {
                        deviceFolders.any { it.relativePath.equals(newPath, ignoreCase = true) } ->
                            toast(context.getString(R.string.main_album_exists_there, clean))
                        album.count == 0 -> {
                            updateAlbums { it.renamed(album.relativePath, newPath) }
                            endSelection()
                        }
                        else -> {
                            val items = library.orEmpty().filter { it.relativePath == album.relativePath }
                            val run = {
                                scope.launch {
                                    val result = MediaFiles.renameAlbum(context, items, album.relativePath, newPath)
                                    if (result.done > 0) updateAlbums { it.renamed(album.relativePath, newPath) }
                                    finish(
                                        when {
                                            result.failed == 0 -> null
                                            result.needsAllFilesAccess ->
                                                context.getString(R.string.main_rename_album_needs_access, album.title)
                                            else -> context.getString(R.string.main_rename_album_partial, result.done, items.size, result.failed)
                                        },
                                    )
                                }
                            }
                            if (Environment.isExternalStorageManager()) run() else withWriteAccess(items) { run() }
                        }
                    }
                }
            },
            onDismiss = { albumNameRequest = null },
        )

        RenameDialog(
            currentName = hiddenFolderNameRequest?.let { if (it.folder == null) "" else VaultFolders.leaf(it.folder) },
            title = stringResource(
                if (hiddenFolderNameRequest?.folder == null) R.string.main_hidden_new_folder
                else R.string.main_hidden_rename_folder,
            ),
            confirm = stringResource(if (hiddenFolderNameRequest?.folder == null) R.string.main_create else R.string.common_rename),
            keepExtension = false,
            onRename = { name ->
                val request = hiddenFolderNameRequest
                hiddenFolderNameRequest = null
                if (request?.folder == null) createFolder(name, request?.parent ?: "")
                else request.folder?.let { renameFolder(it, name) }
            },
            onDismiss = { hiddenFolderNameRequest = null },
        )

        wallpaperItem?.let { item ->
            com.subhashh.lumen.ui.theme.AlwaysDark { WallpaperScreen(
                item = item,
                onDone = { message ->
                    wallpaperItem = null
                    toast(message)
                },
                onCancel = { wallpaperItem = null },
            ) }
        }

        editItem?.let { item ->
            val done = { message: String ->
                editItem = null
                finish(message)
            }
            if (item.isVideo) {
                com.subhashh.lumen.ui.theme.AlwaysDark { VideoEditorScreen(item, onDone = done, onCancel = { editItem = null }) }
            } else {
                com.subhashh.lumen.ui.theme.AlwaysDark { PhotoEditorScreen(item, withWriteAccess = withWriteAccess, onDone = done, onCancel = { editItem = null }) }
            }
        }

        ResizeSheet(resizeRequest, onClose = { resizeRequest = null }, toast = toast, finish = { finish(it) })

        vaultProgress?.let { VaultProgressScreen(it.encrypting, it.progress) }

        hiddenBatchProgress?.let { batch ->
            val colors = Lumen.colors
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 96.dp)
                    .then(
                        if (Lumen.material) {
                            Modifier.materialSurface(colors.panel, CircleShape)
                        } else {
                            Modifier.clip(CircleShape).background(colors.panel.copy(alpha = 0.92f))
                        },
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = colors.accent,
                )
                Text(
                    text = stringResource(
                        if (batch.hiding) R.string.hidden_progress_hiding else R.string.hidden_progress_unhiding,
                        batch.done,
                        batch.total,
                    ),
                    color = colors.text,
                    fontSize = 13.sp,
                    fontWeight = Lumen.type.emphasis,
                )
            }
        }

        AdjustDateSheet(dateRequest, onClose = { dateRequest = null }, withWriteAccess = withWriteAccess, finish = { finish(it) })

        PhotoReminderSheet(remindRequest, onClose = { remindRequest = null }, onSaved = { finish(it) })

        PasteEditSheet(pasteRequest, onClose = { pasteRequest = null }, withWriteAccess = withWriteAccess, toast = toast, finish = { finish(it) })

        // Stacks live only in their own database: these dialogs change membership, never a file.
        RenameDialog(
            currentName = stackNameRequest?.title,
            title = stringResource(R.string.main_stack_title),
            confirm = stringResource(R.string.common_save),
            keepExtension = false,
            onRename = { name ->
                val stack = stackNameRequest
                stackNameRequest = null
                val clean = name.trim()
                if (stack != null && clean.isNotEmpty() && clean != stack.title) {
                    scope.launch(Dispatchers.IO) {
                        AlbumStackStore.of(appContext).rename(stack.id, clean)
                        reloadStacks()
                    }
                }
            },
            onDismiss = { stackNameRequest = null },
        )

        ConfirmDialog(
            confirmation = dissolveRequest?.let { stack ->
                Confirmation(
                    title = stringResource(R.string.main_stack_dissolve),
                    message = stringResource(R.string.main_stack_dissolve_message),
                    confirm = stringResource(R.string.main_stack_dissolve),
                    destructive = true,
                    onConfirm = {
                        dissolveRequest = null
                        scope.launch(Dispatchers.IO) {
                            AlbumStackStore.of(appContext).dissolve(stack.id)
                            reloadStacks()
                        }
                    },
                )
            },
            onDismiss = { dissolveRequest = null },
        )

        val stackChoice = stackChoiceRequest
        if (stackChoice != null) BackHandler(onBack = { stackChoiceRequest = null })
        DialogScrim(open = stackChoice != null, onDismiss = { stackChoiceRequest = null })
        if (stackChoice != null) {
            val material = com.subhashh.lumen.ui.theme.Lumen.material
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    Modifier
                        .width(dialogWidth(320.dp))
                        .dialogCard()
                        .padding(top = if (material) 24.dp else 20.dp),
                    horizontalAlignment = dialogAlignment,
                ) {
                    DialogTitle(stringResource(R.string.main_stack_add), oneLine = true)
                    Spacer(Modifier.height(if (material) 18.dp else 14.dp))
                    DialogActionList(
                        buildList {
                            add(
                                DialogAction(stringResource(R.string.main_stack_new), primary = true) {
                                    stackChoiceRequest = null
                                    stackRequest = StackRequest(
                                        taken = stacks.flatMapTo(HashSet()) { it.bucketIds },
                                        preselected = stackChoice,
                                    )
                                },
                            )
                            for (existing in stacks) {
                                add(
                                    DialogAction(existing.title) {
                                        stackChoiceRequest = null
                                        stackRequest = StackRequest(
                                            stack = existing,
                                            taken = stacks.filter { it.id != existing.id }.flatMapTo(HashSet()) { it.bucketIds },
                                            preselected = stackChoice,
                                        )
                                    },
                                )
                            }
                            add(DialogAction(stringResource(R.string.common_cancel)) { stackChoiceRequest = null })
                        },
                    )
                }
            }
        }

        StackPicker(
            open = stackRequest != null,
            title = stringResource(if (stackRequest?.stack == null) R.string.main_stack_new else R.string.main_stack_add),
            albums = deviceFolders,
            stack = stackRequest?.stack,
            taken = stackRequest?.taken.orEmpty(),
            preselected = stackRequest?.preselected.orEmpty(),
            onDone = { name, chosen ->
                val request = stackRequest
                stackRequest = null
                if (request == null || chosen.isEmpty()) return@StackPicker
                val ids = chosen.map { it.bucketId }
                scope.launch(Dispatchers.IO) {
                    val store = AlbumStackStore.of(appContext)
                    val stack = request.stack
                    if (stack == null) {
                        store.create(name.ifEmpty { context.getString(R.string.main_stack_new) }, ids)
                    } else {
                        store.setAlbums(stack.id, stack.bucketIds + ids)
                    }
                    reloadStacks()
                }
            },
            onDismiss = { stackRequest = null },
        )

        val addTarget = hiddenAddTargetFolder
        HiddenAddPicker(
            open = addTarget != null,
            items = library.orEmpty(),
            onConfirm = { chosen ->
                hiddenAddTargetFolder = null
                if (addTarget != null && chosen.isNotEmpty()) {
                    hideInto(chosen, addTarget)
                }
            },
            onDismiss = { hiddenAddTargetFolder = null },
        )

        val assignReq = assignPersonRequest
        val pickerOptions = remember(assignReq, allPeople, customPeople, hiddenPeople) {
            when {
                assignReq == null -> emptyList()
                assignReq.hidden -> hiddenPeople.map { (hp, cover) ->
                    PersonPickOption(id = hp.id, name = hp.name, count = hp.mediaIds.size, cover = cover)
                }
                else -> allPeople.map { (p, cover) ->
                    PersonPickOption(id = p.id, name = p.name, count = p.mediaIds.size, cover = cover)
                } + customPeople.map { (cp, cover) ->
                    PersonPickOption(id = cp.id, name = cp.name, count = cp.mediaIds.size, cover = cover)
                }
            }
        }
        PersonPickerDialog(
            open = assignReq != null,
            options = pickerOptions,
            onPickExisting = { option ->
                val req = assignPersonRequest
                assignPersonRequest = null
                if (req != null && req.items.isNotEmpty()) {
                    val ids = req.items.map { it.id }
                    scope.launch(Dispatchers.IO) {
                        if (req.hidden) {
                            com.subhashh.lumen.data.HiddenFaceStore.of(appContext).assign(option.id, ids)
                        } else {
                            com.subhashh.lumen.data.PersonAssignmentStore.of(appContext).assign(option.id, ids)
                        }
                    }
                    endSelection()
                    toast(context.getString(R.string.main_assigned_to_person, option.name ?: context.getString(R.string.main_unnamed_person)))
                }
            },
            onCreateNew = { newName ->
                val req = assignPersonRequest
                assignPersonRequest = null
                if (req != null && req.items.isNotEmpty()) {
                    val ids = req.items.map { it.id }
                    scope.launch(Dispatchers.IO) {
                        if (req.hidden) {
                            com.subhashh.lumen.data.HiddenFaceStore.of(appContext).createAndAssign(newName, ids)
                        } else {
                            com.subhashh.lumen.data.PersonAssignmentStore.of(appContext).createAndAssign(newName, ids)
                        }
                    }
                    endSelection()
                    toast(context.getString(R.string.main_assigned_to_person, newName))
                }
            },
            onDismiss = { assignPersonRequest = null },
        )
    }
}
