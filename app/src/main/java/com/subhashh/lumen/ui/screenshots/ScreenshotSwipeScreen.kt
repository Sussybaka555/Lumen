package com.subhashh.lumen.ui.screenshots

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.subhashh.lumen.R
import com.subhashh.lumen.data.DuplicateFinder
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.ScreenshotApps
import com.subhashh.lumen.ui.components.GlassIconButton
import com.subhashh.lumen.ui.components.GlassTextButton
import com.subhashh.lumen.ui.components.SideRail
import com.subhashh.lumen.ui.components.isWideWindow
import com.subhashh.lumen.ui.components.materialSurface
import com.subhashh.lumen.ui.components.pressable
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.images.ImageKeys
import com.subhashh.lumen.ui.images.screenImage
import com.subhashh.lumen.ui.images.version
import com.subhashh.lumen.ui.theme.LocalGlassColors
import com.subhashh.lumen.ui.theme.Lumen
import kotlin.math.abs

/** How far a card has to travel before the swipe counts. */
private val Threshold: Dp = 120.dp

/** How many cards sit behind the one being handled. */
private const val DeckDepth = 3

/** What a swipe decided about one screenshot. */
private enum class Move { Keep, Trash, Favorite }

private data class Decision(val item: MediaItem, val move: Move)

/**
 * Swipe Clean: one screenshot at a time, sorted by the direction of the swipe — right keeps, left
 * trashes, up favourites. Nothing is removed here: the ones picked for the trash are handed over
 * once through [onTrash], which asks Android first, when the page closes.
 *
 * The decisions are the history: the card on top is `decisions.size`, so undoing is dropping the
 * last one, and the pile underneath never moves.
 */
