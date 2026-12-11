package com.subhashh.lumen.ui.albums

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
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.subhashh.lumen.R
import com.subhashh.lumen.data.AlbumStack
import com.subhashh.lumen.data.MediaCollection
import com.subhashh.lumen.data.MediaThumbnail
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.images.ImageKeys
import com.subhashh.lumen.ui.images.version
import com.subhashh.lumen.ui.theme.Lumen

/**
 * Bottom sheet to pick the albums of a stack: a name field at the top for a new one, then every
 * device album with a tick. Albums another stack already shows are listed but can't be picked
 * twice; [onDone] gets the name (empty when renaming nothing) and the chosen albums in the order
 * they were ticked.
 */
@Composable
fun StackPicker(
    open: Boolean,
    title: String,
    albums: List<MediaCollection>,
    /** The stack being added to, whose name is kept and whose albums start ticked. */
    stack: AlbumStack? = null,
    /** Albums other stacks already show: a tick would put them in two. */
    taken: Set<Long> = emptySet(),
    /** Album bucket IDs pre-selected when opening from multi-select. */
    preselected: List<Long> = emptyList(),
    onDone: (name: String, albums: List<MediaCollection>) -> Unit,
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
        enter = slideInVertically(spring(dampingRatio = 1f, stiffness = 400f)) { it },
        exit = slideOutVertically(tween(220)) { it },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Sheet(
                title = title,
                albums = albums,
                stack = stack,
                taken = taken,
                preselected = preselected,
                onDone = onDone,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun Sheet(
    title: String,
    albums: List<MediaCollection>,
    stack: AlbumStack?,
    taken: Set<Long>,
    preselected: List<Long>,
    onDone: (name: String, albums: List<MediaCollection>) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = Lumen.colors
    // Read here, not inside remember: LocalContext is itself a composable call.
    val context = LocalContext.current
    val accent = colors.accent
    var name by remember(stack?.id) { mutableStateOf(stack?.title.orEmpty()) }
    // Albums are kept in the order they were ticked, not the grid's: that's the stack's order.
    var picked by remember(stack?.id, preselected) {
        val start = stack?.bucketIds.orEmpty()
        val pre = preselected.filter { it !in start && it !in taken }
        val combined = start + pre
        mutableStateOf(
            albums.filter { it.bucketId != 0L && it.bucketId in combined }
                .sortedBy { combined.indexOf(it.bucketId) },
        )
    }
    val focus = remember { FocusRequester() }
    // A new stack starts on its name; adding to one starts on the albums.
    LaunchedEffect(stack?.id) { if (stack == null) focus.requestFocus() }
    val ready = picked.isNotEmpty()
    val inside = stack?.bucketIds.orEmpty()

    Column(
        Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.78f)
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .background(colors.sheet)
            // Taps inside the sheet must not reach the dismissing scrim behind it.
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .navigationBarsPadding(),
    ) {
        // Material's sheets carry a drag handle at the top.
        if (Lumen.material) {
            Box(
                Modifier
                    .padding(top = 12.dp)
                    .align(Alignment.CenterHorizontally)
                    .size(width = 32.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(colors.secondary.copy(alpha = 0.4f)),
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
                color = colors.text,
                fontSize = 17.sp,
                fontWeight = Lumen.type.emphasis,
                modifier = Modifier.align(Alignment.Center),
            )
            Text(
                stringResource(if (stack == null) R.string.main_create else R.string.common_save),
                color = if (ready) accent else colors.secondary,
                fontSize = 16.sp,
                fontWeight = Lumen.type.emphasis,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .clickable(enabled = ready) {
                        if (ready) onDone(name.trim(), picked)
                    },
            )
        }

        // Only a new stack needs a name: adding to one keeps the name it has.
        if (stack == null) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(if (Lumen.material) Lumen.shapes.card else RoundedCornerShape(14.dp))
                    .background(colors.cardRaised)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                BasicTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    textStyle = TextStyle(color = colors.text, fontSize = 16.sp),
                    cursorBrush = SolidColor(accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.freeFocus() }),
                    decorationBox = { field ->
                        if (name.isEmpty()) {
                            Text(stringResource(R.string.main_stack_title), color = colors.secondary, fontSize = 16.sp)
                        }
                        field()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus),
                )
            }
        }

        LazyColumn(Modifier.fillMaxSize()) {
            items(albums.filter { it.bucketId != 0L }, key = { it.key }) { album ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = album.bucketId !in taken || album.bucketId in inside) {
                            picked = if (picked.any { it.key == album.key }) picked.filterNot { it.key == album.key }
                            else picked + album
                        }
                        .padding(horizontal = 28.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.secondary.copy(alpha = 0.15f)),
                    ) {
                        album.cover?.let { cover ->
                            AsyncImage(
                                model = remember(cover.version) {
                                    ImageRequest.Builder(context)
                                        .data(MediaThumbnail(cover.uri))
                                        .size(ImageKeys.ThumbBuckets.first(), ImageKeys.ThumbBuckets.first())
                                        .memoryCacheKey(ImageKeys.thumb(cover, ImageKeys.ThumbBuckets.first()))
                                        .build()
                                },
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            album.title,
                            color = if (album.bucketId in taken) colors.secondary else colors.text,
                            fontSize = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(R.string.main_stack_albums, album.count),
                            color = colors.secondary,
                            fontSize = 13.sp,
                        )
                    }
                    if (picked.any { it.key == album.key }) {
                        Icon(LumenIcons.Check, null, tint = accent, modifier = Modifier.size(22.dp))
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
