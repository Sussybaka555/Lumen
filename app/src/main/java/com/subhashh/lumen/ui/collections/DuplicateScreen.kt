package com.subhashh.lumen.ui.collections

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.subhashh.lumen.R
import com.subhashh.lumen.data.DuplicateFinder
import com.subhashh.lumen.data.DuplicateGroup
import com.subhashh.lumen.data.GridThumbnail
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.ui.components.Spinner
import com.subhashh.lumen.ui.components.pressable
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.images.ImageKeys
import com.subhashh.lumen.ui.images.version
import com.subhashh.lumen.ui.theme.Lumen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Thumbnail decode size for the small squares in a duplicate card. */
private const val ThumbPx = 192

/** The square the thumbnail is drawn in. */
private val ThumbSize: Dp = 68.dp

/**
 * Duplicates & Similar: every group of copies [DuplicateFinder] found in [library], newest first.
 * The screen only proposes; nothing is removed here — "Keep" and "Keep Selected" hand the copies
 * to the user's trash through [onTrash], which asks Android first.
 */
@Composable
fun DuplicateScreen(
    library: List<MediaItem>,
    onBack: () -> Unit,
    onTrash: (List<MediaItem>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = Lumen.colors
    // null while the scan runs: hashing a library takes a moment, so the page opens at once.
    var groups by remember(library) { mutableStateOf<List<DuplicateGroup>?>(null) }
    // Per group, the copies the user tapped to keep. Kept across a rotation by the group's id.
    val selection = remember { mutableStateMapOf<String, Set<Long>>() }

    // How far the scan has got, for the text under the spinner. 0 of 0 until it starts.
    var progress by remember(library) { mutableStateOf(0 to 0) }
    var deleted by remember(library) { mutableIntStateOf(0) }

    BackHandler(onBack = onBack)
    LaunchedEffect(library) {
        // Hashing and thumbnail decoding: blocking, so off the main thread.
        groups = withContext(Dispatchers.Default) {
            DuplicateFinder.find(context, library) { done, total -> progress = done to total }
        }
    }

    Column(modifier.fillMaxSize().background(colors.groupedPage)) {
        TopBar(onBack = onBack, onKeepAll = onBack, removed = deleted)
        val found = groups
        when {
            found == null -> Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Spinner(color = colors.accent)
                Spacer(Modifier.height(14.dp))
                val (done, total) = progress
                Text(
                    if (total > 0) {
                        stringResource(R.string.dup_scanning, done, total)
                    } else {
                        stringResource(R.string.dup_scanning_wait)
                    },
                    color = colors.secondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
            }

            found.isEmpty() -> EmptyState()

            else -> {
                val exact = found.filter { it.kind == DuplicateGroup.Kind.Exact }
                val similar = found.filter { it.kind == DuplicateGroup.Kind.Similar }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (exact.isNotEmpty()) {
                        item(key = "exact-header") {
                            SectionHeader(stringResource(R.string.dup_exact), exact.sumOf { it.items.size } - exact.size)
                        }
                        items(exact, key = { "exact-${it.id}" }) { group ->
                            DuplicateCard(
                                group = group,
                                selected = selection[group.id].orEmpty(),
                                onToggle = { id -> selection[group.id] = toggle(selection[group.id].orEmpty(), id) },
                                onKeepBest = {
                                    val extra = group.items.filterNot { it.id == group.best.id }
                                    deleted += extra.size
                                    onTrash(extra)
                                },
                                onKeepSelected = {
                                    val keep = selection[group.id].orEmpty()
                                    onTrash(group.items.filterNot { it.id in keep }.also { deleted += it.size })
                                },
                            )
                        }
                    }
                    if (similar.isNotEmpty()) {
                        item(key = "similar-header") {
                            SectionHeader(stringResource(R.string.dup_similar), similar.sumOf { it.items.size } - similar.size)
                        }
                        items(similar, key = { "similar-${it.id}" }) { group ->
                            DuplicateCard(
                                group = group,
                                selected = selection[group.id].orEmpty(),
                                onToggle = { id -> selection[group.id] = toggle(selection[group.id].orEmpty(), id) },
                                onKeepBest = {
                                    val extra = group.items.filterNot { it.id == group.best.id }
                                    deleted += extra.size
                                    onTrash(extra)
                                },
                                onKeepSelected = {
                                    val keep = selection[group.id].orEmpty()
                                    onTrash(group.items.filterNot { it.id in keep }.also { deleted += it.size })
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Adds [id] when it isn't in [current], takes it out when it is. */
private fun toggle(current: Set<Long>, id: Long): Set<Long> =
    if (id in current) current - id else current + id

/**
 * Back, the title, and "Keep All" — which keeps everything by simply leaving the page. The count
 * beside each section header is how many files are a copy, the space each could free.
 */
@Composable
private fun TopBar(onBack: () -> Unit, onKeepAll: () -> Unit, removed: Int) {
    val colors = Lumen.colors
    Row(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).pressable(onBack, shape = CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(LumenIcons.Back, contentDescription = null, tint = colors.text, modifier = Modifier.size(22.dp))
        }
        Text(
            stringResource(R.string.dup_title),
            style = Lumen.type.dialogTitle,
            color = colors.text,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
        if (removed > 0) {
            // What has already gone to the trash this visit, so a long clean-up shows its progress.
            Text(
                stringResource(R.string.dup_deleted, removed),
                color = colors.secondary,
                fontSize = 13.sp,
                maxLines = 1,
                modifier = Modifier.padding(end = 12.dp),
            )
        }
        // Keep everything: nothing to remove, so this just closes the page. Trash is only the
        // groups' own buttons' business.
        Text(
            stringResource(R.string.dup_keep_all),
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = colors.accent,
            modifier = Modifier.pressable(onKeepAll, shape = Lumen.shapes.button).padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun SectionHeader(title: String, copies: Int) {
    val colors = Lumen.colors
    Row(
        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 10.dp, bottom = 2.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(title, style = Lumen.type.sectionTitle, color = colors.text, modifier = Modifier.weight(1f))
        if (copies > 0) {
            Text("$copies", fontSize = 13.sp, color = colors.secondary, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

/** One group: its copies (up to three, with their resolutions), then the two ways to keep. */
@Composable
private fun DuplicateCard(
    group: DuplicateGroup,
    selected: Set<Long>,
    onToggle: (Long) -> Unit,
    onKeepBest: () -> Unit,
    onKeepSelected: () -> Unit,
) {
    val colors = Lumen.colors
    Column(
        Modifier
            .fillMaxWidth()
            .clip(Lumen.shapes.card)
            .background(colors.card)
            .padding(14.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            group.items.take(3).forEach { item ->
                ThumbCell(
                    item = item,
                    isBest = item.id == group.best.id,
                    selected = item.id in selected,
                    onClick = { onToggle(item.id) },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupAction(
                label = stringResource(R.string.dup_keep_best),
                enabled = true,
                onClick = onKeepBest,
            )
            GroupAction(
                label = stringResource(R.string.dup_keep_selected),
                enabled = selected.isNotEmpty(),
                onClick = onKeepSelected,
            )
            Spacer(Modifier.weight(1f))
            Text(
                // The files this group is about, not the space: the size is Android's to tell.
                stringResource(R.string.dup_resolution, group.best.width, group.best.height),
                fontSize = 11.sp,
                color = colors.secondary,
                maxLines = 1,
            )
        }
    }
}

/** "Keep Best" / "Keep Selected": small, rounded, and quiet until there's something to do. */
@Composable
private fun GroupAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = Lumen.colors
    Text(
        label,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = if (enabled) colors.accent else colors.secondary.copy(alpha = 0.6f),
        modifier = Modifier
            .clip(Lumen.shapes.button)
            .background(if (enabled) colors.accent.copy(alpha = 0.12f) else colors.field.copy(alpha = 0.5f))
            .pressable(onClick, enabled = enabled, pressedScale = 0.94f, shape = Lumen.shapes.button)
            .padding(horizontal = 12.dp, vertical = 7.dp),
    )
}

/**
 * One copy: its picture, and under it the resolution. The best copy wears a badge; tapping any
 * of them includes it in the group's selection instead.
 */
@Composable
private fun ThumbCell(item: MediaItem, isBest: Boolean, selected: Boolean, onClick: () -> Unit) {
    val colors = Lumen.colors
    val context = LocalContext.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(ThumbSize)
                .pressable(onClick, pressedScale = 0.94f, shape = Lumen.shapes.cover),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(Lumen.shapes.cover)
                    .background(colors.field)
                    .then(
                        if (selected) Modifier.border(2.dp, colors.accent, Lumen.shapes.cover) else Modifier,
                    ),
            ) {
                AsyncImage(
                    model = remember(item.version, ThumbPx) {
                        ImageRequest.Builder(context)
                            .data(GridThumbnail(item, ThumbPx))
                            .size(ThumbPx, ThumbPx)
                            .memoryCacheKey(ImageKeys.thumb(item, ThumbPx))
                            .build()
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (isBest) {
                Text(
                    stringResource(R.string.dup_best_badge),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onAccent,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.accent)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                )
            }
            if (selected) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(colors.accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(LumenIcons.Check, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(12.dp))
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.dup_resolution, item.width, item.height),
            fontSize = 10.sp,
            color = colors.secondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(ThumbSize),
        )
        val sizeText = remember(item.size) { Formatter.formatShortFileSize(context, item.size) }
        Text(
            sizeText,
            fontSize = 10.sp,
            color = colors.secondary,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(ThumbSize),
        )
    }
}

@Composable
private fun EmptyState() {
    val colors = Lumen.colors
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(LumenIcons.Check, contentDescription = null, tint = colors.positive, modifier = Modifier.size(34.dp))
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.dup_none),
                style = Lumen.type.sectionTitle,
                color = colors.text,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.dup_none_detail),
                fontSize = 15.sp,
                color = colors.secondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}
