package com.subhashh.lumen.ui.hidden

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.subhashh.lumen.R
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.vault.QuickHideStore
import com.subhashh.lumen.data.vault.VaultFolders
import com.subhashh.lumen.data.vault.VaultPlain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QuickHide(
    library: List<MediaItem>,
    hidden: List<MediaItem>,
    encrypted: Boolean,
    needsAllFiles: () -> Boolean,
    refresh: (List<String>) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { QuickHideStore(context.noBackupFilesDir) }
    var profile by remember { mutableStateOf<QuickHideStore.Profile?>(null) }
    var editing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val label = stringResource(R.string.quick_hide)
    LaunchedEffect(store) {
        profile = withContext(Dispatchers.IO) { runCatching { store.read() }.getOrNull() }
    }
    val current = profile ?: return
    fun explain() {
        Toast.makeText(context, R.string.quick_active, Toast.LENGTH_LONG).show()
    }
    if (encrypted) {
        Text(label + " · " + stringResource(R.string.quick_guard), Modifier.padding(10.dp))
        return
    }
    Row(Modifier.fillMaxWidth().clickable {
        if (current.active) explain() else editing = true
    }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("$label · ${current.folders.size} ›", modifier = Modifier.weight(1f))
        Switch(checked = current.active, enabled = progress == null, onCheckedChange = {
            if (needsAllFiles()) return@Switch
            if (current.folders.isEmpty()) editing = true
            else scope.launch {
                progress = 0 to 0
                val message = runCatching {
                    val (count, skipped) = store.toggle(context, current) { n, total -> progress = n to total }
                    context.getString(R.string.quick_summary, count, skipped)
                }.getOrElse { context.getString(R.string.quick_failed) }
                profile = withContext(Dispatchers.IO) { runCatching { store.read() }.getOrNull() }
                refresh(withContext(Dispatchers.IO) { VaultFolders.folders(context) })
                progress = null
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        })
    }
    progress?.let { (n, total) ->
        AlertDialog(onDismissRequest = {}, confirmButton = {}, title = {
            Text(stringResource(if (current.active) R.string.quick_restore else R.string.hidden_progress_hiding, n, total))
        }, text = { LinearProgressIndicator(Modifier.fillMaxWidth()) })
    }
    if (editing) {
        var selected by remember { mutableStateOf(current.folders) }
        val choices by produceState(emptyList<String>(), library, hidden) {
            value = withContext(Dispatchers.Default) {
                (library.map { it.relativePath }.filter { it.isNotBlank() && !it.startsWith('/') } +
                    hidden.filter { VaultPlain.isPlain(it) }.map { "/" + it.relativePath } +
                    current.folders).distinct().sorted()
            }
        }
        ModalBottomSheet(onDismissRequest = { editing = false }) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                TextButton(onClick = {
                    scope.launch {
                        val updated = QuickHideStore.Profile(selected)
                        val saved = withContext(Dispatchers.IO) { runCatching { store.save(updated) }.isSuccess }
                        if (saved) profile = updated else Toast.makeText(context, R.string.quick_failed, Toast.LENGTH_LONG).show()
                        editing = false
                    }
                }) { Text(stringResource(R.string.common_save)) }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                items(choices, key = { it }) { path ->
                    Row(Modifier.fillMaxWidth().clickable {
                        selected = if (path in selected) selected - path else selected + path
                    }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(path in selected, onCheckedChange = null)
                        val name = if (path.startsWith('/')) stringResource(R.string.main_hidden) + path else path
                        Text(name, Modifier.padding(start = 14.dp))
                    }
                }
            }
        }
    }
}
