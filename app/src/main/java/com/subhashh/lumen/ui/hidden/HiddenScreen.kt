package com.subhashh.lumen.ui.hidden

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.LocalDensity
import com.subhashh.lumen.ui.library.ColumnSteps
import com.subhashh.lumen.ui.components.pinchColumns
import com.subhashh.lumen.ui.selection.dragToSelect
import com.kyant.backdrop.Backdrop
import com.subhashh.lumen.ui.components.Spinner
import com.subhashh.lumen.ui.components.glass
import com.subhashh.lumen.ui.components.isWideWindow
import com.subhashh.lumen.ui.components.materialSurface
import com.subhashh.lumen.ui.theme.LocalGlassColors
import com.subhashh.lumen.ui.theme.Lumen
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
import com.subhashh.lumen.data.vault.VaultPlain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.subhashh.lumen.R
import com.subhashh.lumen.data.CollectionKeys
import com.subhashh.lumen.data.GridThumbnail
import com.subhashh.lumen.data.HiddenMedia
import com.subhashh.lumen.data.HiddenPerson
import com.subhashh.lumen.data.MediaCollection
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.vault.VaultFolders
import com.subhashh.lumen.ui.collections.AlbumCard
import com.subhashh.lumen.ui.collections.ScreenTitle
import com.subhashh.lumen.ui.collections.rememberAlbumGridGestures
import com.subhashh.lumen.ui.components.pressable
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.images.ImageKeys
import com.subhashh.lumen.ui.images.version

/** A folder in Hidden: hidden as a whole, or a normal folder holding some hidden files. */
@Immutable
data class HiddenFolder(val collection: MediaCollection, val wholeFolder: Boolean)

/**
 * Groups hidden items by folder, most recently changed first. Touches the disk: call off the main thread.
 * [vaultFolders] are the folders of the private vault ("Trip 2024/"; "" is its root): the ones with
 * nothing in them are still listed, so a folder doesn't vanish when its last photo leaves.
 */
fun hiddenFolders(items: List<MediaItem>, vaultFolders: List<String> = emptyList()): List<HiddenFolder> {
    val groups = items.groupBy { it.bucketId }
        .map { (bucketId, folderItems) ->
            val folder = HiddenMedia.file(folderItems.last())?.parentFile
            HiddenFolder(
                collection = MediaCollection(
                    key = CollectionKeys.hiddenFolder(bucketId),
                    title = folderItems.last().bucketName,
                    cover = folderItems.last(),
                    count = folderItems.size,
                ),
                wholeFolder = folder != null && HiddenMedia.isHiddenFolder(folder),
            )
        }
    val known = groups.mapTo(HashSet()) { it.collection.key }
    val empty = vaultFolders.mapNotNull { folder ->
        val key = CollectionKeys.hiddenFolder(VaultFolders.bucketId(folder))
        if (key in known) null
        else HiddenFolder(
            collection = MediaCollection(
                key = key,
                title = VaultFolders.name(folder),
                cover = null,
                count = 0,
            ),
            wholeFolder = false,
        )
    }
    return (groups + empty).sortedByDescending { it.collection.cover?.takenAt ?: 0L }
}

/** View modes inside the Hidden vault. */
enum class HiddenTab { Media, Folders, People }

