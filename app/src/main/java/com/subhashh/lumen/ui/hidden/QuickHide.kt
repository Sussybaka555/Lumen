package com.subhashh.lumen.ui.hidden

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import com.subhashh.lumen.ui.theme.Lumen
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
    close: () -> Unit,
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
        if (profile == null) {
            Toast.makeText(context, R.string.quick_failed, Toast.LENGTH_LONG).show()
            close()
        }
    }
    val current = profile ?: return
    fun explain() {
        Toast.makeText(context, R.string.quick_active, Toast.LENGTH_LONG).show()
    }
    val colors = Lumen.colors
    var confirm by remember { mutableStateOf(false) }
    val action = stringResource(if (current.active) R.string.quick_restore_now else R.string.quick_hide_now)
    fun request() {
        if (needsAllFiles()) return
        if (current.folders.isEmpty()) editing = true else confirm = true
    }
    if (!editing && progress == null && !confirm) ModalBottomSheet(onDismissRequest = close, containerColor = colors.sheet) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text(label, style = Lumen.type.dialogTitle, color = colors.text) }
            item { Text(stringResource(R.string.quick_detail), color = colors.secondary) }
            item {
                Column(Modifier.fillMaxWidth().background(colors.card, Lumen.shapes.card).padding(16.dp)) {
                    if (encrypted) Text(stringResource(R.string.quick_guard), color = colors.text)
                    else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(if (current.active) R.string.main_hidden else R.string.quick_visible),
                                Modifier.background(colors.field, CircleShape).padding(10.dp), color = colors.text)
                            Spacer(Modifier.weight(1f))
                            Switch(current.active, onCheckedChange = { request() })
                        }
                        TextButton(onClick = { if (current.active) explain() else editing = true }) {
                            Text(stringResource(R.string.quick_manage, current.folders.size), color = colors.text)
                        }
                        Button(onClick = { request() }) { Text(action, color = MaterialTheme.colorScheme.onPrimary) }
                    }
                }
            }
            item { TextButton(onClick = close) { Text(stringResource(R.string.quick_open), color = colors.text) } }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(action, color = colors.text) },
        text = { Text(stringResource(R.string.quick_manage, current.folders.size), color = colors.text) },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.common_cancel), color = colors.text) } },
        confirmButton = { TextButton(onClick = {
            confirm = false
            scope.launch {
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
        }) { Text(action, color = colors.text) } })
    progress?.let { (n, total) ->
        AlertDialog(onDismissRequest = {}, confirmButton = {}, title = {
            Text(stringResource(if (current.active) R.string.quick_restore else R.string.hidden_progress_hiding, n, total), color = colors.text)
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
        val counts = remember(library, hidden) {
            library.groupingBy { it.relativePath }.eachCount() +
                hidden.groupingBy { "/" + it.relativePath }.eachCount()
        }
        ModalBottomSheet(onDismissRequest = { editing = false }) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = colors.text)
                TextButton(onClick = {
                    scope.launch {
                        val updated = runCatching { store.update(current, selected) }.getOrNull()
                        if (updated != null) profile = updated else Toast.makeText(context, R.string.quick_failed, Toast.LENGTH_LONG).show()
                        editing = false
                    }
                }) { Text(stringResource(R.string.common_save), color = colors.text) }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                items(choices, key = { it }) { path ->
                    Row(Modifier.fillMaxWidth().clickable {
                        selected = if (path in selected) selected - path else selected + path
                    }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(path in selected, onCheckedChange = null)
                        val name = if (path.startsWith('/')) stringResource(R.string.main_hidden) + path else path
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(name.trimEnd('/').substringAfterLast('/') + " · " + (counts[path] ?: 0), color = colors.text, fontWeight = Lumen.type.strong)
                            Text(name, color = colors.secondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun QuickLink(open: () -> Unit) {
    val colors = Lumen.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).background(colors.card, Lumen.shapes.card)
        .border(1.dp, Color.White.copy(.06f), Lumen.shapes.card).clickable(onClick = open).padding(16.dp)) {
        Text(stringResource(R.string.quick_hide) + "  ›", color = colors.text, fontWeight = Lumen.type.strong)
        Text(stringResource(R.string.quick_link), color = colors.secondary)
    }
}
