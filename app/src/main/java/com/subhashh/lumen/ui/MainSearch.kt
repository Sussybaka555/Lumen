package com.subhashh.lumen.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.subhashh.lumen.R
import com.subhashh.lumen.ai.SmartSearch
import com.subhashh.lumen.data.HiddenPerson
import com.subhashh.lumen.data.HiddenIndex
import com.subhashh.lumen.data.HiddenFaceStore.Companion.guarded
import com.subhashh.lumen.ui.hidden.PrivateChanges
import com.subhashh.lumen.data.MediaCollection
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.SearchIndex
import com.subhashh.lumen.ui.search.SearchSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What [MainState.searchResults] hands back to [MainScaffold]. */
internal class SearchResults(
    val searchSections: List<SearchSection>?,
    val smartPending: Boolean,
    val personMatches: List<Pair<com.subhashh.lumen.ai.Person, MediaItem>>,
    val hiddenPersonMatches: List<Pair<HiddenPerson, MediaItem>>,
    val unnamedSubject: Pair<com.subhashh.lumen.ai.Person, MediaItem>?,
    val searchAlbums: List<MediaCollection>,
    val searchSuggestions: List<String>,
    val rememberSearch: (String) -> Unit,
    val smartSuggestions: List<Pair<String, MediaItem>>,
)

/**
 * Search, as [MainScaffold] shows it: matches by name, folder and date from an index of the library,
 * by caption and by text read in photos, people of that name, and Smart Search's by what is in the
 * photos; put together into the sections of results, with the albums, people and suggestions that
 * go with them.
 */
