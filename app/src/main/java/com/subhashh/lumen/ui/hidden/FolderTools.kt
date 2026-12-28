package com.subhashh.lumen.ui.hidden

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.subhashh.lumen.R
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.vault.QuickHideStore
import com.subhashh.lumen.data.vault.VaultFolders
import com.subhashh.lumen.ui.MainState
import com.subhashh.lumen.ui.collections.Cover
import com.subhashh.lumen.ui.components.MenuItem
import com.subhashh.lumen.ui.theme.Lumen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object FolderTools {
    var revision by mutableIntStateOf(0)
    fun prefs(context: Context) = context.getSharedPreferences("hidden_display", Context.MODE_PRIVATE)
    val sorts = listOf(R.string.data_album_sort_recent, R.string.data_sort_name, R.string.data_album_sort_count, R.string.folder_size)
    fun sorted(groups: List<HiddenFolder>, sort: Int) = groups.sortedWith(
        compareByDescending<HiddenFolder> { it.collection.pinned }.then(
            when (sort) {
                1 -> compareBy<HiddenFolder> { it.collection.title.lowercase() }
                2 -> compareByDescending<HiddenFolder> { it.collection.count }
                3 -> compareByDescending<HiddenFolder> { it.bytes }
                else -> compareByDescending<HiddenFolder> { it.recent }
            }
        )
    )
}

@Composable
internal fun MainState.folderTools(
    keys: Set<String>, paths: List<String>, media: List<MediaItem>,
    end: () -> Unit, notify: (String) -> Unit,
): List<MenuItem> {
    val display = FolderTools.prefs(appContext)
    val pins = display.getStringSet("pins", emptySet()).orEmpty()
    val pinned = keys.all { it in pins }
    val single = keys.singleOrNull()
    var dialog by remember(keys) { mutableIntStateOf(0) }
    val colors = Lumen.colors
    val store = remember { QuickHideStore(appContext.noBackupFilesDir) }
    val quick by produceState<QuickHideStore.Profile?>(null, keys) {
        value = withContext(Dispatchers.IO) { runCatching { store.read() }.getOrNull() }
    }
    val targets = paths.map { "/$it" }.toSet()
    val remove = quick?.folders?.containsAll(targets) == true
    fun finishChange() {
        FolderTools.revision++
        end()
    }
    if (dialog == R.string.folder_info) FolderInfo(keys, media) { dialog = 0 }
    else if (dialog != 0) {
        var name by remember { mutableStateOf("") }
        val merging = dialog == R.string.folder_merge
        AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(), onDismissRequest = { dialog = 0 },
            title = { Text(stringResource(dialog), color = colors.text) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (dialog) {
                        R.string.viewer_make_album_cover -> items(media.filterNot { it.isVideo }) { photo ->
                            Row(Modifier.fillMaxWidth().vaultCard().clickable {
                                display.edit().putLong("cover:$single", photo.id).apply()
                                dialog = 0
                                finishChange()
                            }) {
                                Box(Modifier.size(68.dp)) { Cover(photo) }
                                Text(photo.name, Modifier.padding(10.dp), color = colors.text)
                            }
                        }
                        else -> {
                            item { OutlinedTextField(name, { name = it }, singleLine = true, shape = Lumen.shapes.field,
                                label = { Text(stringResource(R.string.main_hidden_new_folder), color = colors.secondary) }) }
                            items(if (merging) paths else (hiddenFolders + "").distinct().minus(paths.toSet())) { path ->
                                Text(VaultFolders.name(path), Modifier.fillMaxWidth().vaultCard().clickable { name = path.ifEmpty { "/" } }.padding(12.dp),
                                    color = if (name == path) colors.accent else colors.text)
                            }
                        }
                    }
                }
            },
            dismissButton = { VaultButton(onClick = { dialog = 0 }) { Text(stringResource(R.string.common_cancel), color = colors.text) } },
            confirmButton = {
                if (merging || dialog == R.string.main_hidden_move_to_folder) VaultButton(
                    enabled = name.isNotBlank() && VaultFolders.path(name) != null && name.none { it.isISOControl() },
                    onClick = {
                        val target = VaultFolders.path(name) ?: return@VaultButton
                        dialog = 0
                        scope.launch {
                            hiddenBatchProgress = com.subhashh.lumen.ui.HiddenBatchProgress(false, 0, media.size, R.string.main_hidden_move_to_folder)
                            val outcome = try {
                                withContext(Dispatchers.IO) {
                                    if (runCatching { store.read().active }.getOrDefault(true)) return@withContext null
                                    val moving = media.filterNot { it.relativePath == target }
                                    val emptiedCandidates = moving.mapNotNullTo(HashSet()) { it.relativePath.takeIf(String::isNotEmpty) }
                                    val count = VaultFolders.move(appContext, moving, target)
                                    if (merging && count == moving.size) {
                                        paths.sortedByDescending { it.length }.filterNot { it == target }.forEach {
                                            VaultFolders.delete(appContext, it)
                                        }
                                    }
                                    if (emptiedCandidates.isNotEmpty()) {
                                        VaultFolders.pruneEmpty(appContext, emptiedCandidates)
                                    }
                                    (media.size - moving.size + count) to VaultFolders.folders(appContext)
                                }
                            } finally {
                                hiddenBatchProgress = null
                            }
                            if (outcome == null) {
                                notify(appContext.getString(R.string.quick_active))
                                return@launch
                            }
                            val (done, folders) = outcome
                            hiddenFolders = folders
                            viewModel.loadHidden()
                            notify(appContext.getString(R.string.main_hidden_moved_n_of, done, media.size))
                            end()
                        }
                    }) { Text(stringResource(android.R.string.ok), color = colors.text) }
            })
    }
    return buildList {
        if (paths.size >= 2) add(MenuItem(stringResource(R.string.folder_merge)) { dialog = R.string.folder_merge })
        if (media.isNotEmpty()) add(MenuItem(stringResource(R.string.main_hidden_move_to_folder)) { dialog = R.string.main_hidden_move_to_folder })
        if (paths.isNotEmpty() && !encryptHidden && quick != null) add(MenuItem(stringResource(if (remove) R.string.quick_remove else R.string.quick_add)) {
            scope.launch {
                val ok = runCatching {
                    val current = checkNotNull(quick)
                    store.update(current, current.updated(targets, remove).folders)
                }.isSuccess
                if (ok) end() else notify(appContext.getString(R.string.quick_active))
            }
        })
        if (single != null) {
            if (media.any { !it.isVideo }) add(MenuItem(stringResource(R.string.viewer_make_album_cover)) { dialog = R.string.viewer_make_album_cover })
            add(MenuItem(stringResource(R.string.main_reset_cover)) {
                display.edit().remove("cover:$single").apply()
                finishChange()
            })
        }
        add(MenuItem(stringResource(if (pinned) R.string.main_unpin else R.string.main_pin_to_top)) {
            display.edit().putStringSet("pins", if (pinned) pins - keys else pins + keys).apply()
            finishChange()
        })
        add(MenuItem(stringResource(R.string.folder_info)) { dialog = R.string.folder_info })
    }
}

