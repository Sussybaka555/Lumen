package com.subhashh.lumen.ui.components

import com.subhashh.lumen.ui.theme.LocalMotion
import androidx.compose.material3.ripple
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import com.subhashh.lumen.ui.theme.LocalStyle

/**
 * Clickable with iOS-style feedback instead of a ripple: shrinks while the finger is down and
 * springs back with a little bounce on release. Use a smaller squish for big surfaces (cards)
 * than for icon buttons. In the Material style it's Android's own feedback: a ripple.
 *
 * [onLongClick]: a finger held on it (a right-click with a mouse), for a card's own menu. The
 * release that follows is swallowed, so holding still opens the menu and doesn't also tap.
 */
fun Modifier.pressable(
    onClick: () -> Unit,
    enabled: Boolean = true,
    pressedScale: Float = 0.88f,
    /** Material's ripple is clipped to this; a softly rounded rectangle when null. */
    shape: Shape? = null,
    onLongClick: (() -> Unit)? = null,
): Modifier = composed {
    val longPress = Modifier.longPress(enabled, onLongClick)
    // Material 3 Expressive: a ripple where the finger is, and a small squeeze.
    if (LocalStyle.current.material) {
        val still = LocalMotion.current.reduce
        val source = remember { MutableInteractionSource() }
        val down by source.collectIsPressedAsState()
        val squeeze by animateFloatAsState(
            targetValue = if (down && enabled && !still) 1f - (1f - pressedScale) * 0.4f else 1f,
            animationSpec = if (down) PressIn else Wobble,
            label = "pressSqueeze",
        )
        return@composed this
            .graphicsLayer {
                scaleX = squeeze
                scaleY = squeeze
            }
            .clip(shape ?: RippleShape)
            // The ripple shows Material's hover layer itself; the pointer turns into a hand.
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .then(longPress)
            .clickable(interactionSource = source, indication = ripple(), enabled = enabled, onClick = onClick)
    }
    // Reduce Motion: still a button, just no squish.
    val reduce = LocalMotion.current.reduce
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // A mouse over it: a soft wash in its own shape, and the pointer as a hand.
    val hovered by interaction.collectIsHoveredAsState()
    // The theme's text colour, faint: white on dark, black on light.
    val wash = com.subhashh.lumen.ui.theme.Lumen.colors.text.copy(alpha = 0.08f)
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduce) pressedScale else 1f,
        animationSpec = if (pressed) PressIn else Release,
        label = "pressScale",
    )
    this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .drawWithContent {
            drawContent()
            if (hovered && enabled) {
                val outline = (shape ?: RippleShape).createOutline(size, layoutDirection, this)
                drawOutline(outline, wash)
            }
        }
        .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
        .then(longPress)
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, onClick = onClick)
}

/**
 * A finger held still on it calls [onLongClick] and swallows the release, so the click that would
 * have followed doesn't happen: a tap still taps, a hold opens the menu instead. A mouse is
 * skipped — its right button arrives as its own event, which [clickable] already handles.
 */
private fun Modifier.longPress(enabled: Boolean, onLongClick: (() -> Unit)?): Modifier {
    if (onLongClick == null) return this
    return composed {
        val haptics = LocalHapticFeedback.current
        pointerInput(enabled, onLongClick) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.type == PointerType.Mouse) return@awaitEachGesture
                // Null when the finger lifts or slides away before it's held long enough.
                val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                held.consume()
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
                // The release is eaten too, so `clickable` sees a cancelled tap, not a click.
                var pressed = true
                while (pressed) {
                    val event = awaitPointerEvent()
                    event.changes.forEach { it.consume() }
                    pressed = event.changes.any { it.pressed }
                }
            }
        }
    }
}

private val RippleShape = RoundedCornerShape(12.dp)

/** Material's release: back with the slightest overshoot. */
private val Wobble = spring<Float>(dampingRatio = 0.75f, stiffness = 500f)

/** Quick and firm going down… */
private val PressIn = spring<Float>(dampingRatio = 1f, stiffness = 1400f)

/** …and a soft bounce coming back up. */
private val Release = spring<Float>(dampingRatio = 0.5f, stiffness = 500f)