@Composable
internal fun MainState.searchResults(
    inHidden: Boolean,
    library: List<MediaItem>?,
    folders: List<MediaCollection>,
    people: List<Pair<com.subhashh.lumen.ai.Person, MediaItem>>,
    allPeople: List<Pair<com.subhashh.lumen.ai.Person, MediaItem>>,
    hidden: List<MediaItem>?,
    hiddenFolders: List<MediaCollection>,
    hiddenUtilities: List<MediaCollection>,
    hiddenPeople: List<Pair<HiddenPerson, MediaItem>>,
    hiddenFavoriteIds: Set<Long> = emptySet(),
): SearchResults {
    // Capture one query per composition. A delayed library job must never reread the vault field.
    val searchQuery = this.searchQuery
    val activeItems = remember(inHidden, library, hidden) {
        if (inHidden) hidden else library?.filter { it.id >= 0L }
    }
    val activeFolders = remember(inHidden, folders, hiddenFolders, hiddenUtilities) {
        if (inHidden) hiddenUtilities + hiddenFolders else folders
    }
    val notes by produceState<Map<String, Pair<String, String>>>(emptyMap(), inHidden, PrivateChanges.revision, searching) {
        value = if (!inHidden || !searching) emptyMap() else withContext(Dispatchers.IO) {
            guarded { HiddenIndex(context).use { it.notes() } }.orEmpty()
        }
    }
    val privateHits by produceState<List<Long>>(emptyList(), inHidden, searching, searchQuery, activeItems, PrivateChanges.revision) {
        value = emptyList()
        val q = searchQuery.trim()
        if (inHidden && searching && q.isNotEmpty()) {
            delay(300)
            value = withContext(Dispatchers.IO) {
                guarded { HiddenIndex(context).use { it.matches(q, activeItems.orEmpty()) } }.orEmpty()
            }
        }
    }
    val hiddenOrigins by produceState<Map<Long, String>>(emptyMap(), inHidden, activeItems, notes) {
        if (!inHidden || activeItems.isNullOrEmpty()) {
            value = emptyMap()
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            val byPath = com.subhashh.lumen.data.vault.VaultPlain.originsSnapshot()
            activeItems.mapNotNull { item ->
                val rel = item.relativePath + item.name
                val photo = notes[item.id.toString()]
                val folder = notes[com.subhashh.lumen.data.CollectionKeys.hiddenFolder(item.bucketId)]
                item.id to listOfNotNull(byPath[rel], photo?.first, photo?.second, folder?.first, folder?.second).joinToString(" ")
            }.toMap()
        }
    }
    // Search: an index rebuilt off the main thread whenever the active scope changes, queried on
    // every keystroke (a few ms). The previous results stay up while the next ones compute.
    val searchIndex by produceState<SearchIndex?>(null, activeItems, hiddenOrigins, hiddenFavoriteIds, inHidden) {
        value = activeItems?.let {
            withContext(Dispatchers.Default) {
                if (inHidden) SearchIndex.build(it, hiddenOrigins, hiddenFavoriteIds)
                else SearchIndex.build(it)
            }
        }
    }
    val keywordResults by produceState<List<MediaItem>?>(null, searchIndex, searchQuery) {
        val index = searchIndex ?: return@produceState
        value = withContext(Dispatchers.Default) { index.search(searchQuery) }
    }
    // "Quoted phrases": only items whose read text or caption has exactly that, like Google Photos.
    val queryPhrases = remember(searchQuery) { com.subhashh.lumen.ai.QueryParts.phrases(searchQuery) }
    // Words read in photos (Settings → Smart Search → Text Read): strictly disabled inside Hidden.
    val textMatches by produceState<List<Long>?>(null, inHidden, searchQuery) {
        if (inHidden) {
            value = null
            return@produceState
        }
        val query = searchQuery.trim()
        val phrases = queryPhrases
        value = if (query.length < 2) null else withContext(Dispatchers.IO) {
            if (!com.subhashh.lumen.ai.OcrModel.installed(context)) null
            else if (phrases != null) com.subhashh.lumen.ai.TextStore.of(context).searchPhrases(phrases)
            else com.subhashh.lumen.ai.TextStore.of(context).search(query)
        }
    }
    // Captions the user wrote (Details → Add a Caption): strictly disabled inside Hidden.
    val captionMatches by produceState<List<Long>?>(null, inHidden, searchQuery) {
        if (inHidden) {
            value = null
            return@produceState
        }
        val query = searchQuery.trim()
        val phrases = queryPhrases
        value = if (query.length < 2) null else withContext(Dispatchers.IO) {
            if (phrases != null) com.subhashh.lumen.data.CaptionStore.of(context).searchPhrases(phrases)
            else com.subhashh.lumen.data.CaptionStore.of(context).search(query)
        }
    }
    // Opening Search loads Smart Search's text model and vectors while the user types (outside Hidden).
    LaunchedEffect(searching, inHidden) { if (searching && !inHidden) SmartSearch.prepare(context) }
    // Smart Search: strictly disabled inside Hidden so visible embeddings never mix with vault search.
    val peopleGroup = remember(inHidden, people, searchQuery) {
        if (inHidden) null else com.subhashh.lumen.ai.QueryParts.people(searchQuery, people.map { it.first })
    }
    val smart by produceState<Pair<String, com.subhashh.lumen.ai.SmartResult?>?>(null, inHidden, searchQuery, peopleGroup) {
        if (inHidden || searchQuery.isBlank()) {
            value = null
            return@produceState
        }
        // Exact text and named groups are answers already; Smart Search would only add guesses.
        if (queryPhrases != null || peopleGroup != null) {
            value = searchQuery to null
            return@produceState
        }
        delay(250)
        value = searchQuery to SmartSearch.search(context, searchQuery.trim())
    }
    val smartHits = if (inHidden) null else smart?.second?.hits
    val smartPending = !inHidden && searchQuery.isNotBlank() && smart?.first != searchQuery &&
        remember(searching, inHidden) { com.subhashh.lumen.ai.ModelDownloads.installed(context) != null }
    // People named like the search (every word starts one of the name's words): strictly scoped.
    val personMatches = remember(inHidden, people, searchQuery, peopleGroup) {
        if (inHidden) return@remember emptyList()
        val terms = SearchIndex.terms(searchQuery)
        val group = peopleGroup
        if (group != null) people.filter { (p, _) -> group.any { it.id == p.id } }
        else if (terms.isEmpty() || queryPhrases != null) emptyList()
        else people.filter { (person, _) ->
            val words = SearchIndex.terms(person.name.orEmpty())
            terms.all { term -> words.any { it.startsWith(term) } }
        }
    }
    val hiddenPersonMatches = remember(inHidden, hiddenPeople, searchQuery) {
        if (!inHidden) return@remember emptyList()
        val terms = SearchIndex.terms(searchQuery)
        if (terms.isEmpty() || queryPhrases != null) emptyList()
        else hiddenPeople.filter { (hp, _) ->
            val words = SearchIndex.terms(hp.name.orEmpty())
            terms.all { term -> words.any { it.startsWith(term) } }
        }
    }
    // Settings → Developer Options → Search Details; read again each time Search opens.
    val searchDetails = remember(searching) { prefs.searchDetails }
    // Exact name, folder and date matches first, then people of that name and photos with the
    // words in them (newest first), then Smart Search's, best first; each photo once.
    // With Search Details, one section per way of matching instead, each complete on its own.
    val searchSections = remember(inHidden, privateHits, keywordResults, captionMatches, personMatches, hiddenPersonMatches, peopleGroup, queryPhrases, textMatches, smartHits, activeItems, searchDetails) {
        // Quoted: exact text only, no name or date matches.
        val keyword = if (queryPhrases != null && !inHidden) emptyList() else keywordResults ?: return@remember null
        val byId = activeItems.orEmpty().associateBy { it.id }
        // A named group: the items all of them are in; one person: theirs.
        val personIds = if (inHidden) {
            hiddenPersonMatches.flatMap { it.first.mediaIds }
        } else {
            peopleGroup?.map { it.mediaIds }?.reduce { a, b -> a intersect b }?.toList()
                ?: personMatches.flatMap { it.first.mediaIds }
        }
        if (!searchDetails || inHidden) {
            val seen = keyword.mapTo(HashSet()) { it.id }
            val ofCaptions = captionMatches.orEmpty().mapNotNull { byId[it] }.filter { seen.add(it.id) }.sortedByDescending { it.takenAt }
            val ofPeople = personIds.mapNotNull { byId[it] }
                .filter { seen.add(it.id) }.sortedByDescending { it.takenAt }
            val ofText = textMatches.orEmpty().mapNotNull { byId[it] }.filter { seen.add(it.id) }.sortedByDescending { it.takenAt }
            val ofSmart = smartHits.orEmpty().mapNotNull { hit -> byId[hit.mediaId]?.takeIf { seen.add(it.id) } }
            return@remember listOf(SearchSection(SearchSection.All, 0, keyword.filter { it.id in byId } + ofCaptions + ofPeople + ofText + ofSmart +
                (if (inHidden) privateHits.mapNotNull { byId[it] }.filter { seen.add(it.id) } else emptyList())))
        }
        listOf(
            SearchSection(SearchSection.Names, R.string.main_search_section_names, keyword),
            SearchSection("captions", R.string.main_search_section_captions, captionMatches.orEmpty().mapNotNull { byId[it] }.sortedByDescending { it.takenAt }),
            SearchSection(
                SearchSection.People, R.string.main_people,
                personIds.distinct().mapNotNull { byId[it] }.sortedByDescending { it.takenAt },
            ),
            SearchSection(
                SearchSection.Text, R.string.main_search_section_text,
                textMatches.orEmpty().mapNotNull { byId[it] }.sortedByDescending { it.takenAt },
            ),
            SearchSection(
                SearchSection.Smart, R.string.main_search_section_smart, smartHits.orEmpty().mapNotNull { byId[it.mediaId] },
                scores = smartHits.orEmpty().associate { it.mediaId to it.score },
            ),
        )
    }
    LaunchedEffect(searchQuery) { searchExpanded = emptySet() }
    // A face group, not yet named, that Smart Search's matches are about: offered in the People row.
    // Smart Search's result is from before any naming, so once it's named it shows as a match instead.
    val unnamedSubject = remember(inHidden, smart, allPeople) {
        if (inHidden) return@remember null
        val id = smart?.second?.unnamedSubject?.id ?: return@remember null
        allPeople.firstOrNull { it.first.id == id && !it.first.hidden && it.first.name == null }
    }
    val searchAlbums = remember(activeFolders, searchQuery, notes, inHidden) {
        val terms = SearchIndex.terms(searchQuery)
        if (terms.isEmpty()) emptyList()
        else activeFolders.filter { album ->
            val extra = if (inHidden) notes[album.key] else null
            val words = SearchIndex.terms(listOfNotNull(album.title, extra?.first, extra?.second).joinToString(" "))
            terms.all { term -> words.any { SearchIndex.matchScore(term, it) > 0 } }
        }
    }
    val searchSuggestions = remember(inHidden, activeItems, hiddenFolders, activeFolders, notes) {
        if (inHidden) {
            val topHidden = hiddenFolders.filter { it.count > 0 }.sortedByDescending { it.count }.take(4).map { it.title }
            (notes.values.flatMap { it.first.split(",", "،", "，") }.map { it.trim() }.filter { it.isNotEmpty() } + listOf("Videos", "Favorites", "GIFs") + topHidden).distinct()
        } else {
            val years = activeItems.orEmpty().asReversed().asSequence()
                .map { java.util.Calendar.getInstance().apply { timeInMillis = it.takenAt }.get(java.util.Calendar.YEAR).toString() }
                .distinct().take(2).toList()
            // Words the search index knows (in English for now), so they stay untranslated.
            listOf("Videos", "Screenshots", "Favorites") + years + activeFolders.take(3).map { it.title }
        }
    }
    val rememberSearch: (String) -> Unit = { query: String ->
        if (!inHidden) {
            prefs.addRecentSearch(query)
            recentSearches = prefs.recentSearches
        }
    }
    // Suggested searches from what this library has (Smart Search), each with its best photo;
    // strictly disabled inside Hidden.
    val smartSuggestions by produceState<List<Pair<String, MediaItem>>>(emptyList(), searching, inHidden, activeItems) {
        if (!searching || inHidden) {
            value = emptyList()
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            val model = com.subhashh.lumen.ai.ModelDownloads.installed(context) ?: return@withContext emptyList()
            val byId = activeItems.orEmpty().associateBy { it.id }
            com.subhashh.lumen.ai.SearchSuggestions.load(context, model)
                .mapNotNull { s -> byId[s.coverId]?.let { s.term to it } }
                .shuffled()
                .take(8)
        }
    }
    return SearchResults(searchSections, smartPending, personMatches, hiddenPersonMatches, unnamedSubject, searchAlbums, searchSuggestions, rememberSearch, smartSuggestions)
}
