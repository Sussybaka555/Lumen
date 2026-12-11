package com.subhashh.lumen.data

import android.content.Context
import com.subhashh.lumen.R
import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable

/** Saveable string keys for every grid the app can show. */
object CollectionKeys {
    const val Library = "library"
    const val Favorites = "favorites"
    const val Videos = "videos"
    const val Screenshots = "screenshots"
    const val RecentlyDeleted = "trash"
    /** Hidden files come from a storage scan, not MediaStore; the caller supplies them. */
    const val Hidden = "hidden"
    const val HiddenFavorites = "hidden:favorites"
    const val HiddenScreenshots = "hidden:screenshots"
    const val HiddenVideos = "hidden:videos"
    fun isHiddenUtility(key: String?) = key == HiddenFavorites || key == HiddenScreenshots || key == HiddenVideos
    /** The current search results; the caller supplies them. */
    const val Search = "search"
    private const val HiddenFolderPrefix = "hidden:"

    /** One folder inside Hidden: its hidden files only. */
    fun hiddenFolder(bucketId: Long) = "$HiddenFolderPrefix$bucketId"

    fun hiddenFolderId(key: String): Long? = key.removePrefix(HiddenFolderPrefix).toLongOrNull()
        .takeIf { key.startsWith(HiddenFolderPrefix) }

    private const val HiddenPersonPrefix = "hidden-person:"

    /** One person inside Hidden: their hidden files only. */
    fun hiddenPerson(id: Long) = "$HiddenPersonPrefix$id"

    fun hiddenPersonId(key: String?): Long? =
        key?.takeIf { it.startsWith(HiddenPersonPrefix) }?.removePrefix(HiddenPersonPrefix)?.toLongOrNull()

    /** Every person found in photos (Collections → People → Open). */
    const val People = "people"

    /** Exact copies and the same photo at other sizes (Collections → Utilities → Duplicates). */
    const val Duplicates = "duplicates"

    /** The swipe-through cleaner for screenshots (Collections → Utilities → Swipe Clean). */
    const val ScreenshotClean = "shot-clean"

    private const val StackPrefix = "stack:"

    /** A virtual album stack: several device albums shown as one, files never moved. */
    fun stack(id: Long) = "$StackPrefix$id"

    fun stackId(key: String?): Long? = key?.takeIf { it.startsWith(StackPrefix) }?.removePrefix(StackPrefix)?.toLongOrNull()

    /** Lumen style: the kinds of paper Smart Search found (Utilities → Documents), each a card. */
    const val Documents = "documents"

    /** A kind of document Smart Search finds ("receipt", "ticket"): its own page in the Material style. */
    private const val DocumentPrefix = "docs:"
    fun documents(query: String) = "$DocumentPrefix$query"
    fun documentQuery(key: String?) = key?.takeIf { it.startsWith(DocumentPrefix) }?.removePrefix(DocumentPrefix)
    private const val PersonPrefix = "person:"

    /** One person's photos (Collections → People). */
    fun person(id: Long) = "$PersonPrefix$id"

    fun personId(key: String?): Long? = key?.takeIf { it.startsWith(PersonPrefix) }?.removePrefix(PersonPrefix)?.toLongOrNull()

    private const val EmptyAlbumPrefix = "empty:"

    /** An album made with New Album that has nothing in it yet (so no MediaStore folder). */
    fun emptyAlbum(relativePath: String) = "$EmptyAlbumPrefix$relativePath"

    /** A device folder album, as opposed to a utility or something in Hidden. */
    fun isFolder(key: String?) = key?.startsWith(FolderPrefix) == true

    /** Hidden itself or a folder inside it: everything that must stay behind the lock. */
    fun isHidden(key: String?) = key == Hidden || key?.startsWith(HiddenFolderPrefix) == true || key?.startsWith(HiddenPersonPrefix) == true
    private const val FolderPrefix = "folder:"

    fun folder(bucketId: Long) = "$FolderPrefix$bucketId"

    /** The folder an album key stands for; null for everything else. */
    fun folderId(key: String?): Long? =
        key?.takeIf { it.startsWith(FolderPrefix) }?.removePrefix(FolderPrefix)?.toLongOrNull()

    fun items(key: String, library: List<MediaItem>, trash: List<MediaItem>): List<MediaItem> = when {
        key == Library -> library
        key == Favorites -> library.filter { it.isFavorite }
        key == Videos -> library.filter { it.isVideo }
        key == Screenshots -> library.filter { it.isScreenshot }
        key == RecentlyDeleted -> trash
        key.startsWith(FolderPrefix) -> {
            val id = key.removePrefix(FolderPrefix).toLongOrNull()
            library.filter { it.bucketId == id }
        }
        else -> emptyList()
    }
}

