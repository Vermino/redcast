package com.oak404.redcast.data

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * The phone's own record of taste and saved lists. Nothing here leaves the device.
 *
 * Each of the big records (taste, lists, history and so on) is a file of its own under
 * files/library, so watching a clip rewrites taste and history and leaves the lists alone. They
 * used to be strings in one preferences file, which was rewritten whole on every change; a record
 * still found there is read from it and moved across. The small flags stay in preferences.
 */
class Library(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val dir = File(context.applicationContext.filesDir, "library")

    // Every clip seen changes taste and history, so saves run off the main thread and a burst of
    // changes to one record becomes a single write.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val pendingWrites = HashMap<String, Job>()
    private val pendingValues = HashMap<String, () -> String>()

    /** Records read from the old preferences file, still to be moved to files of their own. */
    private val legacy = HashMap<String, String>()

    private val _lists = MutableStateFlow(readLists())
    val lists: StateFlow<Map<String, List<Gif>>> = _lists.asStateFlow()

    private val _taste = MutableStateFlow(readTaste())
    val taste: StateFlow<Taste> = _taste.asStateFlow()

    private val _settings = MutableStateFlow(readSettings())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private val _history = MutableStateFlow(readGifs(KEY_HISTORY))
    val history: StateFlow<List<Gif>> = _history.asStateFlow()

    private val _searches = MutableStateFlow(readStrings(KEY_SEARCHES))
    val searches: StateFlow<List<String>> = _searches.asStateFlow()

    private val _savedSearches = MutableStateFlow(readSavedSearches())

    /** Searches kept on the Searches tab, newest saved first. */
    val savedSearches: StateFlow<List<SavedSearch>> = _savedSearches.asStateFlow()

    init {
        // After every record above has been read: move the old ones across, unless a newer save
        // of the same record gets there first.
        if (synchronized(legacy) { legacy.isNotEmpty() }) writer.launch { moveLegacy() }
    }

    // One mover at a time, so flush() returns only once a move already under way has finished.
    @Synchronized
    private fun moveLegacy() {
        while (true) {
            val (key, text) = synchronized(legacy) {
                legacy.entries.firstOrNull()?.let { it.key to it.value }?.also { legacy.remove(it.first) }
            } ?: return
            write(key, text, onlyIfAbsent = true)
        }
    }

    var ageConfirmed: Boolean
        get() = prefs.getBoolean(KEY_AGE, false)
        set(value) = prefs.edit().putBoolean(KEY_AGE, value).apply()

    var lastUpdateCheckMs: Long
        get() = prefs.getLong(KEY_UPDATE_CHECK, 0L)
        set(value) = prefs.edit().putLong(KEY_UPDATE_CHECK, value).apply()

    var skippedVersion: String?
        get() = prefs.getString(KEY_SKIPPED_VERSION, null)
        set(value) = prefs.edit().putString(KEY_SKIPPED_VERSION, value).apply()

    var sortHintSeen: Boolean
        get() = prefs.getBoolean(KEY_SWIPE_HINT, false)
        set(value) = prefs.edit().putBoolean(KEY_SWIPE_HINT, value).apply()

    var localLikeHintSeen: Boolean
        get() = prefs.getBoolean(KEY_LOCAL_LIKE_HINT, false)
        set(value) = prefs.edit().putBoolean(KEY_LOCAL_LIKE_HINT, value).apply()

    var seededFromLikes: Boolean
        get() = prefs.getBoolean(KEY_SEEDED, false)
        set(value) = prefs.edit().putBoolean(KEY_SEEDED, value).apply()

    fun updateTaste(change: (Taste) -> Taste) {
        _taste.value = change(_taste.value)
        persist(KEY_TASTE) { _taste.value.toJson().toString() }
    }

    fun updateSettings(change: (Settings) -> Settings) {
        _settings.value = change(_settings.value)
        persist(KEY_SETTINGS) { _settings.value.toJson().toString() }
    }

    fun addToHistory(gif: Gif) = saveHistory(pushRecent(_history.value, gif, MAX_HISTORY) { a, b -> a.id == b.id })

    fun clearHistory() {
        saveHistory(emptyList())
        updateTaste { it.copy(recent = emptyList()) }
    }

    fun addSearch(text: String) = saveSearches(pushRecent(_searches.value, text, MAX_SEARCHES))

    fun clearSearches() = saveSearches(emptyList())

    /** Keeps [query] on the Searches tab; clips posted before [nowSec] don't count as new. */
    fun saveSearch(query: SearchQuery, nowSec: Long) {
        if (_savedSearches.value.none { it.query == query }) {
            saveSavedSearches(listOf(SavedSearch(query, nowSec)) + _savedSearches.value)
        }
    }

    fun unsaveSearch(query: SearchQuery) = saveSavedSearches(_savedSearches.value.filterNot { it.query == query })

    /** Opening a saved search catches it up, so only clips posted after now count as new. */
    fun markSearchSeen(query: SearchQuery, nowSec: Long) {
        if (_savedSearches.value.none { it.query == query }) return
        saveSavedSearches(_savedSearches.value.map { if (it.query == query) it.copy(seenUpTo = nowSec) else it })
    }

    private fun saveSavedSearches(searches: List<SavedSearch>) {
        _savedSearches.value = searches
        persist(KEY_SAVED_SEARCHES) { savedSearchesJson(_savedSearches.value).toString() }
    }

    /** Everything kept here. Sign-in tokens live in a separate store and are never included. */
    fun exportJson(): JSONObject = JSONObject()
        .put("app", EXPORT_APP)
        .put("settings", _settings.value.toJson())
        .put("taste", _taste.value.toJson())
        .put("lists", listsJson(_lists.value))
        .put("history", gifsJson(_history.value))
        .put("searches", JSONArray(_searches.value))
        .put("savedSearches", savedSearchesJson(_savedSearches.value))

    /**
     * Folds an [exportJson] file into what's here. Lists, history, searches and taste are merged,
     * so nothing on this phone is lost; settings are taken from the file.
     */
    fun importJson(json: JSONObject): ImportResult {
        if (EXPORT_KEYS.none(json::has)) throw IOException("That file isn't a Redcast export")
        val imported = readExport(json)

        imported.settings?.let { settings -> updateSettings { settings } }
        imported.taste?.let { taste -> updateTaste { it.mergedWith(taste) } }
        saveLists(mergeLists(_lists.value, imported.lists))
        saveHistory(mergeRecent(_history.value, imported.history, MAX_HISTORY) { it.id })
        saveSearches(mergeRecent(_searches.value, imported.searches, MAX_SEARCHES) { it })
        saveSavedSearches(mergeRecent(_savedSearches.value, imported.savedSearches, Int.MAX_VALUE) { it.query })

        return ImportResult(
            lists = imported.lists.size,
            clips = imported.lists.values.sumOf { it.size },
            history = imported.history.size,
            savedSearches = imported.savedSearches.size,
            mutedWords = imported.taste?.mutedWords?.size ?: 0,
        )
    }

    private fun saveHistory(gifs: List<Gif>) {
        _history.value = gifs
        persist(KEY_HISTORY) { gifsJson(_history.value).toString() }
    }

    private fun saveSearches(searches: List<String>) {
        _searches.value = searches
        persist(KEY_SEARCHES) { JSONArray(_searches.value).toString() }
    }

    fun addToList(name: String, gif: Gif) {
        val existing = _lists.value[name].orEmpty()
        if (existing.none { it.id == gif.id }) saveLists(_lists.value + (name to existing + gif))
    }

    fun removeFromList(name: String, gifId: String) {
        val remaining = _lists.value[name].orEmpty().filterNot { it.id == gifId }
        saveLists(_lists.value + (name to remaining))
    }

    private fun saveLists(lists: Map<String, List<Gif>>) {
        _lists.value = lists
        persist(KEY_LISTS) { listsJson(_lists.value).toString() }
    }

    /** Saves the latest value of [key] shortly after the last change to it. */
    private fun persist(key: String, value: () -> String) {
        synchronized(pendingWrites) {
            pendingWrites[key]?.cancel()
            pendingValues[key] = value
            pendingWrites[key] = writer.launch {
                delay(WRITE_DELAY_MS)
                val latest = synchronized(pendingWrites) { pendingValues.remove(key) } ?: return@launch
                write(key, latest())
            }
        }
    }

    /**
     * Writes anything still waiting, now. Called as the app leaves the screen, since Android may
     * end the process any time after that and the wait before a save would lose the last change.
     */
    fun flush() {
        val waiting = synchronized(pendingWrites) {
            pendingWrites.values.forEach { it.cancel() }
            pendingWrites.clear()
            pendingValues.toMap().also { pendingValues.clear() }
        }
        waiting.forEach { (key, value) -> write(key, value()) }
        moveLegacy()
    }

    /** The saved text of record [key], or null when there is none. */
    private fun read(key: String): String? {
        val file = File(dir, "$key.json")
        val saved = synchronized(dir) {
            if (file.exists() || File(dir, "$key.json.bak").exists() || File(dir, "$key.json.new").exists()) {
                runCatching { AtomicFile(file).readFully().decodeToString() }.getOrNull()
            } else {
                null
            }
        }
        if (saved != null) return saved
        return prefs.getString(key, null)?.also { synchronized(legacy) { legacy[key] = it } }
    }

    /**
     * Saves record [key] in one step, so a save cut short leaves the last good copy, then drops
     * the copy in the old preferences file. A save that fails keeps what was there before.
     */
    private fun write(key: String, text: String, onlyIfAbsent: Boolean = false) {
        synchronized(dir) {
            val file = File(dir, "$key.json")
            if (onlyIfAbsent && file.exists()) return@synchronized
            dir.mkdirs()
            val atomic = AtomicFile(file)
            val out = try {
                atomic.startWrite()
            } catch (_: IOException) {
                return
            }
            try {
                out.write(text.toByteArray())
                atomic.finishWrite(out)
            } catch (_: IOException) {
                atomic.failWrite(out)
                return
            }
        }
        if (prefs.contains(key)) prefs.edit().remove(key).apply()
    }

    private fun listsJson(lists: Map<String, List<Gif>>) = JSONObject().also { json ->
        lists.forEach { (name, gifs) -> json.put(name, gifsJson(gifs)) }
    }

    private fun gifsJson(gifs: List<Gif>) = JSONArray().also { array -> gifs.forEach { array.put(it.toJson()) } }

    private fun savedSearchesJson(searches: List<SavedSearch>) =
        JSONArray().also { array -> searches.forEach { array.put(it.toJson()) } }

    private fun readSavedSearches(): List<SavedSearch> {
        val array = read(KEY_SAVED_SEARCHES)
            ?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return List(array.length()) { array.optJSONObject(it) }.mapNotNull { it?.let(SavedSearch::fromJson) }
    }

    private fun readSettings(): Settings =
        read(KEY_SETTINGS)?.let { runCatching { settingsFrom(JSONObject(it)) }.getOrNull() } ?: Settings()

    private fun readGifs(key: String): List<Gif> {
        val array = read(key)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return gifsIn(array)
    }

    /** The clips in [array] that can still be read: one bad entry doesn't cost the rest. */
    private fun gifsIn(array: JSONArray): List<Gif> =
        List(array.length()) { array.optJSONObject(it) }
            .mapNotNull { json -> json?.let { runCatching { parseGif(it) }.getOrNull() } }

    private fun readStrings(key: String): List<String> {
        val array = read(key)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return List(array.length()) { array.optString(it) }.filter { it.isNotEmpty() }
    }

    private fun readTaste(): Taste =
        read(KEY_TASTE)?.let { runCatching {
            val json = JSONObject(it)
            val saved = tasteFrom(json)
            if (json.has("likeCredits")) saved else saved.withLegacyLikes(_lists.value["Liked"].orEmpty())
        }.getOrNull() } ?: Taste()

    private fun readLists(): Map<String, List<Gif>> {
        val json = read(KEY_LISTS)
            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
        return json.keys().asSequence().associateWith { name -> json.optJSONArray(name)?.let(::gifsIn).orEmpty() }
    }

    private companion object {
        const val KEY_TASTE = "taste"
        const val KEY_LISTS = "lists"
        const val KEY_SEEDED = "seeded_from_likes"
        const val KEY_SETTINGS = "settings"
        const val KEY_HISTORY = "history"
        const val KEY_SEARCHES = "searches"
        const val KEY_SAVED_SEARCHES = "saved_searches"
        const val EXPORT_APP = "redcast"
        val EXPORT_KEYS = listOf("settings", "taste", "lists", "history", "searches", "savedSearches")
        const val KEY_AGE = "age_confirmed"
        const val KEY_SWIPE_HINT = "swipe_hint_seen"
        const val KEY_LOCAL_LIKE_HINT = "local_like_hint_seen"
        const val KEY_UPDATE_CHECK = "update_check_ms"
        const val KEY_SKIPPED_VERSION = "skipped_version"
        const val MAX_HISTORY = 300
        const val MAX_SEARCHES = 20
        const val WRITE_DELAY_MS = 400L
    }
}

