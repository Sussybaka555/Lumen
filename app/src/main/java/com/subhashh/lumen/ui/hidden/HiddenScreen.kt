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
import com.subhashh.lumen.ui.transition.PhotoTransition
import com.subhashh.lumen.ui.transition.transitionCell
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.graphics.Color
import com.subhashh.lumen.data.HiddenFaceStore
import com.subhashh.lumen.ui.people.FaceAvatar
import com.subhashh.lumen.ui.components.isWideWindow
import com.subhashh.lumen.ui.components.GlassIconButton
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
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
import androidx.compose.ui.layout.onSizeChanged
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
data class HiddenFolder(
    val collection: MediaCollection,
    val wholeFolder: Boolean,
    val alternatives: List<MediaItem> = emptyList(),
    val bytes: Long = 0,
    val recent: Long = 0,
)

/**
 * Groups hidden items by folder, most recently changed first. Touches the disk: call off the main thread.
 * [vaultFolders] are the folders of the private vault ("Trip 2024/"; "" is its root): the ones with
 * nothing in them are still listed, so a folder doesn't vanish when its last photo leaves.
 */
fun hiddenFolders(items: List<MediaItem>, vaultFolders: List<String> = emptyList(), display: android.content.SharedPreferences? = null): List<HiddenFolder> {
    val pins = display?.getStringSet("pins", emptySet()).orEmpty()
    val groups = items.groupBy { it.bucketId }
        .map { (bucketId, folderItems) ->
            val key = CollectionKeys.hiddenFolder(bucketId)
            val preferred = display?.getLong("cover:$key", 0)
            val candidates = coverCandidates(folderItems, preferred)
            val folder = HiddenMedia.file(folderItems.last())?.parentFile
            HiddenFolder(
                collection = MediaCollection(
                    key = CollectionKeys.hiddenFolder(bucketId),
                    title = folderItems.last().bucketName,
                    cover = candidates.first(),
                    pinned = key in pins,
                    count = folderItems.size,
                ),
                alternatives = candidates.drop(1).take(8),
                recent = folderItems.maxOf { it.takenAt },
                bytes = folderItems.sumOf { it.size },
                wholeFolder = folder != null && HiddenMedia.isHiddenFolder(folder),
            )
        }
    val known = groups.mapTo(HashSet()) { it.collection.key }
    val empty = vaultFolders.mapNotNull { folder ->
        val key = CollectionKeys.hiddenFolder(VaultFolders.bucketId(folder))
        if (!known.add(key)) null
        else HiddenFolder(
            collection = MediaCollection(
                key = key,
                title = VaultFolders.name(folder),
                pinned = key in pins,
                cover = null,
                count = 0,
            ),
            wholeFolder = false,
        )
    }
    return FolderTools.sorted(groups + empty, display?.getInt("sort", 0) ?: 0)
}

internal fun coverCandidates(items: List<MediaItem>, preferred: Long?) =
    items.sortedWith(compareByDescending<MediaItem> { it.id == preferred }
        .thenBy { it.isVideo }.thenByDescending { it.takenAt })

/** View modes inside the Hidden vault. */
enum class HiddenTab { Media, Folders, People }