@Composable
fun ScreenshotSwipeScreen(
    shots: List<MediaItem>,
    onClose: () -> Unit,
    onTrash: (List<MediaItem>) -> Unit,
    onFavorite: (List<MediaItem>, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = Lumen.colors
    val backdrop = rememberLayerBackdrop()
    // Which app the screenshots came from: a long set is easier worked through one app at a time.
    val apps = remember(shots) {
        shots.map { ScreenshotApps.label(it.ownerPackage, it.name) }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key }
    }
    var appFilter by remember { mutableStateOf<String?>(null) }
    // The filter only narrows what's on screen: a decision already made stands, whichever chip is
    // on, so switching app never loses a swipe or forgets a file owed to the trash.
    val pool = remember(shots, appFilter) {
        val filter = appFilter ?: return@remember shots
        shots.filter { ScreenshotApps.label(it.ownerPackage, it.name) == filter }
    }
    // Never key decisions on `shots`: favoriting an item refreshes MediaStore and would otherwise wipe pending Trash swipes.
    val decisions = remember { mutableStateListOf<Decision>() }
    var handedOver by remember { mutableStateOf(false) }
    // Where the finger has taken the top card. While it's down the card follows exactly (the
    // animation snaps); on release the target goes back to zero and it springs home.
    var dragging by remember { mutableStateOf(false) }
    var fingerX by remember { mutableFloatStateOf(0f) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    // Left true after a swipe is accepted, so the card underneath takes the top spot already
    // centred instead of sliding in from wherever the finger let go. Cleared when the next drag
    // begins; until then the target is zero anyway, so the snap costs nothing.
    var snapReset by remember { mutableStateOf(false) }
    val spec: FiniteAnimationSpec<Float> = if (dragging || snapReset) {
        snap()
    } else {
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    }
    val cardX by animateFloatAsState(targetValue = if (dragging) fingerX else 0f, animationSpec = spec)
    val cardY by animateFloatAsState(targetValue = if (dragging) fingerY else 0f, animationSpec = spec)
    val thresholdPx = with(LocalDensity.current) { Threshold.toPx() }

    // What's left of [pool] after the cards already dealt, top first.
    val pending = remember(pool, decisions.size) {
        if (decisions.isEmpty()) {
            pool
        } else {
            val seen = decisions.mapTo(HashSet()) { it.item.id }
            pool.filter { it.id !in seen }
        }
    }
    val kept = decisions.count { it.move != Move.Trash }
    val trashed = decisions.count { it.move == Move.Trash }
    val freed = DuplicateFinder.sizeText(decisions.filter { it.move == Move.Trash }.sumOf { it.item.size })
    val current = decisions.size

    fun settleBack() {
        dragging = false
        fingerX = 0f
        fingerY = 0f
    }

    fun undo() {
        val last = decisions.removeLastOrNull() ?: return
        // A favourite was already written to the library, so undoing it has to take it back out.
        if (last.move == Move.Favorite) onFavorite(listOf(last.item), false)
        settleBack()
    }

    fun finish() {
        // The trash request rides with the close, once: filter against live shots so stale URIs never fail createTrashRequest.
        if (!handedOver) {
            handedOver = true
            val liveIds = shots.mapTo(HashSet()) { it.id }
            val doomed = decisions.filter { it.move == Move.Trash && it.item.id in liveIds }.map { it.item }
            if (doomed.isNotEmpty()) onTrash(doomed)
        }
        onClose()
    }

    BackHandler(onBack = { finish() })

    val wide = isWideWindow()
    val sideStart = if (wide) SideRail else 0.dp
    Box(modifier.fillMaxSize().background(colors.groupedPage)) {
        Column(
            Modifier
                .fillMaxSize()
                .layerBackdrop(backdrop)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(start = sideStart, top = 68.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Stat(stringResource(R.string.shot_swipe_kept), "$kept", colors.positive, Modifier.weight(1f))
                Stat(stringResource(R.string.shot_swipe_trashed), "$trashed", colors.destructive, Modifier.weight(1f))
                Stat(stringResource(R.string.shot_swipe_freed), freed, colors.secondary, Modifier.weight(1f))
            }

            if (apps.size > 1) {
                // One chip per app that left a screenshot here, busiest first; "All apps" clears it.
                LazyRow(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    contentPadding = PaddingValues(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        AppChip(
                            label = stringResource(R.string.shot_filter_all),
                            selected = appFilter == null,
                            onClick = { appFilter = null },
                        )
                    }
                    items(apps, key = { it }) { app ->
                        AppChip(label = app, selected = appFilter == app, onClick = { appFilter = app })
                    }
                }
            }

            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    pool.isEmpty() -> CenterPanel(
                        title = stringResource(R.string.shot_swipe_empty),
                        detail = null,
                        action = stringResource(R.string.shot_swipe_close),
                        onAction = { finish() },
                    )

                    pending.isEmpty() -> CenterPanel(
                        title = stringResource(R.string.shot_swipe_done),
                        detail = stringResource(R.string.shot_swipe_done_detail, kept, trashed, freed),
                        action = stringResource(R.string.shot_swipe_close),
                        onAction = { finish() },
                    )

                    else -> {
                        // Furthest card first, so the one being handled is drawn last, on top.
                        for (depth in DeckDepth - 1 downTo 0) {
                            val item = pending.getOrNull(depth) ?: continue
                            Card(
                                item = item,
                                depth = depth,
                                offsetX = if (depth == 0) cardX else 0f,
                                offsetY = if (depth == 0) cardY else 0f,
                                keepAlpha = if (depth == 0) (cardX / thresholdPx).coerceIn(0f, 1f) else 0f,
                                trashAlpha = if (depth == 0) (-cardX / thresholdPx).coerceIn(0f, 1f) else 0f,
                                favoriteAlpha = if (depth == 0) (-cardY / thresholdPx).coerceIn(0f, 1f) else 0f,
                                modifier = if (depth == 0) {
                                    Modifier.pointerInput(item.id, thresholdPx) {
                                        detectDragGestures(
                                            onDragStart = {
                                                dragging = true
                                                snapReset = false
                                            },
                                            onDragCancel = { settleBack() },
                                            onDragEnd = {
                                                val dx = fingerX
                                                val dy = fingerY
                                                val move = when {
                                                    abs(dy) > abs(dx) && dy < -thresholdPx -> Move.Favorite
                                                    dx > thresholdPx -> Move.Keep
                                                    dx < -thresholdPx -> Move.Trash
                                                    else -> null
                                                }
                                                // Too short to count: the card springs home. Accepted:
                                                // the next one takes its place without trailing the
                                                // offset the finger left behind.
                                                snapReset = move != null
                                                settleBack()
                                                if (move == null) return@detectDragGestures
                                                decisions.add(Decision(item, move))
                                                if (move == Move.Favorite) onFavorite(listOf(item), true)
                                            },
                                        ) { change, amount ->
                                            change.consume()
                                            fingerX += amount.x
                                            fingerY += amount.y
                                        }
                                    }
                                } else {
                                    Modifier
                                },
                            )
                        }
                    }
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(start = sideStart + 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            GlassIconButton(
                backdrop = backdrop,
                icon = LumenIcons.Back,
                contentDescription = stringResource(R.string.common_back),
                onClick = { finish() },
            )
            Text(
                stringResource(R.string.shot_swipe_clean),
                style = Lumen.type.dialogTitle,
                color = colors.text,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            GlassIconButton(
                backdrop = backdrop,
                icon = LumenIcons.Restore,
                contentDescription = stringResource(R.string.shot_swipe_undo),
                onClick = { if (current > 0) undo() },
                tint = if (current > 0) LocalGlassColors.current.content else LocalGlassColors.current.contentSecondary.copy(alpha = 0.45f),
            )
            if (trashed > 0) {
                GlassTextButton(
                    backdrop = backdrop,
                    text = stringResource(R.string.shot_swipe_close),
                    onClick = { finish() },
                )
            }
        }
    }
}

/**
 * One card: the screenshot at screen size, tipped the way it's being dragged. Its depth in the
 * pile shrinks and lifts it, so the next ones peek out behind.
 */
@Composable
private fun Card(
    item: MediaItem,
    depth: Int,
    offsetX: Float,
    offsetY: Float,
    keepAlpha: Float,
    trashAlpha: Float,
    favoriteAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val colors = Lumen.colors
    val scale = 1f - depth * 0.045f
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer {
                translationX = offsetX
                translationY = offsetY - depth * 10.dp.toPx()
                scaleX = scale
                scaleY = scale
                // A card tipped by a quarter of its travel reads as "this way".
                rotationZ = (offsetX / 48f).coerceIn(-14f, 14f)
            }
            .then(
                if (Lumen.material) {
                    Modifier.materialSurface(colors.cardRaised, Lumen.shapes.card)
                } else {
                    Modifier.clip(Lumen.shapes.card).background(colors.cardRaised)
                },
            )
            .padding(6.dp),
    ) {
        Shot(item = item, modifier = Modifier.fillMaxSize().clip(Lumen.shapes.cover))
        if (keepAlpha > 0.02f) {
            Stamp(
                text = stringResource(R.string.shot_swipe_keep),
                color = colors.positive,
                alpha = keepAlpha,
                modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
            )
        }
        if (trashAlpha > 0.02f) {
            Stamp(
                text = stringResource(R.string.shot_swipe_trash),
                color = colors.destructive,
                alpha = trashAlpha,
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
            )
        }
        if (favoriteAlpha > 0.02f) {
            Stamp(
                text = stringResource(R.string.shot_swipe_favorite),
                color = colors.favorite,
                alpha = favoriteAlpha,
                modifier = Modifier.align(Alignment.BottomCenter).padding(14.dp),
            )
        }
    }
}

@Composable
private fun Shot(item: MediaItem, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val window = LocalWindowInfo.current.containerSize
    val width = window.width.coerceAtLeast(1)
    val height = window.height.coerceAtLeast(1)
    AsyncImage(
        model = remember(item.version, width, height) {
            // The same screen-size decode the viewer and the open transition make, under the same
            // key: a screenshot sorted here and then opened isn't decoded twice.
            ImageRequest.Builder(context)
                .data(screenImage(item, width, height))
                .size(width, height)
                .memoryCacheKey(ImageKeys.screen(item))
                .build()
        },
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = modifier,
    )
}

/** "Keep", "Trash", "Favourite": outlined, and clearer the nearer the card is to the threshold. */
@Composable
private fun Stamp(text: String, color: Color, alpha: Float, modifier: Modifier = Modifier) {
    Text(
        text,
        fontSize = 15.sp,
        fontWeight = FontWeight.Bold,
        color = color,
        modifier = modifier
            .graphicsLayer { this.alpha = alpha }
            .clip(Lumen.shapes.badge)
            .border(2.dp, color, Lumen.shapes.badge)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

/** One running total: "Kept 3", "Trashed 1", "Freed 4.2 MB". Joined here, not a format string. */
@Composable
private fun Stat(label: String, value: String, tone: Color, modifier: Modifier = Modifier) {
    val colors = Lumen.colors
    Column(
        modifier
            .then(
                if (Lumen.material) {
                    Modifier.materialSurface(colors.card, Lumen.shapes.badge)
                } else {
                    Modifier.clip(Lumen.shapes.badge).background(colors.card)
                },
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text("$label $value", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = tone, maxLines = 1)
    }
}

/** End of the pile, or nothing to sort: a title, a smaller line, and a way out. */
@Composable
private fun CenterPanel(title: String, detail: String?, action: String, onAction: () -> Unit) {
    val colors = Lumen.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
        Text(title, style = Lumen.type.dialogTitle, color = colors.text, textAlign = TextAlign.Center)
        if (detail != null) {
            Spacer(Modifier.height(8.dp))
            Text(detail, fontSize = 15.sp, color = colors.secondary, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(22.dp))
        Text(
            action,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onAccent,
            modifier = Modifier
                .clip(CircleShape)
                .background(colors.accent)
                .pressable(onClick = onAction, pressedScale = 0.95f, shape = CircleShape)
                .padding(horizontal = 28.dp, vertical = 12.dp),
        )
    }
}

/** A rounded pill for the app filter: filled when it's the active one. */
@Composable
private fun AppChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = Lumen.colors
    Box(
        Modifier
            .then(
                if (Lumen.material && !selected) {
                    Modifier.materialSurface(colors.card, CircleShape)
                } else {
                    Modifier.clip(CircleShape).background(if (selected) colors.accent else colors.card)
                },
            )
            .pressable(onClick, shape = CircleShape)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            color = if (selected) colors.onAccent else colors.text,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}
