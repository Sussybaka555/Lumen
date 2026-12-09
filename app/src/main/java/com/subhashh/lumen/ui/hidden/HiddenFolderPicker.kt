package com.subhashh.lumen.ui.hidden

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subhashh.lumen.R
import com.subhashh.lumen.data.vault.VaultFolders
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.theme.Lumen

/**
 * Choosing a folder inside Hidden: its own root ("Hidden"), a folder inside it, or a new one.
 * The folders are the ones in the private vault, by their path in it ("Trip 2024/"); the root is "".
 */
@Composable
fun HiddenFolderPicker(
    open: Boolean,
    title: String,
    /** The folders in the vault, by their path in it. */
    folders: List<String>,
    /** How many items each folder holds, by the same path; the root is "". */
    counts: Map<String, Int>,
    onPick: (String) -> Unit,
    /** A new folder, in the folder the picker was opened from. */
    onNewFolder: () -> Unit,
    onDismiss: () -> Unit,
) {
    // Added when it opens, not composed all along and switched on: Back goes to the newest
    // handler, and a viewer opened since (its own handlers) would otherwise take it (#24).
    if (open) BackHandler(onBack = onDismiss)
    AnimatedVisibility(visible = open, enter = fadeIn(tween(180)), exit = fadeOut(tween(180))) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Lumen.colors.scrim)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
    }
    AnimatedVisibility(
        visible = open,
        enter = slideInVertically(spring(dampingFactor = 1f, stiffness = 400f)) { it },
        exit = slideOutVertically(tween(220)) { it },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier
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
                        title,
                        color = text,
                        fontSize = 17.sp,
                        fontWeight = Lumen.type.emphasis,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    item {
                        FolderRow(
                            name = stringResource(R.string.main_hidden),
                            count = counts[""] ?: 0,
                            onClick = { onPick("") },
                        )
                    }
                    items(folders, key = { it }) { folder ->
                        FolderRow(
                            name = VaultFolders.name(folder),
                            count = counts[folder] ?: 0,
                            onClick = { onPick(folder) },
                        )
                    }
                    item {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp, vertical = 8.dp)
                                .clip(if (Lumen.material) Lumen.shapes.card else RoundedCornerShape(14.dp))
                                .background(Lumen.colors.cardRaised)
                                .clickable(onClick = onNewFolder)
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(secondary.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(LumenIcons.NewAlbum, null, tint = accent)
                            }
                            Spacer(Modifier.width(14.dp))
                            Text(
                                stringResource(R.string.main_hidden_new_folder),
                                color = text,
                                fontSize = 16.sp,
                                fontWeight = Lumen.type.emphasis,
                            )
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

/** One folder in the list: its name and how many items are in it. */
@Composable
private fun FolderRow(name: String, count: Int, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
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
            Icon(LumenIcons.Folder, null, tint = Lumen.colors.accent)
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(name, color = Lumen.colors.text, fontSize = 16.sp)
            Text(count.toString(), color = Lumen.colors.secondary, fontSize = 13.sp)
        }
    }
}