/**
 * Hidden's top level: Media, Folders, and isolated People views, plus a floating `+` button to
 * hide visible photos/videos directly into the vault. [folders] is null while the storage scan runs.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HiddenScreen(
    quickRequested: Boolean,
    onQuick: (Boolean) -> Unit,
    needsAllFiles: () -> Boolean,
    library: List<MediaItem>,
    visible: List<MediaItem>,
    filter: Int,
    onFilter: (Int) -> Unit,
    folders: List<HiddenFolder>?,
    gridState: LazyGridState,
    mediaGrid: LazyGridState,
    transition: PhotoTransition,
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
    val shown = com.subhashh.lumen.ui.components.scaledColumns(mediaColumns.coerceIn(1, 12))
    val width = com.subhashh.lumen.ui.components.pageWidth() - 32.dp
    val density = LocalDensity.current
    val bucket = ImageKeys.thumbBucket(with(density) { width.roundToPx() } / shown)
    val dragging = remember { booleanArrayOf(false) }
    val context = LocalContext.current
    val favCount = remember(items, hiddenFavoriteIds) { items.count { it.id in hiddenFavoriteIds } }
    val shotCount = remember(items) { items.count { it.relativePath.contains("screenshot", ignoreCase = true) || it.name.contains("screenshot", ignoreCase = true) } }
    val videoCount = remember(items) { items.count { it.isVideo } }
    val selecting = selection != null || mediaSelection != null
    val store = remember { HiddenFaceStore.of(context) }
    if (quickRequested && folders != null) QuickHide({ onQuick(false) }, library, items, encrypted, needsAllFiles, onOrganized)
    val peopleTab = activeTab == HiddenTab.People
    val progress by store.progress.collectAsState()
    val generation by store.generation.collectAsState()
    val paused by store.paused.collectAsState()
    var scanning by remember(peopleTab) { mutableStateOf(false) }
    var pending by remember(peopleTab, generation) { mutableStateOf(-1) }
    // Size enrichment alone must never interrupt a requested scan.
    val versions = remember(peopleTab, items) {
        if (!peopleTab) emptyMap() else items.filter(HiddenFaceStore::eligibleForScan).associate {
            it.id to HiddenFaceStore.fingerprint(it.modified, it.size)
        }
    }
    LaunchedEffect(peopleTab, generation, versions, scanning) {
        if (!peopleTab) return@LaunchedEffect
        if (scanning) {
            store.indexHidden(items)
            scanning = false
        } else {
            pending = store.remaining(items)
        }
    }
    var expanded by remember { mutableStateOf(true) }
    var manage by remember { mutableStateOf<HiddenPerson?>(null) }
    val (primary, other) = remember(hiddenPeople) {
        HiddenFaceStore.groups(hiddenPeople)
    }
    manage?.let { PersonMenu(it, hiddenPeople, store) { manage = null } }
    val top = contentPadding.calculateTopPadding()
    var headerHeight by remember { mutableStateOf(top + 108.dp) }
    val gridPadding = PaddingValues(
        top = headerHeight + 8.dp,
        bottom = contentPadding.calculateBottomPadding() + 84.dp,
    )
    val gestures = rememberAlbumGridGestures(
        gridState = gridState,
        keys = { listOf<String?>(null) + folders.orEmpty().map { it.collection.key } },
        columns = columns,
        onColumnsChange = onColumnsChange,
        selection = selection,
        onSelectionChange = onSelectionChange,
        contentPadding = gridPadding,
    )
    val backdrop = rememberLayerBackdrop()
    var confirmScan by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (confirmScan) AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(), onDismissRequest = { confirmScan = false },
        title = { Text(stringResource(R.string.hidden_reset_faces), color = lumenColors.text) },
        text = { Text(stringResource(R.string.hidden_reset_warning), color = lumenColors.text) },
        confirmButton = { VaultButton(onClick = {
            confirmScan = false
            scope.launch { store.reset(); scanning = true }
        }) { Text(stringResource(R.string.main_reset), color = lumenColors.text) } },
        dismissButton = { VaultButton(onClick = { confirmScan = false }) { Text(stringResource(R.string.common_cancel), color = lumenColors.text) } })
    Box(modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
        when {
            folders == null -> Column(Modifier.padding(gridPadding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val reduce = com.subhashh.lumen.ui.theme.LocalMotion.current.reduce
                var showLoading by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(250)
                    showLoading = true
                }
                val pulse = androidx.compose.animation.core.rememberInfiniteTransition(label = "loading")
                val opacity by pulse.animateFloat(.45f, 1f, androidx.compose.animation.core.infiniteRepeatable(
                    androidx.compose.animation.core.tween(850), androidx.compose.animation.core.RepeatMode.Reverse,
                ), label = "placeholder")
                for (n in listOf(3, 2, 2)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        repeat(n) {
                            Spacer(Modifier.weight(1f).height(if (n == 3) 44.dp else 140.dp)
                                .graphicsLayer { alpha = if (reduce) 1f else opacity }
                                .background(lumenColors.field, RoundedCornerShape(16.dp)))
                        }
                    }
                }
                if (encrypted) {
                    Text(stringResource(R.string.hidden_unlocking_vault), color = Lumen.colors.text)
                    Text(stringResource(R.string.hidden_unlocking_vault_detail), color = Lumen.colors.text)
                } else if (showLoading && items.isEmpty() && !peopleTab) Text(stringResource(R.string.hidden_scanning), color = Lumen.colors.text)
            }
            activeTab == HiddenTab.Folders -> {
                if (folders.isEmpty()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(gridPadding)
                            .padding(horizontal = 16.dp),
                    ) {
                        HiddenUtilitiesRow(
                            favorites = favCount,
                            screenshots = shotCount,
                            videos = videoCount,
                            onOpen = onOpen,
                        )
                        if (!selecting) QuickLink { onQuick(true) }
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
                        contentPadding = gridPadding,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp)
                            .then(gestures.modifier),
                    ) {
                        item(contentType = 0, span = { GridItemSpan(maxLineSpan) }) {
                            Column {
                                HiddenUtilitiesRow(
                                    favorites = favCount,
                                    screenshots = shotCount,
                                    videos = videoCount,
                                    onOpen = onOpen,
                                )
                                if (!selecting) QuickLink { onQuick(true) }
                            }
                        }
                        items(folders, contentType = { 1 }, key = { it.collection.key }) { folder ->
                            val n = folder.collection.count
                            AlbumCard(
                                collection = folder.collection,
                                alternatives = folder.alternatives,
                                selected = selection?.let { folder.collection.key in it },
                                onClick = { gestures.click(folder.collection.key) { onOpen(folder.collection.key) } },
                                subtitle = pluralStringResource(R.plurals.main_item_count, n, n),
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
                if (visible.isEmpty()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(gridPadding)
                            .padding(horizontal = 16.dp),
                    ) {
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
                        contentPadding = gridPadding,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .pinchColumns(ColumnSteps, mediaColumns, onMediaColumnsChange)
                            .dragToSelect(
                                gridState = mediaGrid,
                                ids = { visible.map { it.id } },
                                selection = { mediaSelection.orEmpty() },
                                onSelectionChange = { onMediaSelectionChange(it.ifEmpty { null }) },
                                onStart = { dragging[0] = true },
                                onEnd = { dragging[0] = false },
                                edgeTop = with(density) { gridPadding.calculateTopPadding().toPx() },
                                edgeBottom = with(density) { contentPadding.calculateBottomPadding().toPx() },
                            )
                            .padding(horizontal = 16.dp),
                    ) {
                        itemsIndexed(visible, contentType = { _, _ -> 1 }, key = { _, item -> item.uri.toString() }) { index, item ->
                            val selected = mediaSelection?.let { item.id in it } == true
                            Box(
                                Modifier
                                    .aspectRatio(1f)
                                    .transitionCell(transition, item.id)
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
                                            .data(GridThumbnail(item, bucket, persist = false))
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
                            .padding(gridPadding)
                            .padding(horizontal = 16.dp),
                    ) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center) {
                            val total = versions.size
                            val fmt = remember { java.text.NumberFormat.getIntegerInstance() }
                            val left = if (scanning) progress?.let { it.second - it.first } ?: pending else pending
                            val statusText = when {
                                total == 0 -> stringResource(R.string.hidden_people_no_photos)
                                scanning -> progress?.let { (done, all) ->
                                    stringResource(R.string.hidden_scan_faces, done, all)
                                } ?: stringResource(R.string.hidden_scanning)
                                left < 0 -> stringResource(R.string.hidden_scanning)
                                left == 0 -> stringResource(R.string.hidden_people_scanned_none, fmt.format(total))
                                else -> stringResource(R.string.hidden_people_empty, fmt.format((total - left).coerceIn(0, total)), fmt.format(total))
                            }
                            Text(statusText, color = lumenColors.secondary, textAlign = TextAlign.Center)
                            if (scanning) {
                                progress?.let { (done, all) ->
                                    if (all > 0) {
                                        Spacer(Modifier.height(12.dp))
                                        androidx.compose.material3.LinearProgressIndicator(
                                            progress = { (done.toFloat() / all).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(0.7f).height(3.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(12.dp))
                                VaultButton(onClick = { scanning = false }) { Text(stringResource(R.string.backup_pause), color = Lumen.colors.text) }
                            } else if (pending >= 0 && total > 0) {
                                Spacer(Modifier.height(12.dp))
                                // This content records the backdrop. Sampling it here recurses on Glass.
                                VaultButton(onClick = { if (pending == 0) confirmScan = true else scanning = true }) {
                                    Text(stringResource(if (pending == 0) R.string.hidden_reset_faces else R.string.hidden_scan_action),
                                        color = Lumen.colors.text)
                                }
                            }
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(shown),
                        state = peopleGrid,
                        contentPadding = gridPadding,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .pinchColumns(ColumnSteps, mediaColumns, onMediaColumnsChange)
                            .padding(horizontal = 16.dp),
                    ) {
                        fun cards(group: List<Pair<HiddenPerson, MediaItem>>) {
                            items(group, contentType = { 1 }, key = { it.first.id }) { (person, cover) ->
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .pressable({ onOpenPerson(person.id) }, onLongClick = { manage = person }, pressedScale = 0.96f, shape = RoundedCornerShape(16.dp))
                                        .padding(4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    FaceAvatar(cover, person.box.ifEmpty { listOf(0f, 0f, 1f, 1f) }, Modifier.fillMaxWidth())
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
                        cards(primary)
                        if (other.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                VaultButton(onClick = { expanded = !expanded }) {
                                    Text(stringResource(R.string.hidden_other, other.size) + if (expanded) " ▴" else " ▾", color = Lumen.colors.text)
                                }
                            }
                        }
                        if (expanded) cards(other)
                    }
                }
            }
        }
        }
        if (activeTab == HiddenTab.Media && !selecting) {
            com.subhashh.lumen.ui.library.FastScroller(mediaGrid, visible.size,
                { i -> visible.getOrNull(i)?.let { android.text.format.DateFormat.format("MMM yyyy", it.takenAt).toString() }.orEmpty() },
                headerHeight, gridPadding.calculateBottomPadding(), Modifier.align(Alignment.CenterEnd))
        }
        // These controls are inside the scaffold recording and must never sample it.
        Column(Modifier.fillMaxWidth()
            .onSizeChanged { headerHeight = with(density) { it.height.toDp() } }
            .background(colors.background.copy(alpha = .94f))
            .clickable(enabled = false) {}.padding(top = top)) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                ScreenTitle(title)
                if (folders != null && !selecting) {
                    HiddenTabSwitcher(activeTab, onTabChange, onOrganized, items)
                    if (activeTab == HiddenTab.Media) {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(R.string.main_zoom_all, R.string.data_filter_photos, R.string.data_filter_videos,
                                R.string.main_badge_gif, R.string.data_filter_favorites, R.string.data_size_large).forEachIndexed { i, label ->
                                Text(stringResource(label), Modifier.background(
                                    if (filter == i) lumenColors.accent else lumenColors.field, CircleShape)
                                    .clickable { onFilter(i) }.padding(horizontal = 12.dp, vertical = 6.dp),
                                    color = if (filter == i) lumenColors.onAccent else lumenColors.text, fontSize = 13.sp)
                            }
                        }
                    }
                    if (peopleTab && hiddenPeople.isNotEmpty() && !scanning && pending > 0) {
                        VaultButton(onClick = { scanning = true }) {
                            val count = stringResource(R.string.hidden_scan_count, pending)
                            Text(if (paused) stringResource(R.string.backup_resume) + " · " + count else count,
                                color = lumenColors.accent)
                        }
                    }
                    if (peopleTab && scanning) progress?.let { (done, total) ->
                        Row(Modifier.fillMaxWidth().background(lumenColors.card, Lumen.shapes.card)
                            .border(1.dp, Color.White.copy(.1f), Lumen.shapes.card).padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.hidden_scan_faces, done, total), color = colors.onBackground, fontSize = 13.sp)
                                androidx.compose.material3.LinearProgressIndicator(progress = { done.toFloat() / total }, modifier = Modifier.fillMaxWidth().height(2.dp))
                            }
                            VaultButton(onClick = { scanning = false }) {
                                Text(stringResource(R.string.backup_pause), color = colors.onBackground)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Spacer(Modifier.fillMaxWidth().height(1.dp).background(colors.onBackground.copy(alpha = .09f)))
        }
        if (folders != null && !selecting) {
            var adding by remember { mutableStateOf(false) }
            Box(Modifier.align(Alignment.BottomEnd).padding(hiddenFabPadding(navBottom, isWideWindow()))) {
                HiddenAddFab(backdrop, onClick = { adding = true })
                DropdownMenu(shape = Lumen.shapes.menu, containerColor = vaultSurface(), expanded = adding, onDismissRequest = { adding = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.main_hide_to_folder), color = lumenColors.text) },
                        onClick = { adding = false; onAddMedia() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.main_hidden_new_folder), color = lumenColors.text) },
                        onClick = { adding = false; onNewFolder() })
                }
            }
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
                    .vaultCard()
                    .pressable({ onOpen(key) }, pressedScale = 0.97f, shape = Lumen.shapes.card)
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
    onOrganized: (List<String>) -> Unit,
    items: List<MediaItem>,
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
            .horizontalScroll(rememberScrollState())
            .then(
                if (material) {
                    Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                } else {
                    Modifier.clip(CircleShape).background(glass.fallbackTint).border(1.dp, Color.White.copy(.1f), CircleShape)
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
                            selected && material -> MaterialTheme.colorScheme.primaryContainer
                            selected -> glass.content.copy(alpha = 0.18f)
                            else -> androidx.compose.ui.graphics.Color.Transparent
                        },
                    )
                    .clickable { onSelect(tab) }
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            ) {
                Text(
                    stringResource(label),
                    color = when {
                        selected && material -> MaterialTheme.colorScheme.onPrimaryContainer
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
        OrganizeMenu(onOrganized, items)
    }
}

@Composable
private fun OrganizeMenu(onOrganized: (List<String>) -> Unit, items: List<MediaItem>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<VaultPlain.OrganizePlan?>(null) }
    val title = stringResource(R.string.hidden_organize)
    var sorting by remember { mutableStateOf(false) }
    var duplicates by remember { mutableStateOf(false) }
    if (duplicates) DuplicateSheet(items, onOrganized) { duplicates = false }
    var health by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    var emptyCandidates by remember { mutableStateOf<List<String>?>(null) }
    fun organize() {
        health = false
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
    }
    if (health) {
        val videos = items.count { it.isVideo }
        val plain = items.count { VaultPlain.isPlain(it) }
        AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(), onDismissRequest = { health = false }, title = { Text(stringResource(R.string.hidden_health), color = Lumen.colors.text) },
            text = {
                Column {
                    Text(android.text.format.Formatter.formatFileSize(context, items.sumOf { it.size }), color = Lumen.colors.text)
                    Text(stringResource(R.string.data_filter_photos) + " · " + (items.size - videos), color = Lumen.colors.text)
                    Text(stringResource(R.string.data_filter_videos) + " · " + videos, color = Lumen.colors.text)
                    Text(stringResource(R.string.backup_not_encrypted) + " · " + plain, color = Lumen.colors.text)
                    Text(stringResource(R.string.backup_encrypted) + " · " + (items.size - plain), color = Lumen.colors.text)
                    VaultButton(onClick = { organize() }) { Text(title, color = Lumen.colors.text) }
                    VaultButton(onClick = { health = false; reset = true }) { Text(stringResource(R.string.hidden_reset_faces), color = Lumen.colors.text) }
                }
            }, confirmButton = { VaultButton(onClick = { health = false }) { Text(stringResource(android.R.string.ok), color = Lumen.colors.text) } })
    }
    if (reset) AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(), onDismissRequest = { reset = false },
        title = { Text(stringResource(R.string.hidden_reset_faces), color = Lumen.colors.text) },
        text = { Text(stringResource(R.string.hidden_reset_warning), color = Lumen.colors.text) },
        confirmButton = { VaultButton(onClick = {
            reset = false
            scope.launch { HiddenFaceStore.of(context).reset() }
        }) { Text(stringResource(R.string.main_reset), color = Lumen.colors.text) } },
        dismissButton = { VaultButton(onClick = { reset = false }) { Text(stringResource(R.string.common_cancel), color = Lumen.colors.text) } })
    Box {
        Icon(
            LumenIcons.More,
            contentDescription = stringResource(R.string.main_more),
            tint = Lumen.colors.secondary,
            modifier = Modifier.size(42.dp).clip(CircleShape).background(Lumen.colors.field).clickable(enabled = !busy) { menu = true }.padding(6.dp),
        )
        DropdownMenu(shape = Lumen.shapes.menu, containerColor = vaultSurface(), expanded = menu, onDismissRequest = { menu = false; sorting = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.main_duplicates), color = Lumen.colors.text) },
                onClick = { menu = false; duplicates = true })
            DropdownMenuItem(text = { Text(stringResource(R.string.folder_sort), color = Lumen.colors.text) },
                onClick = { sorting = !sorting })
            if (sorting) FolderTools.sorts.forEachIndexed { index, label ->
                DropdownMenuItem(text = { Text(stringResource(label), color = Lumen.colors.text) }, onClick = {
                    FolderTools.prefs(context).edit().putInt("sort", index).apply()
                    FolderTools.revision++
                    sorting = false
                    menu = false
                })
            }
            DropdownMenuItem(text = { Text(title, color = Lumen.colors.text) }, onClick = {
                organize()
            })
            DropdownMenuItem(text = { Text(stringResource(R.string.hidden_remove_empty_folders), color = Lumen.colors.text) }, onClick = {
                menu = false
                scope.launch {
                    val found = withContext(Dispatchers.IO) { VaultFolders.removableEmptyFolders(context) }
                    if (found.isEmpty()) {
                        android.widget.Toast.makeText(context, R.string.hidden_no_empty_folders, android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        emptyCandidates = found
                    }
                }
            })
            DropdownMenuItem(text = { Text(stringResource(R.string.hidden_health), color = Lumen.colors.text) }, onClick = { menu = false; health = true })
            DropdownMenuItem(text = { Text(stringResource(R.string.hidden_reset_faces), color = Lumen.colors.text) }, onClick = { menu = false; reset = true })
        }
    }
    emptyCandidates?.let { candidates ->
        AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(),
            onDismissRequest = { emptyCandidates = null },
            title = { Text(stringResource(R.string.hidden_remove_empty_title), color = Lumen.colors.text) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        pluralStringResource(R.plurals.hidden_remove_empty_confirm, candidates.size, candidates.size),
                        color = Lumen.colors.text,
                    )
                    Spacer(Modifier.height(10.dp))
                    for (folder in candidates) Text(VaultFolders.name(folder), color = Lumen.colors.secondary, fontSize = 13.sp)
                }
            },
            dismissButton = {
                VaultButton(onClick = { emptyCandidates = null }) { Text(stringResource(R.string.common_cancel), color = Lumen.colors.text) }
            },
            confirmButton = {
                VaultButton(onClick = {
                    val targets = candidates
                    emptyCandidates = null
                    scope.launch {
                        val (removed, folders) = withContext(Dispatchers.IO) {
                            val count = VaultFolders.deleteEmpty(context, targets)
                            count to VaultFolders.folders(context)
                        }
                        onOrganized(folders)
                        android.widget.Toast.makeText(
                            context,
                            context.resources.getQuantityString(R.plurals.hidden_empty_folders_removed, removed, removed),
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                }) { Text(stringResource(R.string.common_delete), color = Lumen.colors.destructive) }
            },
        )
    }
    if (busy) {
        AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(),
            onDismissRequest = {},
            title = { Text(title, color = Lumen.colors.text) },
            text = { androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }
    val plan = preview ?: return
    val total = plan.counts.values.sum()
    AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(),
        onDismissRequest = { preview = null },
        title = { Text(title, color = Lumen.colors.text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.hidden_organize_preview, total, plan.counts.size, plan.withoutOrigin), color = Lumen.colors.text)
                Spacer(Modifier.height(12.dp))
                for ((folder, count) in plan.counts) Text("${VaultFolders.name(folder)} · $count", color = Lumen.colors.text)
            }
        },
        dismissButton = {
            VaultButton(onClick = { preview = null }) { Text(stringResource(R.string.common_cancel), color = Lumen.colors.text) }
        },
        confirmButton = {
            VaultButton(enabled = total > 0, onClick = {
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
            }) { Text(title.removeSuffix("…"), color = Lumen.colors.text) }
        },
    )
}

/** Padding for [HiddenAddFab] so it sits cleanly above the bottom-right Search button in compact mode. */
internal fun hiddenFabPadding(navBottom: Dp, wide: Boolean): PaddingValues =
    if (wide) PaddingValues(end = 20.dp, bottom = navBottom + 20.dp)
    else PaddingValues(end = 25.dp, bottom = navBottom + 90.dp)