/** What an import brought in, for telling the person. */
data class ImportResult(
    val lists: Int,
    val clips: Int,
    val history: Int,
    val savedSearches: Int,
    val mutedWords: Int,
) {
    val summary: String
        get() = buildList {
            if (lists > 0) add("${plural(lists, "list")} (${plural(clips, "clip")})")
            if (savedSearches > 0) add(plural(savedSearches, "saved search", "saved searches"))
            if (history > 0) add("${plural(history, "clip")} of history")
            if (mutedWords > 0) add(plural(mutedWords, "muted word"))
        }.let { if (it.isEmpty()) "Imported settings and taste" else "Imported " + it.joinToString(", ") }

    private fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"
}

/** An export file read back. Anything missing or unreadable is left out. */
internal class Export(
    val settings: Settings?,
    val taste: Taste?,
    val lists: Map<String, List<Gif>>,
    val history: List<Gif>,
    val searches: List<String>,
    val savedSearches: List<SavedSearch>,
)

internal fun readExport(json: JSONObject): Export {
    // One clip that can't be read, or that points somewhere other than RedGIFs, is left out.
    fun gifs(array: JSONArray?): List<Gif> =
        if (array == null) emptyList() else List(minOf(array.length(), MAX_IMPORT_CLIPS)) { array.optJSONObject(it) }
            .mapNotNull { json -> json?.let { runCatching { parseGif(it) }.getOrNull() } }
            .filter { it.hasSiteMedia() }
    fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else List(array.length()) { array.optString(it) }.filter { it.isNotEmpty() }
    val lists = json.optJSONObject("lists")
    val saved = json.optJSONArray("savedSearches")
    return Export(
        settings = json.optJSONObject("settings")?.let { runCatching { settingsFrom(it) }.getOrNull() },
        taste = json.optJSONObject("taste")?.let { runCatching { tasteFrom(it) }.getOrNull() },
        lists = lists?.keys()?.asSequence()?.take(MAX_IMPORT_LISTS)?.associateWith { gifs(lists.optJSONArray(it)) }.orEmpty(),
        history = gifs(json.optJSONArray("history")),
        searches = strings(json.optJSONArray("searches")),
        savedSearches = if (saved == null) emptyList() else
            List(saved.length()) { saved.optJSONObject(it) }.mapNotNull { it?.let(SavedSearch::fromJson) },
    )
}

