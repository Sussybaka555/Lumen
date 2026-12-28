package com.subhashh.lumen.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Isolated favorites store for Hidden vault items. Never touches MediaStore or visible library
 * favorites, and purges entries when hidden items are unhidden or deleted.
 */
object HiddenFavorites {
    private const val PrefsName = "lumen_hidden_favorites"
    private const val KeyIds = "ids"

    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> get() = _changes

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PrefsName, Context.MODE_PRIVATE)

    @Synchronized
    fun ids(context: Context): Set<Long> =
        prefs(context).getStringSet(KeyIds, emptySet()).orEmpty()
            .mapNotNullTo(HashSet()) { it.toLongOrNull() }

    fun isFavorite(context: Context, id: Long): Boolean = id in ids(context)

    @Synchronized
    fun toggle(context: Context, id: Long): Boolean {
        val current = ids(context).toMutableSet()
        val nowFav = if (id in current) {
            current.remove(id)
            false
        } else {
            current.add(id)
            true
        }
        save(context, current)
        return nowFav
    }

    @Synchronized
    fun setAll(context: Context, targetIds: Collection<Long>, favorite: Boolean) {
        val current = ids(context).toMutableSet()
        if (favorite) current.addAll(targetIds) else current.removeAll(targetIds.toSet())
        save(context, current)
    }

    @Synchronized
    fun purge(context: Context, targetIds: Collection<Long>) {
        if (targetIds.isEmpty()) return
        runCatching { HiddenIndex(context).use { it.purge(targetIds) } }
        val current = ids(context).toMutableSet()
        if (current.removeAll(targetIds.toSet())) {
            save(context, current)
        }
    }

    @Synchronized
    fun remap(context: Context, moves: Map<Long, Long>) {
        runCatching { HiddenIndex(context).use { index -> moves.forEach { (a, b) -> index.move(a.toString(), b.toString()) } } }
        save(context, ids(context).mapTo(HashSet()) { moves[it] ?: it })
    }

    private fun save(context: Context, set: Set<Long>) {
        prefs(context).edit().putStringSet(KeyIds, set.mapTo(HashSet()) { it.toString() }).apply()
        _changes.value += 1
    }
}
