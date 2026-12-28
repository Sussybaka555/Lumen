package com.subhashh.lumen.ui.hidden

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.subhashh.lumen.R
import com.subhashh.lumen.data.HiddenFaceStore
import com.subhashh.lumen.data.HiddenFavorites
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.vault.QuickHideStore
import com.subhashh.lumen.data.vault.Vault
import com.subhashh.lumen.data.vault.VaultFolders
import com.subhashh.lumen.data.vault.VaultPlain
import com.subhashh.lumen.ui.collections.Cover
import com.subhashh.lumen.ui.theme.Lumen
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

private suspend fun digest(item: MediaItem): String? {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(65536)
    try {
        if (Vault.isVault(item)) {
            if (Vault.hasOriginal(item)) return null
            val reader = Vault.reader(item) ?: return null
            reader.use {
                var pos = 0L
                while (pos < it.length) {
                    coroutineContext.ensureActive()
                    val count = it.read(pos, buffer, 0, buffer.size)
                    if (count <= 0) return null
                    hash.update(buffer, 0, count)
                    pos += count
                }
            }
        } else {
            if (!VaultPlain.isPlain(item)) return null
            val file = File(item.uri.path ?: return null)
            if (File(file.parentFile, file.name + ".lumenoriginal").exists()) return null
            if (!file.canonicalFile.startsWith(VaultPlain.dir().canonicalFile) || !file.isFile) return null
            file.inputStream().use {
                while (true) {
                    coroutineContext.ensureActive()
                    val count = it.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                }
            }
        }
        return hash.digest().contentToString()
    } catch (_: Exception) {
        coroutineContext.ensureActive()
        return null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DuplicateSheet(media: List<MediaItem>, refresh: (List<String>) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = Lumen.colors
    var groups by remember { mutableStateOf<List<List<MediaItem>>?>(null) }
    var chosen by remember { mutableStateOf<MediaItem?>(null) }
    var keep by remember { mutableStateOf<MediaItem?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(media) {
        groups = withContext(Dispatchers.IO) {
            val favorites = HiddenFavorites.ids(context)
            media.filter { it.size > 0 && (Vault.isVault(it) || VaultPlain.isPlain(it)) }
                .groupBy { it.size }.values.filter { it.size > 1 }.flatMap { sameSize ->
                    sameSize.groupBy { digest(it) }.filterKeys { it != null }.values.filter { it.size > 1 }
                }.map { it.sortedByDescending { item -> item.id in favorites } }
        }
    }
    val group = groups?.firstOrNull()
    ModalBottomSheet(onDismissRequest = { if (!busy) close() }, shape = Lumen.shapes.dialog, containerColor = vaultSurface()) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(stringResource(R.string.dup_exact), style = Lumen.type.dialogTitle, color = colors.text)
            if (groups == null || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (group == null) Text(stringResource(R.string.dup_none), color = colors.secondary)
            else {
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    items(group) { item ->
                        Row(Modifier.fillMaxWidth().vaultCard().clickable { chosen = item }.padding(vertical = 6.dp)) {
                            RadioButton((chosen ?: group.first()) == item, onClick = { chosen = item })
                            Box(Modifier.size(72.dp)) { Cover(item) }
                            Text(item.relativePath + item.name, Modifier.weight(1f).padding(8.dp), color = colors.text)
                        }
                    }
                }
                VaultButton(onClick = { keep = group.first() }) { Text(stringResource(R.string.dup_keep_best), color = colors.text) }
                VaultButton(onClick = { keep = chosen ?: group.first() }) { Text(stringResource(R.string.dup_keep_selected), color = colors.text) }
                VaultButton(onClick = { groups = groups?.drop(1); chosen = null }) { Text(stringResource(R.string.dup_keep_all), color = colors.text) }
            }
        }
    }
    val survivor = keep
    if (survivor != null && group != null) AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(), onDismissRequest = { keep = null },
        title = { Text(stringResource(R.string.main_delete_forever), color = colors.text) },
        text = { Text(stringResource(R.string.main_delete_hidden_message) + "\n" +
            stringResource(R.string.dup_keep_selected) + " · " + survivor.relativePath + survivor.name, color = colors.text) },
        dismissButton = { VaultButton(onClick = { keep = null }) { Text(stringResource(R.string.common_cancel), color = colors.text) } },
        confirmButton = { VaultButton(onClick = {
            keep = null
            busy = true
            scope.launch {
                val (count, folders) = withContext(Dispatchers.IO) {
                    val hash = digest(survivor)
                    val moved = mutableMapOf<Long, Long>()
                    if (hash != null && runCatching { !QuickHideStore(context.noBackupFilesDir).read().active }.getOrDefault(false)) {
                        for (item in group) {
                            if (item.id == survivor.id || digest(item) != hash) continue
                            val deleted = if (Vault.isVault(item)) Vault.delete(item) else VaultPlain.delete(item)
                            if (deleted) moved[item.id] = survivor.id
                        }
                        HiddenFaceStore.of(context).remapMedia(moved)
                        HiddenFavorites.remap(context, moved)
                    }
                    moved.size to VaultFolders.folders(context)
                }
                android.widget.Toast.makeText(context, context.getString(R.string.dup_deleted, count), android.widget.Toast.LENGTH_SHORT).show()
                refresh(folders)
                close()
            }
        }) { Text(stringResource(R.string.common_delete), color = colors.destructive) } })
}
