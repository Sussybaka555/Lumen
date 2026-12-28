package com.subhashh.lumen.ui.hidden

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

/**
 * Marks the window secure while [on]: Android then blocks screenshots and screen recordings of it,
 * and shows a blank card in recent apps (Settings → Privacy → Privacy screen shield).
 */
@Composable
fun SecureWhile(on: Boolean) {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(on, window) {
        val flag = WindowManager.LayoutParams.FLAG_SECURE
        val added = on && (window.attributes.flags and flag) == 0
        if (added) window.addFlags(flag)
        onDispose { if (added) window.clearFlags(flag) }
    }
}
