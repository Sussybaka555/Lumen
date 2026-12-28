package com.subhashh.lumen.ui.hidden

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.subhashh.lumen.R
import com.subhashh.lumen.ai.ModelDownloads
import com.subhashh.lumen.ai.OcrModel
import com.subhashh.lumen.data.HiddenFaceStore.Companion.guarded
import com.subhashh.lumen.data.HiddenIndex
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.ui.theme.LocalGlassColors
import com.subhashh.lumen.ui.theme.Lumen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal object PrivateChanges {
    var revision by mutableIntStateOf(0)
}

@Composable
internal fun vaultSurface() = if (Lumen.material) MaterialTheme.colorScheme.surfaceContainerHigh
    else LocalGlassColors.current.fallbackTint.copy(alpha = .96f)

@Composable
internal fun Modifier.vaultCard(): Modifier {
    val shape = if (Lumen.material) RoundedCornerShape(24.dp) else Lumen.shapes.card
    val base = clip(shape).background(if (Lumen.material) MaterialTheme.colorScheme.surfaceContainer else LocalGlassColors.current.fallbackTint.copy(alpha = .88f))
    return if (Lumen.material) base else base.border(1.dp, Color.White.copy(.1f), shape)
}

@Composable
internal fun VaultButton(onClick: () -> Unit, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled, shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = if (Lumen.material)
            MaterialTheme.colorScheme.primaryContainer else Lumen.colors.field),
        border = if (Lumen.material) null else BorderStroke(1.dp, Color.White.copy(.1f)), content = content)
}

@Composable
internal fun VaultNotes(id: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val saved by produceState<Pair<String, String>?>(null, id, PrivateChanges.revision) {
        value = withContext(Dispatchers.IO) { guarded { HiddenIndex(context).use { it.notes()[id] ?: ("" to "") } } }
    }
    val entry = saved ?: return
    var editing by remember(id) { mutableStateOf(false) }
    var tags by remember(id, entry) { mutableStateOf(entry.first) }
    var note by remember(id, entry) { mutableStateOf(entry.second) }
    var failed by remember(id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().vaultCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (editing) {
            OutlinedTextField(tags, { tags = it.take(256) }, shape = Lumen.shapes.card,
                label = { Text(stringResource(R.string.private_tags), color = Lumen.colors.secondary) })
            OutlinedTextField(note, { note = it.take(4096) }, shape = Lumen.shapes.card,
                label = { Text(stringResource(R.string.private_note), color = Lumen.colors.secondary) })
            if (failed) Text(stringResource(R.string.private_error), color = Lumen.colors.text)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                VaultButton(onClick = { tags = entry.first; note = entry.second; editing = false }) {
                    Text(stringResource(R.string.common_cancel), color = Lumen.colors.text)
                }
                VaultButton(onClick = {
                    scope.launch {
                        failed = withContext(Dispatchers.IO) { guarded { HiddenIndex(context).use { it.save(id, tags, note) } } == null }
                        if (!failed) { PrivateChanges.revision++; editing = false }
                    }
                }) { Text(stringResource(R.string.common_save), color = Lumen.colors.text) }
            }
        } else {
            if (entry.first.isNotBlank()) Text(entry.first, color = Lumen.colors.accent)
            if (entry.second.isNotBlank()) Text(entry.second, color = Lumen.colors.text)
            VaultButton(onClick = { editing = true }) { Text(stringResource(R.string.private_edit), color = Lumen.colors.text) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrivateScan(items: List<MediaItem>) {
    val context = LocalContext.current
    var running by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0 to 0) }
    var result by remember { mutableStateOf<Int?>(null) }
    val packs by produceState(0, items) {
        value = withContext(Dispatchers.IO) {
            (if (ModelDownloads.installed(context) != null) 1 else 0) + (if (OcrModel.installed(context)) 2 else 0)
        }
    }
    LaunchedEffect(packs, items) {
        if (!running && !clearing && packs != 0 && progress.second == 0) {
            val saved = withContext(Dispatchers.IO) {
                guarded { HiddenIndex(context).use { it.completed(items) } } ?: 0
            }
            if (!running && !clearing && saved > 0) progress = saved to items.count { !it.isVideo }
        }
    }
    LaunchedEffect(running, clearing) {
        if (!running && !clearing) return@LaunchedEffect
        result = withContext(Dispatchers.IO) {
            guarded {
                HiddenIndex(context).use { index ->
                    if (clearing) { index.clear(); -3 }
                    else index.scan(items) { done, total -> progress = done to total }
                }
            } ?: -2
        }
        PrivateChanges.revision++
        running = false
        clearing = false
    }
    Column(Modifier.fillMaxWidth().vaultCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.private_title), color = Lumen.colors.text, style = Lumen.type.sectionTitle)
        Text(stringResource(listOf(R.string.private_install, R.string.private_visual, R.string.private_ocr,
            R.string.private_both)[packs]), color = Lumen.colors.secondary)
        val (done, total) = progress
        if (total > 0) {
            LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.private_count, done, total), color = Lumen.colors.text)
        }
        if (!running && total > done && result == null) {
            Text(stringResource(R.string.index_title_paused), color = Lumen.colors.secondary)
        }
        result?.let {
            Text(when (it) {
                -3 -> stringResource(R.string.private_cleared)
                -2 -> stringResource(R.string.private_error)
                -1 -> stringResource(R.string.private_install)
                else -> stringResource(R.string.private_done, it)
            }, color = Lumen.colors.secondary)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            VaultButton(enabled = packs != 0 && !clearing && items.any { !it.isVideo }, onClick = {
                result = null
                if (!running && total == done) progress = 0 to items.count { !it.isVideo }
                running = !running
                if (!running) PrivateChanges.revision++
            }) {
                Text(stringResource(if (running) R.string.backup_pause else if (total > done) R.string.backup_resume
                    else R.string.private_scan), color = Lumen.colors.text)
            }
            VaultButton(enabled = !running && !clearing, onClick = { progress = 0 to 0; clearing = true }) {
                Text(stringResource(R.string.private_clear), color = Lumen.colors.text)
            }
        }
    }
}
