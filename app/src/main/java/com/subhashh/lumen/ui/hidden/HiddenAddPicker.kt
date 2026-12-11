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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.subhashh.lumen.R
import com.subhashh.lumen.data.GridThumbnail
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.ui.components.pressable
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.images.ImageKeys
import com.subhashh.lumen.ui.images.version
import com.subhashh.lumen.ui.theme.Lumen

/**
 * Multi-select gallery picker opened from the Hidden vault's `+` button so the user can select
 * visible photos and videos and hide them into the active vault folder in one flow.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HiddenAddPicker(
    open: Boolean,
    items: List<MediaItem>,
    onConfirm: (List<MediaItem>) -> Unit,
    onDismiss: () -> Unit,
) {
    if (open) BackHandler(onBack = onDismiss)
    AnimatedVisibility(
        visible = open,
        enter = fadeIn(tween(180)) + slideInVertically(spring(dampingRatio = 1f, stiffness = 400f)) { it / 6 },
        exit = fadeOut(tween(160)) + slideOutVertically(tween(200)) { it / 6 },
    ) {
        val colors = Lumen.colors
        val context = LocalContext.current
        var selected by remember(open) { mutableStateOf(emptySet<Long>()) }
        val chosen = remember(items, selected) { items.filter { it.id in selected } }

        Column(
            Modifier
                .fillMaxSize()
                .background(colors.groupedPage)
                .clickable(remember { MutableInteractionSource() }, indication = null) {}
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(44.dp).pressable(onDismiss, shape = CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        LumenIcons.Close,
                        contentDescription = stringResource(R.string.common_cancel),
                        tint = colors.text,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Text(
                    stringResource(R.string.hidden_add_title),
                    style = Lumen.type.dialogTitle,
                    color = colors.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 4.dp, end = 8.dp),
                )
                if (Lumen.material) {
                    Button(
                        onClick = { if (chosen.isNotEmpty()) onConfirm(chosen) },
                        enabled = chosen.isNotEmpty(),
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(R.string.hidden_add_action, chosen.size))
                    }
                } else {
                    val enabled = chosen.isNotEmpty()
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .background(if (enabled) colors.accent else colors.field)
                            .pressable(enabled = enabled, onClick = { onConfirm(chosen) }, shape = CircleShape)
                            .padding(horizontal = 16.dp, vertical = 9.dp),
                    ) {
                        Text(
                            stringResource(R.string.hidden_add_action, chosen.size),
                            color = if (enabled) colors.onAccent else colors.secondary,
                            fontSize = 14.sp,
                            fontWeight = Lumen.type.strong,
                        )
                    }
                }
                Spacer(Modifier.width(4.dp))
            }

            if (items.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.hidden_add_empty),
                        color = colors.secondary,
                        fontSize = 15.sp,
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(104.dp),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(items, key = { it.id }) { item ->
                        val isSelected = item.id in selected
                        Box(
                            Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.field)
                                .then(
                                    if (isSelected) Modifier.border(2.5.dp, colors.accent, RoundedCornerShape(6.dp))
                                    else Modifier,
                                )
                                .clickable {
                                    selected = if (isSelected) selected - item.id else selected + item.id
                                },
                        ) {
                            AsyncImage(
                                model = remember(item.version) {
                                    ImageRequest.Builder(context)
                                        .data(GridThumbnail(item, 256))
                                        .size(256, 256)
                                        .memoryCacheKey(ImageKeys.thumb(item, 256))
                                        .build()
                                },
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (isSelected) {
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(colors.accent),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        LumenIcons.Check,
                                        contentDescription = null,
                                        tint = colors.onAccent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