// Far past what anyone keeps, and short of what would make every later launch slow.
private const val MAX_IMPORT_LISTS = 200
private const val MAX_IMPORT_CLIPS = 5000

/** Each list keeps its own clips in order, with the imported ones it lacked added after them. */
internal fun mergeLists(local: Map<String, List<Gif>>, imported: Map<String, List<Gif>>): Map<String, List<Gif>> =
    (local.keys + imported.keys).associateWith { name ->
        val mine = local[name].orEmpty()
        val ids = mine.mapTo(HashSet()) { it.id }
        mine + imported[name].orEmpty().filter { ids.add(it.id) }
    }

/** What's here first, then imported items not already present, up to [limit]. */
internal fun <T, K> mergeRecent(local: List<T>, imported: List<T>, limit: Int, key: (T) -> K): List<T> =
    (local + imported).distinctBy(key).take(limit)

internal fun Taste.toJson(): JSONObject = commitPass().run {
    // Older clients read the combined scores. Keep the base separately so new
    // clients can remove one vote without guessing what was there before.
    JSONObject()
        .put("tags", JSONObject(tagScores))
        .put("creators", JSONObject(creatorScores))
        .put("tagWeights", JSONObject(tagWeights))
        .put("creatorWeights", JSONObject(creatorWeights))
        .apply {
            if (credits.entries.isNotEmpty() || baseTags != tagScores || baseCreators != creatorScores) {
                put("baseTags", JSONObject(baseTags))
                put("baseCreators", JSONObject(baseCreators))
                put("likeCredits", JSONArray().also { array ->
                    credits.entries.forEach { (id, interest) ->
                        array.put(JSONObject().put("id", id).put("creator", interest.creator).put("tags", JSONArray(interest.tags)))
                    }
                })
            } else put("likeCredits", JSONArray())
        }
        .put("pinned", JSONArray(pinnedTags))
        .put("hiddenGifs", JSONArray(hiddenGifs))
        .put("hiddenCreators", JSONArray(hiddenCreators))
        .put("hiddenTags", JSONArray(hiddenTags))
        .put("mutedWords", JSONArray(mutedWords))
        .put("seen", JSONArray(seen))
        .put("recent", JSONArray().also { array ->
            recent.forEach { entry ->
                array.put(JSONObject().put("id", entry.id).put("at", entry.atSec).put("likeOnly", entry.likeOnly)
                    .put("creator", entry.topic.creator).put("tags", JSONArray(entry.topic.tags)))
            }
        })
}

