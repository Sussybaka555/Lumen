package com.subhashh.lumen.ui.settings

import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.subhashh.lumen.R
import com.subhashh.lumen.data.HiddenMedia
import com.subhashh.lumen.data.ShizukuShell
import com.subhashh.lumen.data.vault.VaultPlain
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.theme.Lumen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Looks inside the two folders Android keeps from ordinary apps — `Android/media` and
 * `Android/data` — and moves a photo or video found there into Hidden.
 *
 * Both are only readable as the shell user, so every listing and every move goes through
 * [ShizukuShell]; without it the row that opens this sheet isn't shown at all. A picked file goes
 * into the vault by [VaultPlain.add], the same path "Hide" takes, so a failure leaves the original
 * exactly where it was.
 */
@Composable
fun ShizukuBrowser(open: Boolean, onDismiss: () -> Unit) {
    if (!open) return
    val library = androidx.lifecycle.viewmodel.compose.viewModel<com.subhashh.lumen.ui.library.LibraryViewModel>()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // The folders descended into, from a root down; empty means the two roots themselves.
    var trail by remember { mutableStateOf<List<File>>(emptyList()) }
    // Null while a listing is being read, so the sheet can say so rather than "nothing here".
    var entries by remember { mutableStateOf<List<ShizukuShell.BrowseEntry>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val here = trail.lastOrNull()
    val back = {
        if (trail.isEmpty()) onDismiss() else trail = trail.dropLast(1)
    }

    // One listing per folder, off the drawing thread: every step is a shell call.
    LaunchedEffect(trail) {
        entries = null
        entries = withContext(Dispatchers.IO) {
            if (here == null) {
                ShizukuShell.browsableRoots()
                    .filter { ShizukuShell.isFolder(it.absolutePath) == true }
                    .map { ShizukuShell.BrowseEntry(it.name, it, isFolder = true, size = 0L) }
            } else {
                // A folder the shell can't read shows as empty rather than "Reading…" forever.
                ShizukuShell.browse(here) ?: emptyList()
            }
        }
    }

    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize()) {
            // Tapping the dimmed area behind the sheet goes back a folder.
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Lumen.colors.scrim)
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = back),
            )
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.6f)
                    .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .background(Lumen.colors.sheet)
                    // Taps inside the sheet must not reach the dismissing scrim behind it.
                    .clickable(remember { MutableInteractionSource() }, indication = null) {}
                    .navigationBarsPadding(),
            ) {
                val accent = Lumen.colors.accent
                val text = Lumen.colors.text
                val secondary = Lumen.colors.secondary
                // Material's sheets carry a drag handle at the top.
                if (Lumen.material) {
                    Box(
                        Modifier
                            .padding(top = 12.dp)
                            .align(Alignment.CenterHorizontally)
                            .size(width = 32.dp, height = 4.dp)
                            .clip(CircleShape)
                            .background(secondary.copy(alpha = 0.4f)),
                    )
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    Text(
                        stringResource(R.string.common_cancel),
                        color = accent,
                        fontSize = 16.sp,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .clickable(onClick = onDismiss),
                    )
                    Text(
                        here?.name ?: stringResource(R.string.settings_shizuku_browse),
                        color = text,
                        fontSize = 17.sp,
                        fontWeight = Lumen.type.emphasis,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 56.dp),
                    )
                }
                val listed = entries
                LazyColumn(Modifier.fillMaxSize()) {
                    if (here != null) {
                        item {
                            BrowseRow(
                                name = stringResource(R.string.settings_shizuku_browse_up),
                                detail = null,
                                icon = LumenIcons.Back,
                                enabled = true,
                                onClick = { trail = trail.dropLast(1) },
                            )
                        }
                    }
                    when {
                        listed == null -> item {
                            Note(stringResource(R.string.settings_shizuku_browse_reading))
                        }
                        listed.isEmpty() -> item {
                            Note(stringResource(R.string.settings_shizuku_browse_empty))
                        }
                    }
                    items(listed ?: emptyList(), key = { it.file.absolutePath }) { entry ->
                        val media = !entry.isFolder && HiddenMedia.typeOf(entry.file) != null
                        val detail = when {
                            entry.isFolder -> null
                            media -> Formatter.formatShortFileSize(context, entry.size)
                            else -> stringResource(R.string.settings_shizuku_browse_not_media)
                        }
                        BrowseRow(
                            name = entry.name,
                            detail = detail,
                            icon = if (entry.isFolder) LumenIcons.Folder else LumenIcons.Import,
                            enabled = entry.isFolder || (media && !busy),
                            onClick = {
                                if (entry.isFolder) {
                                    trail = trail + entry.file
                                } else {
                                    scope.launch {
                                        busy = true
                                        val added = withContext(Dispatchers.IO) {
                                            val parent = entry.file.parentFile ?: return@withContext null
                                            val folder = VaultPlain.importFolders(context, listOf(parent)).single()
                                            VaultPlain.add(context, entry.file, folder = folder)
                                        }
                                        busy = false
                                        // A moved file is gone from this folder: take its row away.
                                        if (added != null) {
                                            entries = entries?.filterNot { it.file == entry.file }
                                            library.loadHidden()
                                        }
                                        val message = if (added != null) {
                                            context.getString(R.string.settings_shizuku_imported, entry.name)
                                        } else {
                                            context.getString(R.string.settings_shizuku_import_failed)
                                        }
                                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                        )
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

/** A line of plain text where the list would be: still reading, or nothing to show. */
@Composable
private fun Note(text: String) {
    Text(
        text,
        color = Lumen.colors.secondary,
        fontSize = 15.sp,
        modifier = Modifier.padding(horizontal = 28.dp, vertical = 12.dp),
    )
}

/** One line of the browser: an "up" step, a folder to go into, or a file to move into Hidden. */
@Composable
private fun BrowseRow(
    name: String,
    detail: String?,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Lumen.colors.secondary.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (enabled) Lumen.colors.accent else Lumen.colors.secondary,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(
                name,
                color = if (enabled) Lumen.colors.text else Lumen.colors.secondary,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) Text(detail, color = Lumen.colors.secondary, fontSize = 13.sp)
        }
    }
}
