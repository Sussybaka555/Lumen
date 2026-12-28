package com.subhashh.lumen.ui.hidden

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.unit.sp
import com.subhashh.lumen.ui.icons.LumenIcons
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
    val count = current.folders.size
    val selectedLabel = pluralStringResource(R.plurals.main_n_selected, count, count)
    var expanded by remember { mutableStateOf(false) }
    if (!editing && progress == null && !confirm) ModalBottomSheet(onDismissRequest = close, shape = Lumen.shapes.dialog, containerColor = vaultSurface()) {
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(label, style = Lumen.type.dialogTitle, color = colors.text)
                    Text(stringResource(R.string.quick_link), color = colors.secondary, fontSize = 14.sp)
                }
            }
            item {
                QuickGroup {
                    if (encrypted) Text(stringResource(R.string.quick_guard), Modifier.padding(16.dp), color = colors.text)
                    else Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.size(9.dp).background(if (current.active) colors.accent else colors.secondary, CircleShape))
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(stringResource(if (current.active) R.string.main_hidden else R.string.quick_visible),
                                color = colors.text, fontWeight = Lumen.type.strong)
                            Text(pluralStringResource(R.plurals.main_folders_selected, count, count),
                                color = colors.secondary, fontSize = 13.sp)
                        }
                        Switch(checked = current.active, onCheckedChange = { request() },
                            colors = SwitchDefaults.colors(checkedTrackColor = colors.accent, checkedThumbColor = colors.onAccent,
                                uncheckedTrackColor = colors.field, uncheckedThumbColor = colors.secondary,
                                uncheckedBorderColor = colors.secondary.copy(alpha = .3f)))
                    }
                }
            }
            item {
                QuickGroup {
                    if (!encrypted) {
                        QuickRow(LumenIcons.Folder, stringResource(R.string.quick_manage), selectedLabel) {
                            if (current.active) explain() else editing = true
                        }
                        HorizontalDivider(Modifier.padding(start = 52.dp), color = colors.text.copy(alpha = .06f))
                    }
                    QuickRow(LumenIcons.Lock, stringResource(R.string.quick_open), open = close)
                }
            }
            item {
                QuickRow(LumenIcons.Info, stringResource(R.string.quick_how), muted = true, expanded = expanded) {
                    expanded = !expanded
                }
                if (expanded) Text(stringResource(R.string.quick_detail), Modifier.padding(horizontal = 16.dp),
                    color = colors.secondary, fontSize = 13.sp)
            }
        }
    }
    if (confirm) AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(), onDismissRequest = { confirm = false },
        title = { Text(action, color = colors.text) },
        text = { Text(pluralStringResource(R.plurals.main_folders_selected, count, count), color = colors.text) },
        dismissButton = { VaultButton(onClick = { confirm = false }) { Text(stringResource(R.string.common_cancel), color = colors.text) } },
        confirmButton = { VaultButton(onClick = {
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
        AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(), onDismissRequest = {}, confirmButton = {}, title = {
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
        ModalBottomSheet(onDismissRequest = { editing = false }, shape = Lumen.shapes.dialog, containerColor = vaultSurface()) {
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f), color = colors.text)
                VaultButton(onClick = {
                    scope.launch {
                        val updated = runCatching { store.update(current, selected) }.getOrNull()
                        if (updated != null) profile = updated else Toast.makeText(context, R.string.quick_failed, Toast.LENGTH_LONG).show()
                        editing = false
                    }
                }) { Text(stringResource(R.string.common_save), color = colors.text) }
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                items(choices, key = { it }) { path ->
                    Row(Modifier.fillMaxWidth().vaultCard().clickable {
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
private fun QuickGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(Lumen.shapes.card).background(Lumen.colors.card)
        .border(1.dp, Color.White.copy(.1f), Lumen.shapes.card), content = content)
}

@Composable
private fun QuickRow(
    icon: ImageVector,
    label: String,
    detail: String? = null,
    muted: Boolean = false,
    expanded: Boolean = false,
    open: () -> Unit,
) {
    val colors = Lumen.colors
    Row(Modifier.fillMaxWidth().vaultCard().clickable(onClick = open).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = colors.secondary)
        Text(label, Modifier.weight(1f), color = if (muted) colors.secondary else colors.text,
            fontSize = if (muted) 14.sp else 16.sp)
        if (detail != null) Text(detail, color = colors.secondary, fontSize = 13.sp)
        Icon(LumenIcons.Chevron, contentDescription = null,
            modifier = Modifier.size(18.dp).rotate(if (expanded) -90f else 180f), tint = colors.secondary)
    }
}

@Composable
internal fun QuickLink(open: () -> Unit) {
    val colors = Lumen.colors
    Box(Modifier.padding(vertical = 8.dp)) {
        QuickGroup {
            Row(Modifier.fillMaxWidth().vaultCard().clickable(onClick = open).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(LumenIcons.Hide, contentDescription = null, tint = colors.accent)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.quick_hide), color = colors.text, fontWeight = Lumen.type.strong)
                    Text(stringResource(R.string.quick_link), color = colors.secondary, fontSize = 13.sp)
                }
                Icon(LumenIcons.Chevron, contentDescription = null, modifier = Modifier.size(18.dp).rotate(180f), tint = colors.secondary)
            }
        }
    }
}