/** Camera RAW file extensions Android can show (DNG fully, the others by their embedded preview). */
internal val RawExtensions = setOf(
    "dng", "cr2", "cr3", "crw", "nef", "nrw", "arw", "sr2", "srf", "raf", "orf", "rw2", "pef", "srw", "x3f", "erf", "kdc", "mrw", "dcr",
)

/** A camera RAW file, by type or, when the type is generic, by extension. */
val MediaItem.isRaw: Boolean
    get() = mimeType == "image/x-adobe-dng" || mimeType.startsWith("image/x-") &&
        name.substringAfterLast('.', "").lowercase() in RawExtensions

internal val MediaItem.isScreenshot: Boolean
    get() = relativePath.contains("screenshot", ignoreCase = true)

/**
 * A photo taken with a camera: camera apps save under DCIM (DCIM/Camera, DCIM/OpenCamera…), where
 * some phones also keep screenshots. By folder, as EXIF isn't read for the whole library.
 */
internal val MediaItem.isCameraPhoto: Boolean
    get() = !isVideo && relativePath.startsWith("DCIM/", ignoreCase = true) && !isScreenshot

@Immutable
data class MediaCollection(
    val key: String,
    val title: String,
    /** Newest item (or the one chosen as cover), or null for an empty collection. */
    val cover: MediaItem?,
    val count: Int,
    /** Folder albums: the folder, e.g. "DCIM/Camera/". Empty for utilities. */
    val relativePath: String = "",
    /** When its newest item was taken; sorts albums by recency. */
    val latestAt: Long = 0,
    val pinned: Boolean = false,
    /** The cover was chosen with Make Album Cover rather than being the newest item. */
    val customCover: Boolean = false,
    /** Albums inside a virtual stack (0 for everything else): its subtitle. */
    val stackAlbums: Int = 0,
    /** The device folder this album is (0 for utilities, stacks and empty albums). */
    val bucketId: Long = 0,
    /** A stack's albums' covers, newest first: the tiles of its 2×2 collage. */
    val stackCovers: List<MediaItem> = emptyList(),
)

/** How the Albums section is ordered; pinned albums always come first. */
enum class AlbumSort(@StringRes val label: Int, @StringRes val forwardLabel: Int, @StringRes val reversedLabel: Int) {
    Recent(R.string.data_album_sort_recent, R.string.data_sort_newest, R.string.data_sort_oldest),
    Name(R.string.data_sort_name, R.string.data_sort_a_z, R.string.data_sort_z_a),
    Count(R.string.data_album_sort_count, R.string.data_sort_most, R.string.data_sort_fewest),
}

/**
 * The user's album arrangement, keyed by folder path so it survives MediaStore id changes:
 * sort order, pinned albums (in pin order), chosen covers (folder → item id), and albums made
 * with New Album that are still empty.
 */
@Immutable
data class AlbumSettings(
    val sort: AlbumSort = AlbumSort.Recent,
    /** [sort] the other way round: oldest, Z to A or fewest first. */
    val reversed: Boolean = false,
    val pinned: List<String> = emptyList(),
    val covers: Map<String, Long> = emptyMap(),
    val created: List<String> = emptyList(),
) {
    /** The same arrangement after a folder moved from [old] to [new]. */
    fun renamed(old: String, new: String): AlbumSettings {
        // Paths end with a slash, so a prefix is the folder itself or something inside it (its
        // subfolders move with it on disk), never a neighbour with a longer name.
        fun moved(path: String) = if (path.startsWith(old)) new + path.substring(old.length) else path
        return copy(
            pinned = pinned.map(::moved),
            covers = covers.mapKeys { (path, _) -> moved(path) },
            created = created.map(::moved),
        )
    }
}

object MediaCollections {

    fun utilities(context: Context, library: List<MediaItem>, trash: List<MediaItem>): List<MediaCollection> =
        listOf(
            CollectionKeys.Favorites to R.string.data_filter_favorites,
            CollectionKeys.Videos to R.string.data_filter_videos,
            CollectionKeys.Screenshots to R.string.data_filter_screenshots,
            CollectionKeys.RecentlyDeleted to R.string.data_recently_deleted,
        ).map { (key, title) ->
            val items = CollectionKeys.items(key, library, trash)
            MediaCollection(key, context.getString(title), items.lastOrNull(), items.size)
        } + listOf(
            // Copies are counted without reading a byte: photos of the same size are the only
            // ones a copy can be, and the count says how many of them are spare. A size of 0
            // means unknown, so those are left out rather than counted as copies of each other.
            MediaCollection(
                key = CollectionKeys.Duplicates,
                title = context.getString(R.string.dup_title),
                cover = null,
                count = library.filter { !it.isVideo && it.size > 0 }
                    .groupBy { it.size }
                    .values
                    .sumOf { it.size - 1 },
            ),
            MediaCollection(
                key = CollectionKeys.ScreenshotClean,
                title = context.getString(R.string.shot_swipe_clean),
                cover = library.lastOrNull { it.isScreenshot },
                count = library.count { it.isScreenshot },
            ),
            MediaCollection(CollectionKeys.Hidden, context.getString(R.string.data_hidden), cover = null, count = LockedCount),
        )

