package com.subhashh.lumen.ui.people

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.subhashh.lumen.R
import com.subhashh.lumen.data.GridThumbnail
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.ui.components.DialogAction
import com.subhashh.lumen.ui.components.DialogActionList
import com.subhashh.lumen.ui.components.DialogScrim
import com.subhashh.lumen.ui.components.DialogTitle
import com.subhashh.lumen.ui.components.dialogAlignment
import com.subhashh.lumen.ui.components.dialogCard
import com.subhashh.lumen.ui.components.dialogWidth
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.images.ImageKeys
import com.subhashh.lumen.ui.images.version
import com.subhashh.lumen.ui.theme.Lumen

/** One existing person cluster shown in [PersonPickerDialog], scoped to visible or hidden. */
data class PersonPickOption(
    val id: Long,
    val name: String?,
    val count: Int,
    val cover: MediaItem,
)

/**
 * Theme-aware Glass / Material dialog to assign one or more photos to an existing person cluster
 * (scoped to the active visibility domain) or create a new named person on the spot.
 */
@Composable
fun PersonPickerDialog(
    open: Boolean,
    options: List<PersonPickOption>,
    onPickExisting: (PersonPickOption) -> Unit,
    onCreateNew: (name: String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (open) BackHandler(onBack = onDismiss)
    DialogScrim(open, onDismiss)
    AnimatedVisibility(
        visible = open,
        enter = scaleIn(spring(dampingRatio = 0.8f, stiffness = 600f), initialScale = 0.9f) + fadeIn(tween(140)),
        exit = fadeOut(tween(120)),
    ) {
        val colors = Lumen.colors
        val material = Lumen.material
        val context = LocalContext.current
        var query by remember(open) { mutableStateOf("") }
        val trimmed = query.trim()
        val filtered = remember(options, trimmed) {
            if (trimmed.isEmpty()) options
            else options.filter { it.name?.contains(trimmed, ignoreCase = true) == true }
        }
        val exactMatch = trimmed.isNotEmpty() && options.any { it.name.equals(trimmed, ignoreCase = true) }

        Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .width(dialogWidth(320.dp, typing = true))
                    .dialogCard()
                    .padding(top = if (material) 24.dp else 20.dp),
                horizontalAlignment = dialogAlignment,
            ) {
                DialogTitle(stringResource(R.string.main_assign_to_person), oneLine = true)
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier
                        .padding(horizontal = if (material) 24.dp else 16.dp)
                        .fillMaxWidth()
                        .clip(Lumen.shapes.field)
                        .background(colors.field)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        LumenIcons.Search,
                        contentDescription = null,
                        tint = colors.secondary,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                stringResource(R.string.main_person_picker_hint),
                                color = colors.secondary,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(color = colors.text, fontSize = 14.sp),
                            cursorBrush = SolidColor(colors.accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                ) {
                    if (trimmed.isNotEmpty() && !exactMatch) {
                        item(key = "create") {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onCreateNew(trimmed) }
                                    .padding(horizontal = if (material) 24.dp else 18.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(colors.accent.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        LumenIcons.Add,
                                        contentDescription = null,
                                        tint = colors.accent,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Text(
                                    stringResource(R.string.main_person_create, trimmed),
                                    color = colors.accent,
                                    fontSize = 15.sp,
                                    fontWeight = Lumen.type.emphasis,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            HorizontalDivider(color = colors.divider)
                        }
                    }
                    if (filtered.isEmpty() && trimmed.isEmpty()) {
                        item(key = "empty") {
                            Text(
                                stringResource(R.string.main_person_picker_empty),
                                color = colors.secondary,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = if (material) 24.dp else 18.dp, vertical = 14.dp),
                            )
                        }
                    } else {
                        items(filtered, key = { it.id }) { option ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { onPickExisting(option) }
                                    .padding(horizontal = if (material) 24.dp else 18.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                AsyncImage(
                                    model = remember(option.cover.version) {
                                        ImageRequest.Builder(context)
                                            .data(GridThumbnail(option.cover, 128))
                                            .size(128, 128)
                                            .memoryCacheKey(ImageKeys.thumb(option.cover, 128))
                                            .build()
                                    },
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(colors.field),
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        option.name ?: stringResource(R.string.main_unnamed_person),
                                        color = colors.text,
                                        fontSize = 15.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        pluralStringResource(R.plurals.main_person_photo_count, option.count, option.count),
                                        color = colors.secondary,
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }
                    }
                }
                DialogActionList(
                    listOf(DialogAction(stringResource(R.string.common_cancel)) { onDismiss() }),
                )
            }
        }
    }
}