internal fun tasteFrom(json: JSONObject) = Taste(
    baseTags = json.scores(if (json.has("baseTags")) "baseTags" else "tags"),
    baseCreators = json.scores(if (json.has("baseCreators")) "baseCreators" else "creators"),
    tagWeights = json.weights("tagWeights"),
    creatorWeights = json.weights("creatorWeights"),
    credits = LikeCredits(buildMap {
        val array = json.optJSONArray("likeCredits") ?: return@buildMap
        for (index in (array.length() - LikeCredits.LIMIT).coerceAtLeast(0) until array.length()) {
            val entry = array.optJSONObject(index) ?: continue
            val id = entry.optString("id").takeIf(String::isNotBlank) ?: continue
            put(id, Interest(entry.optString("creator"), entry.strings("tags").distinct()))
        }
    }),
    pinnedTags = json.strings("pinned"),
    hiddenGifs = json.strings("hiddenGifs").toSet(),
    hiddenCreators = json.strings("hiddenCreators").toSet(),
    hiddenTags = json.strings("hiddenTags").toSet(),
    mutedWords = json.strings("mutedWords").toSet(),
    seen = json.strings("seen"),
    recent = buildList {
        val array = json.optJSONArray("recent") ?: return@buildList
        for (i in 0 until minOf(array.length(), 40)) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
            add(RecentInterest(id, Interest(item.optString("creator"), item.strings("tags")), item.optLong("at"), item.optBoolean("likeOnly")))
        }
    },
)

private fun JSONObject.scores(key: String): Map<String, Double> {
    val scores = optJSONObject(key) ?: return emptyMap()
    return scores.keys().asSequence().associateWith { scores.optDouble(it, 0.0) }.filterValues { !it.isNaN() }
}

private fun JSONObject.weights(key: String): Map<String, Double> = buildMap {
    val weights = optJSONObject(key) ?: return@buildMap
    for (name in weights.keys()) {
        val score = (weights.opt(name) as? Number)?.toDouble() ?: continue
        if (name.isNotBlank() && score.isFinite() && score in 0.0..50.0) put(name, score)
    }
}

private fun JSONObject.strings(key: String): List<String> {
    val array = optJSONArray(key) ?: return emptyList()
    return List(array.length()) { array.optString(it) }.filter { it.isNotEmpty() }
}