    /** Count shown for Hidden, which stays unknown (and unshown) until unlocked. */
    const val LockedCount = -1

    /**
     * One album per device folder, plus albums made with New Album that are still empty,
     * arranged by [settings]: chosen covers, pinned first (in pin order), then by the sort.
     */
    fun folders(library: List<MediaItem>, settings: AlbumSettings = AlbumSettings()): List<MediaCollection> {
        val real = library.groupBy { it.bucketId }.map { (bucketId, items) ->
            val newest = items.last()
            val path = newest.relativePath
            val chosen = settings.covers[path]?.let { id -> items.firstOrNull { it.id == id } }
            MediaCollection(
                key = CollectionKeys.folder(bucketId),
                title = newest.bucketName,
                cover = chosen ?: newest,
                count = items.size,
                relativePath = path,
                latestAt = newest.takenAt,
                pinned = path in settings.pinned,
                customCover = chosen != null,
                bucketId = bucketId,
            )
        }
        val paths = real.mapTo(HashSet()) { it.relativePath }
        val empty = settings.created.filter { it !in paths }.map { path ->
            MediaCollection(
                key = CollectionKeys.emptyAlbum(path),
                title = path.trimEnd('/').substringAfterLast('/'),
                cover = null,
                count = 0,
                relativePath = path,
                // New albums sort to the top of Recent, where the user expects to find them.
                latestAt = Long.MAX_VALUE,
                pinned = path in settings.pinned,
            )
        }
        return arrange(real + empty, settings)
    }

    /**
     * [folders] plus one entry per virtual stack: the albums inside it shown as a single album,
     * its photos gathered by folder and nothing moved on disk. Arranged with the rest, so a
     * stack sorts like any album (by its newest photo) and dissolves out of the list when the
     * albums inside it are gone.
     *
     * The albums *inside* a stack are left out: they're reached through the stack's own page,
     * so the grid shows each album once. [folders] itself is untouched — callers that need
     * every album (the stack picker, Hidden's folders) pass their own unfiltered list.
     */
    fun withStacks(
        folders: List<MediaCollection>,
        stacks: List<AlbumStack>,
        settings: AlbumSettings = AlbumSettings(),
    ): List<MediaCollection> {
        if (stacks.isEmpty()) return folders
        // Every album that lives inside some stack, by the folder it is.
        val byKey = folders.associateBy { it.key }
        val extra = stacks.mapNotNull { stack ->
            val inside = stack.bucketIds.mapNotNull { byKey[CollectionKeys.folder(it)] }
            if (inside.isEmpty()) return@mapNotNull null
            val covers = inside.mapNotNull { it.cover }
            MediaCollection(
                key = CollectionKeys.stack(stack.id),
                title = stack.title,
                cover = covers.maxByOrNull { it.takenAt },
                count = inside.sumOf { it.count },
                latestAt = inside.maxOfOrNull { it.latestAt } ?: 0L,
                stackAlbums = inside.size,
                // The collage's four tiles: each album's cover, newest first.
                stackCovers = covers.sortedByDescending { it.takenAt },
            )
        }
        if (extra.isEmpty()) return folders
        // Albums inside a stack aren't shown on their own; the stack stands for them.
        val stacked = stacks.flatMapTo(HashSet()) { it.bucketIds }
        val top = folders.filterNot { it.bucketId in stacked }
        return arrange(top + extra, settings)
    }

    /** The albums of a stack, in the order the stack lists them, from every device album. */
    fun stackAlbums(
        folders: List<MediaCollection>,
        stack: AlbumStack,
    ): List<MediaCollection> {
        val byKey = folders.associateBy { it.key }
        return stack.bucketIds.mapNotNull { byKey[CollectionKeys.folder(it)] }
    }

    /** Pinned first (in pin order), then by [settings]'s sort. */
    private fun arrange(albums: List<MediaCollection>, settings: AlbumSettings): List<MediaCollection> {
        val sorted = when (settings.sort) {
            AlbumSort.Recent -> albums.sortedByDescending { it.latestAt }
            AlbumSort.Name -> albums.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
            AlbumSort.Count -> albums.sortedByDescending { it.count }
        }.let { if (settings.reversed) it.reversed() else it }
        val (pinned, rest) = sorted.partition { it.pinned }
        return pinned.sortedBy { settings.pinned.indexOf(it.relativePath) } + rest
    }
}