/** Floating `+` button for adding visible media directly into the Hidden vault. */
@Composable
fun HiddenAddFab(
    backdrop: Backdrop,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassIconButton(backdrop, LumenIcons.Add, stringResource(R.string.hidden_add_title), onClick, modifier)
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

@Composable
private fun PersonMenu(
    person: HiddenPerson,
    people: List<Pair<HiddenPerson, MediaItem>>,
    store: HiddenFaceStore,
    close: () -> Unit,
) {
    var name by remember { mutableStateOf(person.name.orEmpty()) }
    var merge by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun applyChange(change: () -> Unit) {
        scope.launch {
            withContext(Dispatchers.IO) { change() }
            close()
        }
    }
    AlertDialog(shape = Lumen.shapes.dialog, containerColor = vaultSurface(), onDismissRequest = close, title = {
        Text(stringResource(if (merge) R.string.cover_side_merge else R.string.common_rename), color = Lumen.colors.text)
    }, text = {
        Column {
            if (merge) {
                androidx.compose.foundation.lazy.LazyColumn {
                    items(people.size) { index ->
                        val (other, cover) = people[index]
                        if (other.id != person.id) Row(Modifier.fillMaxWidth().vaultCard().clickable {
                            applyChange { store.merge(person.id, other.id) }
                        }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            FaceAvatar(cover, other.box.ifEmpty { listOf(0f, 0f, 1f, 1f) }, Modifier.size(48.dp))
                            Text(other.name ?: stringResource(R.string.main_unnamed_person), Modifier.padding(8.dp), color = Lumen.colors.text)
                        }
                    }
                }
            } else {
                OutlinedTextField(name, { name = it }, singleLine = true)
                VaultButton(enabled = people.size > 1, onClick = { merge = true }) { Text(stringResource(R.string.cover_side_merge), color = Lumen.colors.text) }
                VaultButton(onClick = { applyChange { store.hide(person.id) } }) { Text(stringResource(R.string.main_hide_person), color = Lumen.colors.text) }
            }
        }
    }, confirmButton = {
        if (!merge) VaultButton(enabled = name.isNotBlank(), onClick = { applyChange { store.rename(person.id, name) } }) {
            Text(stringResource(R.string.common_save), color = Lumen.colors.text)
        }
    }, dismissButton = { VaultButton(onClick = close) { Text(stringResource(R.string.common_cancel), color = Lumen.colors.text) } })
}
