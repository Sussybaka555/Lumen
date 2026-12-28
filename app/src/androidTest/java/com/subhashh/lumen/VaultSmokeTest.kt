package com.subhashh.lumen

import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.subhashh.lumen.data.*
import com.subhashh.lumen.data.vault.VaultFolders
import com.subhashh.lumen.ui.hidden.*
import com.subhashh.lumen.ui.search.SearchScreen
import com.subhashh.lumen.ui.theme.*
import com.subhashh.lumen.ui.transition.PhotoTransition
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

class VaultSmokeTest {
    @Test fun screens() {
        val driver = InstrumentationRegistry.getInstrumentation()
        val context = driver.targetContext
        val activity = driver.startActivitySync(Intent(context, VaultSmokeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as VaultSmokeActivity
        val media = listOf("Beach", "Mirrors").mapIndexed { i, folder ->
            val file = File(context.cacheDir, "vault/$folder/sample.png")
            file.parentFile!!.mkdirs()
            val bitmap = Bitmap.createBitmap(481, 540, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(if (i == 0) Color.CYAN else Color.LTGRAY)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = Color.rgb(255, 201, 146)
            canvas.drawOval(68f, 40f, 410f, 430f, paint)
            paint.color = Color.BLACK
            for (x in listOf(173f, 303f)) canvas.drawCircle(x, 197f, 24f, paint)
            paint.strokeWidth = 12f
            paint.style = Paint.Style.STROKE
            canvas.drawArc(163f, 250f, 314f, 345f, 0f, 180f, false, paint)
            paint.style = Paint.Style.FILL
            paint.textSize = 54f
            canvas.drawText(folder, 115f, 500f, paint)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            MediaItem(id = -11L-i, uri = Uri.fromFile(file), mimeType = "image/png", isVideo = false,
                takenAt = file.lastModified(), durationMs = 0, isFavorite = false, relativePath = "$folder/",
                bucketId = VaultFolders.bucketId("$folder/"), bucketName = folder, width = 481, height = 540,
                modified = 1, name = file.name, size = file.length())
        }
        val groups = hiddenFolders(media)
        val store = HiddenFaceStore.of(context)
        val output = File(context.getExternalFilesDir(null), "screens").apply { mkdirs() }
        for (style in listOf(DesignStyle.Lumen, DesignStyle.Material)) {
            runBlocking { store.reset() }
            var page by mutableStateOf("")
            var people by mutableStateOf(emptyList<Pair<HiddenPerson, MediaItem>>())
            driver.runOnMainSync {
                activity.setContent {
                    CompositionLocalProvider(LocalStyle provides StyleSetting(style)) {
                        LumenTheme {
                            val transition = remember { PhotoTransition() }
                            Surface {
                                if (page == "Search") SearchScreen(query = "", sections = null, lookingInside = false,
                                    expanded = emptySet(), onToggleSection = {}, activeSection = null, albums = emptyList(),
                                    people = emptyList(), unnamed = null, onOpenPerson = {}, onNamePerson = {},
                                    recent = emptyList(), suggested = emptyList(), suggestions = listOf("Beach"),
                                    onClearRecent = {}, gridState = rememberLazyGridState(), contentPadding = PaddingValues(32.dp),
                                    transition = transition, onOpen = { _, _ -> }, onOpenAlbum = {}, onSuggestion = {},
                                    picked = null, columns = 3, onColumnsChange = {}, inHidden = true, privateItems = media)
                                else HiddenScreen(quickRequested = page == "Quick", onQuick = {}, needsAllFiles = { false },
                                    library = emptyList(), visible = media, filter = 0, onFilter = {}, folders = groups,
                                    gridState = rememberLazyGridState(), mediaGrid = rememberLazyGridState(), transition = transition,
                                    peopleGrid = rememberLazyGridState(), mediaColumns = 3, onMediaColumnsChange = {},
                                    onOrganized = {}, contentPadding = PaddingValues(32.dp), onOpen = {}, title = "Hidden",
                                    columns = 2, onColumnsChange = {}, selection = null, onSelectionChange = {}, items = media,
                                    hiddenPeople = people, activeTab = when (page) {
                                        "Media" -> HiddenTab.Media
                                        "People", "Scan" -> HiddenTab.People
                                        else -> HiddenTab.Folders
                                    })
                                if (page == "Info") FolderInfo(setOf(groups.first().collection.key), media.take(1)) {}
                            }
                        }
                    }
                }
            }
            for (name in listOf("Media", "Folders", "Scan", "People", "Quick", "Search", "Info")) {
                if (name == "People") {
                    val label = context.getString(R.string.hidden_scan_action)
                    val node = driver.uiAutomation.rootInActiveWindow
                        ?.findAccessibilityNodeInfosByText(label)?.firstOrNull()
                    val bounds = Rect()
                    node?.getBoundsInScreen(bounds)
                    // Software rendering can expose a frame before the accessibility tree.
                    val view = activity.window.decorView
                    val x = if (bounds.isEmpty) view.width * .5f else bounds.exactCenterX()
                    val y = if (bounds.isEmpty) view.height * .535f else bounds.exactCenterY()
                    val now = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, y, 0)
                        driver.sendPointerSync(event)
                        event.recycle()
                        Thread.sleep(80)
                    }
                    val deadline = now + 15000
                    while (runBlocking { store.remaining(media) } > 0) {
                        check(SystemClock.uptimeMillis() < deadline) { "Scan Faces did not finish" }
                        Thread.sleep(100)
                    }
                    driver.waitForIdleSync()
                    // A deterministic first card even on devices without detection models.
                    store.createAndAssign("Sample", media.map { it.id })
                    people = store.people().map { p -> p to media.first { it.id == p.coverMediaId } }
                    check(people.isNotEmpty())
                }
                driver.runOnMainSync { page = name }
                driver.waitForIdleSync()
                Thread.sleep(1400)
                val shot = checkNotNull(driver.uiAutomation.takeScreenshot())
                File(output, "$style-$name.png").outputStream().use { check(shot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                shot.recycle()
            }
        }
        driver.runOnMainSync { activity.finish() }
    }
}