@Composable
internal fun FolderInfo(keys: Set<String>, media: List<MediaItem>, close: () -> Unit) {
    val single = keys.singleOrNull()
    val colors = Lumen.colors
    val appContext = androidx.compose.ui.platform.LocalContext.current
    AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(), onDismissRequest = close,
        title = { Text(stringResource(R.string.folder_info), color = colors.text) },
        confirmButton = { VaultButton(onClick = close) { Text(stringResource(android.R.string.ok), color = colors.text) } },
        text = {
            LazyColumn {
                item {
                    val videos = media.count { it.isVideo }
                    val dates = media.map { it.takenAt }.filter { it > 0 }
                    val format = android.text.format.DateFormat.getDateFormat(appContext)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (single != null) VaultNotes(single)
                        Text(stringResource(R.string.hidden_tab_folders) + " · " + keys.size, color = colors.text)
                        Text(stringResource(R.string.hidden_tab_media) + " · " + media.size, color = colors.text)
                        Text(stringResource(R.string.data_filter_photos) + " · " + (media.size - videos), color = colors.text)
                        Text(stringResource(R.string.data_filter_videos) + " · " + videos, color = colors.text)
                        Text(Formatter.formatFileSize(appContext, media.sumOf { it.size }), color = colors.text)
                        if (dates.isNotEmpty()) Text(format.format(java.util.Date(dates.min())) + " – " +
                            format.format(java.util.Date(dates.max())), color = colors.secondary)
                    }
                }
            }
        })
}