/**
 * Hidden's top level: Media, Folders, and isolated People views, plus a floating `+` button to
 * hide visible photos/videos directly into the vault. [folders] is null while the storage scan runs.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HiddenScreen(
    folders: List<HiddenFolder>?,
    gridState: LazyGridState,
    mediaGrid: LazyGridState,
    peopleGrid: LazyGridState,
    mediaColumns: Int,
    onMediaColumnsChange: (Int) -> Unit,
    onOrganized: (List<String>) -> Unit,
    contentPadding: PaddingValues,
    onOpen: (key: String) -> Unit,
    /** "Hidden", or the selection count while selecting. */
    title: String,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    /** Selected folder keys while selecting; null when not in selection mode. */
    selection: Set<String>?,
    onSelectionChange: (Set<String>?) -> Unit,
    /** A new folder inside Hidden. */
    onNewFolder: () -> Unit = {},
    /** Encrypt Hidden is on: loading means unlocking the vault, and says so. */
    encrypted: Boolean = false,
    items: List<MediaItem> = emptyList(),
    mediaSelection: Set<Long>? = null,
    onMediaSelectionChange: (Set<Long>?) -> Unit = {},
    onOpenMedia: (Int) -> Unit = {},
    hiddenPeople: List<Pair<HiddenPerson, MediaItem>> = emptyList(),
    hiddenFavoriteIds: Set<Long> = emptySet(),
    onOpenPerson: (Long) -> Unit = {},
    onAddMedia: () -> Unit = {},
    activeTab: HiddenTab = HiddenTab.Folders,
    onTabChange: (HiddenTab) -> Unit = {},
    navBottom: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val lumenColors = Lumen.colors
    val shown = com.subhashh.lumen.ui.components.scaledColumns(mediaColumns)
    val width = com.subhashh.lumen.ui.components.pageWidth() - 32.dp
    val density = LocalDensity.current
    val bucket = ImageKeys.thumbBucket(with(density) { width.roundToPx() } / shown)
    val dragging = remember { booleanArrayOf(false) }
    val context = LocalContext.current
    val favCount = remember(items, hiddenFavoriteIds) { items.count { it.id in hiddenFavoriteIds } }
    val shotCount = remember(items) { items.count { it.relativePath.contains("screenshot", ignoreCase = true) || it.name.contains("screenshot", ignoreCase = true) } }
    val videoCount = remember(items) { items.count { it.isVideo } }
    // Grid order: title, switcher spacer, utilities, then the folders.
    val gestures = rememberAlbumGridGestures(
        gridState = gridState,
        keys = { listOf<String?>(null, null, null) + folders.orEmpty().map { it.collection.key } },
        columns = columns,
        onColumnsChange = onColumnsChange,
        selection = selection,
        onSelectionChange = onSelectionChange,
        contentPadding = contentPadding,
    )
    Box(modifier.fillMaxSize()) {
        when {
            folders == null -> Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (encrypted) {
                    UnlockingVault()
                    Spacer(Modifier.height(18.dp))
                    Text(stringResource(R.string.hidden_unlocking_vault), color = colors.onBackground, fontSize = 16.sp, fontWeight = Lumen.type.emphasis)
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.hidden_unlocking_vault_detail), color = colors.onBackground.copy(alpha = 0.55f), fontSize = 13.sp)
                } else {
                    Spinner(Modifier.size(if (Lumen.material) 40.dp else 28.dp), strokeWidth = 2.5.dp)
                    Spacer(Modifier.height(14.dp))
                    Text(stringResource(R.string.hidden_scanning), color = colors.onBackground.copy(alpha = 0.6f), fontSize = 15.sp)
                }
            }
            activeTab == HiddenTab.Folders -> {
                if (folders.isEmpty()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                            .padding(horizontal = 16.dp),
                    ) {
                        ScreenTitle(title)
                        Spacer(Modifier.height(52.dp))
                        HiddenUtilitiesRow(
                            favorites = favCount,
                            screenshots = shotCount,
                            videos = videoCount,
                            onOpen = onOpen,
                        )
                        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    stringResource(R.string.hidden_empty),
                                    color = colors.onBackground.copy(alpha = 0.6f),
                                    fontSize = 15.sp,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(18.dp))
                                Text(
                                    stringResource(R.string.main_hidden_new_folder),
                                    color = colors.onBackground,
                                    fontSize = 15.sp,
                                    fontWeight = Lumen.type.emphasis,
                                    modifier = Modifier.clickable(onClick = onNewFolder),
                                )
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(com.subhashh.lumen.ui.components.scaledColumns(columns)),
                        state = gridState,
                        contentPadding = contentPadding,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp)
                            .then(gestures.modifier),
                    ) {
                        item(contentType = 0, span = { GridItemSpan(maxLineSpan) }) { ScreenTitle(title) }
                        item(contentType = 0, span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(48.dp)) }
                        item(contentType = 0, span = { GridItemSpan(maxLineSpan) }) {
                            HiddenUtilitiesRow(
                                favorites = favCount,
                                screenshots = shotCount,
                                videos = videoCount,
                                onOpen = onOpen,
                            )
                        }
                        items(folders, contentType = { 1 }, key = { it.collection.key }) { folder ->
                            val n = folder.collection.count
                            AlbumCard(
                                collection = folder.collection,
                                selected = selection?.let { folder.collection.key in it },
                                onClick = { gestures.click(folder.collection.key) { onOpen(folder.collection.key) } },
                                subtitle = if (folder.wholeFolder) stringResource(R.string.hidden_folder_count, n) else pluralStringResource(R.plurals.hidden_file_count, n, n),
                            )
                        }
                        // A folder of one's own, to put photos in.
                        item {
                            NewFolderCard(onClick = onNewFolder)
                        }
                    }
                }
            }
            activeTab == HiddenTab.Media -> {
                if (items.isEmpty()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                            .padding(horizontal = 16.dp),
                    ) {
                        ScreenTitle(title)
                        Spacer(Modifier.height(52.dp))
                        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                            Text(
                                stringResource(R.string.hidden_empty),
                                color = colors.onBackground.copy(alpha = 0.6f),
                                fontSize = 15.sp,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(shown),
                        state = mediaGrid,
                        contentPadding = contentPadding,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .pinchColumns(ColumnSteps, mediaColumns, onMediaColumnsChange)
                            .dragToSelect(
                                gridState = mediaGrid,
                                ids = { listOf<Long?>(null, null) + items.map { it.id } },
                                selection = { mediaSelection.orEmpty() },
                                onSelectionChange = { onMediaSelectionChange(it.ifEmpty { null }) },
                                onStart = { dragging[0] = true },
                                onEnd = { dragging[0] = false },
                                edgeTop = with(density) { contentPadding.calculateTopPadding().toPx() },
                                edgeBottom = with(density) { contentPadding.calculateBottomPadding().toPx() },
                            )
                            .padding(horizontal = 16.dp),
                    ) {
                        item(contentType = 0, span = { GridItemSpan(maxLineSpan) }) { ScreenTitle(title) }
                        item(contentType = 0, span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(54.dp)) }
                        itemsIndexed(items, contentType = { _, _ -> 1 }, key = { _, item -> item.uri.toString() }) { index, item ->
                            val selected = mediaSelection?.let { item.id in it } == true
                            Box(
                                Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(lumenColors.field)
                                    .then(if (selected) Modifier.border(2.5.dp, lumenColors.accent, RoundedCornerShape(4.dp)) else Modifier)
                                    .clickable(
                                        onClick = click@{
                                            if (dragging[0]) return@click
                                            val sel = mediaSelection
                                            if (sel != null) {
                                                val next = if (item.id in sel) sel - item.id else sel + item.id
                                                onMediaSelectionChange(next.ifEmpty { null })
                                            } else {
                                                onOpenMedia(index)
                                            }
                                        },
                                    ),
                            ) {
                                AsyncImage(
                                    model = remember(item.uri, item.version, bucket) {
                                        ImageRequest.Builder(context)
                                            .data(GridThumbnail(item, bucket))
                                            .size(bucket, bucket)
                                            .memoryCacheKey(ImageKeys.thumb(item, bucket))
                                            .build()
                                    },
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                if (selected) {
                                    Box(
                                        Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(5.dp)
                                            .size(20.dp)
                                            .clip(CircleShape)
                                            .background(lumenColors.accent),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            LumenIcons.Check,
                                            contentDescription = null,
                                            tint = lumenColors.onAccent,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                if (hiddenPeople.isEmpty()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                            .padding(horizontal = 16.dp),
                    ) {
                        ScreenTitle(title)
                        Spacer(Modifier.height(52.dp))
                        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                            Text(
                                stringResource(R.string.hidden_people_empty),
                                color = colors.onBackground.copy(alpha = 0.6f),
                                fontSize = 15.sp,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(shown),
                        state = peopleGrid,
                        contentPadding = contentPadding,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .pinchColumns(ColumnSteps, mediaColumns, onMediaColumnsChange)
                            .padding(horizontal = 16.dp),
                    ) {
                        item(contentType = 0, span = { GridItemSpan(maxLineSpan) }) { ScreenTitle(title) }
                        item(contentType = 0, span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(48.dp)) }
                        items(hiddenPeople, contentType = { 1 }, key = { it.first.id }) { (person, cover) ->
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .pressable({ onOpenPerson(person.id) }, pressedScale = 0.96f, shape = RoundedCornerShape(16.dp))
                                    .padding(4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                AsyncImage(
                                    model = remember(cover.uri, cover.version, bucket) {
                                        ImageRequest.Builder(context)
                                            .data(GridThumbnail(cover, bucket))
                                            .size(bucket, bucket)
                                            .memoryCacheKey(ImageKeys.thumb(cover, bucket))
                                            .build()
                                    },
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .clip(CircleShape)
                                        .background(lumenColors.field),
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    person.name ?: stringResource(R.string.main_unnamed_person),
                                    color = lumenColors.text,
                                    fontSize = 13.sp,
                                    fontWeight = Lumen.type.emphasis,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    pluralStringResource(R.plurals.main_person_photo_count, person.mediaIds.size, person.mediaIds.size),
                                    color = lumenColors.secondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        // These controls are inside the scaffold recording and must never sample it.
        if (folders != null) {
            HiddenTabSwitcher(
                active = activeTab,
                onSelect = onTabChange,
                onOrganized = if (selection == null && mediaSelection == null) onOrganized else null,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = contentPadding.calculateTopPadding() + 52.dp, start = 16.dp, end = 16.dp),
            )
        }
        if (folders != null && selection == null && mediaSelection == null) {
            HiddenAddFab(
                backdrop = null,
                onClick = onAddMedia,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(hiddenFabPadding(navBottom, isWideWindow())),
            )
        }
    }
}

/** Compact vault-scoped Utilities strip (Favorites, Screenshots, Videos) inside Hidden. */
@Composable
private fun HiddenUtilitiesRow(
    favorites: Int,
    screenshots: Int,
    videos: Int,
    onOpen: (String) -> Unit,
) {
    val colors = Lumen.colors
    val items = listOf(
        Triple(CollectionKeys.HiddenFavorites, LumenIcons.HeartFilled to R.string.data_filter_favorites, favorites),
        Triple(CollectionKeys.HiddenScreenshots, LumenIcons.Screenshot to R.string.data_filter_screenshots, screenshots),
        Triple(CollectionKeys.HiddenVideos, LumenIcons.Video to R.string.data_filter_videos, videos),
    )
    Row(
        Modifier.fillMaxWidth().padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((key, iconLabel, count) in items) {
            val (icon, labelRes) = iconLabel
            val tint = when (key) {
                CollectionKeys.HiddenFavorites -> colors.favorite
                else -> colors.accent
            }
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.card)
                    .pressable({ onOpen(key) }, pressedScale = 0.97f, shape = RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(labelRes),
                        color = colors.text,
                        fontSize = 12.sp,
                        fontWeight = Lumen.type.emphasis,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        count.toString(),
                        color = colors.secondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** Theme-aware Media / Folders / People pill switcher inside the Hidden vault. */
@Composable
private fun HiddenTabSwitcher(
    active: HiddenTab,
    onSelect: (HiddenTab) -> Unit,
    onOrganized: ((List<String>) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val lumenColors = Lumen.colors
    val glass = LocalGlassColors.current
    val material = Lumen.material
    val tabs = listOf(
        HiddenTab.Media to R.string.hidden_tab_media,
        HiddenTab.Folders to R.string.hidden_tab_folders,
        HiddenTab.People to R.string.hidden_tab_people,
    )
    Row(
        modifier
            .then(
                if (material) {
                    Modifier.clip(CircleShape).background(lumenColors.panel)
                } else {
                    Modifier.clip(CircleShape).background(glass.fallbackTint.copy(alpha = 1f))
                },
            )
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((tab, label) in tabs) {
            val selected = tab == active
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(
                        when {
                            selected && material -> lumenColors.accent
                            selected -> glass.content.copy(alpha = 0.18f)
                            else -> androidx.compose.ui.graphics.Color.Transparent
                        },
                    )
                    .clickable { onSelect(tab) }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
            ) {
                Text(
                    stringResource(label),
                    color = when {
                        selected && material -> lumenColors.onAccent
                        selected -> glass.content
                        material -> lumenColors.secondary
                        else -> glass.contentSecondary
                    },
                    fontSize = 13.sp,
                    fontWeight = if (selected) Lumen.type.strong else Lumen.type.emphasis,
                    maxLines = 1,
                )
            }
        }
        if (active == HiddenTab.Folders && onOrganized != null) OrganizeMenu(onOrganized)
    }
}

@Composable
private fun OrganizeMenu(onOrganized: (List<String>) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<VaultPlain.OrganizePlan?>(null) }
    val title = stringResource(R.string.hidden_organize)
    Box {
        Icon(
            LumenIcons.More,
            contentDescription = stringResource(R.string.main_more),
            tint = Lumen.colors.secondary,
            modifier = Modifier.size(34.dp).clickable(enabled = !busy) { menu = true }.padding(6.dp),
        )
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(title) }, onClick = {
                menu = false
                busy = true
                scope.launch {
                    preview = withContext(Dispatchers.IO) {
                        runCatching { VaultPlain.planOrganizeRootByOrigin() }.getOrNull()
                    }
                    busy = false
                    if (preview == null) {
                        android.widget.Toast.makeText(context, R.string.hidden_organize_failed, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            })
        }
    }
    if (busy) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text(title) },
            text = { androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }
    val plan = preview ?: return
    val total = plan.counts.values.sum()
    AlertDialog(
        onDismissRequest = { preview = null },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.hidden_organize_preview, total, plan.counts.size, plan.withoutOrigin))
                Spacer(Modifier.height(12.dp))
                for ((folder, count) in plan.counts) Text("${VaultFolders.name(folder)} · $count")
            }
        },
        dismissButton = {
            TextButton(onClick = { preview = null }) { Text(stringResource(R.string.common_cancel)) }
        },
        confirmButton = {
            TextButton(enabled = total > 0, onClick = {
                preview = null
                busy = true
                scope.launch {
                    val (count, folders) = withContext(Dispatchers.IO) {
                        val moved = runCatching { VaultPlain.organizeRootByOrigin(context, plan) }.getOrNull()
                        moved?.size to VaultFolders.folders(context)
                    }
                    busy = false
                    onOrganized(folders)
                    android.widget.Toast.makeText(
                        context,
                        if (count == null) context.getString(R.string.hidden_organize_failed)
                        else context.getString(R.string.main_hidden_moved_n_of, count, total),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }) { Text(title.removeSuffix("…")) }
        },
    )
}

/** Padding for [HiddenAddFab] so it sits cleanly above the bottom-right Search button in compact mode. */
internal fun hiddenFabPadding(navBottom: Dp, wide: Boolean): PaddingValues =
    if (wide) PaddingValues(end = 20.dp, bottom = navBottom + 20.dp)
    else PaddingValues(end = 21.dp, bottom = navBottom + 90.dp)

/** Floating `+` button for adding visible media directly into the Hidden vault. */
@Composable
fun HiddenAddFab(
    backdrop: Backdrop?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val material = Lumen.material
    val shape = if (material) RoundedCornerShape(16.dp) else CircleShape
    val iconTint = if (material) MaterialTheme.colorScheme.onPrimaryContainer else LocalGlassColors.current.content
    Box(
        modifier
            .size(56.dp)
            .then(
                if (material) {
                    Modifier.materialSurface(MaterialTheme.colorScheme.primaryContainer, shape)
                } else {
                    if (backdrop == null) Modifier.clip(shape).background(Lumen.colors.panel)
                    else Modifier.glass(backdrop, shape = shape)
                },
            )
            .pressable(onClick, shape = shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            LumenIcons.Add,
            contentDescription = stringResource(R.string.hidden_add_title),
            tint = iconTint,
            modifier = Modifier.size(24.dp),
        )
    }
}

/** The tile that makes a new folder inside Hidden. */
@Composable
private fun NewFolderCard(onClick: () -> Unit) {
    val onBackground = MaterialTheme.colorScheme.onBackground
    Column(
        Modifier
            .pressable(onClick, pressedScale = 0.96f, shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 4.dp, bottomEnd = 4.dp)),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(20.dp))
                .background(onBackground.copy(alpha = 0.07f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                LumenIcons.NewAlbum,
                contentDescription = null,
                tint = onBackground.copy(alpha = 0.45f),
                modifier = Modifier.size(36.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.main_hidden_new_folder),
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 2.dp),
        )
    }
}

/** A lock in a slowly turning ring: the vault opening, calmly. */
@Composable
private fun UnlockingVault() {
    val reduce = com.subhashh.lumen.ui.theme.LocalMotion.current.reduce
    val spin = androidx.compose.animation.core.rememberInfiniteTransition(label = "vaultUnlock")
    val angle by spin.animateFloat(
        0f, 360f,
        androidx.compose.animation.core.infiniteRepeatable(
            androidx.compose.animation.core.tween(1600, easing = androidx.compose.animation.core.LinearEasing),
        ),
        label = "unlockAngle",
    )
    val accent = Lumen.colors.positive
    val track = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.1f)
    Box(Modifier.size(88.dp), contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(
            Modifier
                .fillMaxSize()
                .graphicsLayer { rotationZ = if (reduce) 0f else angle },
        ) {
            val stroke = 5.dp.toPx()
            val inset = stroke / 2
            val arc = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke)
            val topLeft = androidx.compose.ui.geometry.Offset(inset, inset)
            drawArc(track, 0f, 360f, false, topLeft, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
            drawArc(
                androidx.compose.ui.graphics.Brush.sweepGradient(listOf(androidx.compose.ui.graphics.Color.Transparent, accent)),
                0f, 300f, false, topLeft, arc,
                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
            )
        }
        androidx.compose.material3.Icon(
            com.subhashh.lumen.ui.icons.LumenIcons.Lock,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(32.dp),
        )
    }
}
