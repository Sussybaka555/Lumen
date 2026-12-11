package com.subhashh.lumen.ui.collections

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.subhashh.lumen.R
import com.subhashh.lumen.data.AlbumStack
import com.subhashh.lumen.data.MediaCollection
import com.subhashh.lumen.ui.components.DialogAction
import com.subhashh.lumen.ui.components.DialogActionList
import com.subhashh.lumen.ui.components.DialogScrim
import com.subhashh.lumen.ui.components.DialogTitle
import com.subhashh.lumen.ui.components.GlassMenu
import com.subhashh.lumen.ui.components.MenuItem
import com.subhashh.lumen.ui.components.dialogAlignment
import com.subhashh.lumen.ui.components.dialogCard
import com.subhashh.lumen.ui.components.dialogWidth
import com.subhashh.lumen.ui.components.pinchColumns
import com.subhashh.lumen.ui.components.pressable
import com.subhashh.lumen.ui.components.scaledColumns
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.theme.Lumen
import com.subhashh.lumen.ui.transition.CoverTransition
import com.subhashh.lumen.ui.transition.coverCell

/** Grid densities for this page: as many columns as an album grid offers. */
private val StackColumnSteps = listOf(1, 2, 3, 4, 5)

/**
 * The albums inside one stack: its name on top, its albums below as in any album grid. Tapping one
 * opens that album; the ⋮ menu adds albums, renames the stack, or dissolves it. Nothing moves on
 * disk: a stack is only a list of albums kept in a database.
 */
@Composable
fun StackAlbumsScreen(
    stack: AlbumStack,
    albums: List<MediaCollection>,
    gridState: LazyGridState,
    contentPadding: PaddingValues,
    columns: Int,
    onColumnsChange: (Int) -> Unit,
    coverTransition: CoverTransition,
    onOpen: (String) -> Unit,
    onBack: () -> Unit,
    onAddAlbums: () -> Unit,
    onRename: () -> Unit,
    onDissolve: () -> Unit,
    onRemoveAlbum: (MediaCollection) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)
    var menuOpen by remember(stack.id) { mutableStateOf(false) }
    var removing by remember(stack.id) { mutableStateOf<MediaCollection?>(null) }
    val colors = Lumen.colors
    val backdrop = rememberLayerBackdrop()
    // Pinch to change columns only: a long press here is what takes an album out of the stack,
    // so it must not also start a drag that selects albums.
    val pinch = Modifier.pinchColumns(StackColumnSteps, columns, onColumnsChange)
    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().layerBackdrop(backdrop).background(colors.groupedPage)) {
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(44.dp).pressable(onBack, shape = CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    LumenIcons.Back,
                    contentDescription = stringResource(R.string.common_back),
                    tint = colors.text,
                    modifier = Modifier.size(22.dp),
                )
            }
            Text(
                stack.title,
                style = Lumen.type.dialogTitle,
                color = colors.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 4.dp),
            )
            Box(
                Modifier.size(44.dp).pressable({ menuOpen = true }, shape = CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    LumenIcons.More,
                    contentDescription = stringResource(R.string.main_stack_manage),
                    tint = colors.text,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(scaledColumns(columns)),
            state = gridState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                .then(pinch),
        ) {
            if (albums.isEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 56.dp, start = 24.dp, end = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            stringResource(R.string.main_stack_empty),
                            style = Lumen.type.sectionTitle,
                            color = colors.text,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            stringResource(R.string.main_stack_empty_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.secondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
            }
            items(albums, key = { it.key }) { collection ->
                AlbumCard(
                    collection,
                    onClick = { if (removing == null) onOpen(collection.key) },
                    onLongClick = { if (removing == null) removing = collection },
                    coverModifier = Modifier.coverCell(coverTransition, collection.key),
                )
            }
        }
        }
        BackHandler(enabled = menuOpen) { menuOpen = false }
        GlassMenu(
            backdrop = backdrop,
            open = menuOpen,
            onDismiss = { menuOpen = false },
            sections = listOf(
                listOf(
                    MenuItem(stringResource(R.string.main_stack_add)) { onAddAlbums() },
                    MenuItem(stringResource(R.string.main_stack_rename)) { onRename() },
                ),
                listOf(
                    MenuItem(stringResource(R.string.main_stack_dissolve), destructive = true) { onDissolve() },
                ),
            ),
            origin = TransformOrigin(1f, 0f),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 56.dp, end = 16.dp),
        )
    }
    val gone = removing
    if (gone != null) BackHandler(onBack = { removing = null })
    DialogScrim(open = gone != null, onDismiss = { removing = null })
    if (gone != null) {
        val material = Lumen.material
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .width(dialogWidth(320.dp))
                    .dialogCard()
                    .padding(top = if (material) 24.dp else 20.dp),
                horizontalAlignment = dialogAlignment,
            ) {
                DialogTitle(gone.title, oneLine = true)
                Spacer(Modifier.height(if (material) 18.dp else 14.dp))
                DialogActionList(
                    listOf(
                        DialogAction(stringResource(R.string.main_stack_remove)) {
                            removing = null
                            onRemoveAlbum(gone)
                        },
                        DialogAction(stringResource(R.string.common_cancel)) { removing = null },
                    ),
                )
            }
        }
    }
}
