package com.oak404.redcast.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * How a search is sorted. [api] is the site's own name for the order it's asked for. The site
 * takes trending, latest, top, top7, top28 and score only; where it has no order of the kind,
 * [onPhone] sorts each page of its [api] results here.
 */
enum class SearchOrder(val api: String, val label: String, private val onPhone: Comparator<Gif>? = null) {
    Trending("trending", "Trending"),
    Latest("latest", "Newest"),
    Week("top7", "Top this week"),
    Month("top28", "Top this month"),

    // The site's "top" lists clips by views, of all time. Searches already saved call it AllTime.
    AllTime("top", "Most viewed"),

    Longest("trending", "Longest", compareByDescending { it.durationSec }),

    // A clip of unknown length goes last, not first.
    Shortest("trending", "Shortest", compareBy { if (it.durationSec > 0) it.durationSec else Double.MAX_VALUE }),

    // Asked for by views, the closest the site has, so the much-liked clips come early.
    MostLiked("top", "Most liked", compareByDescending { it.likes }),

    LikesPerView("trending", "Likes per view", compareByDescending { it.likesPerView() }),
    ;

    /** What to tell the viewer when the phone does the sorting; null when the site does. */
    val note: String?
        get() {
            if (onPhone == null) return null
            val results = if (api == "top") "most viewed" else "trending"
            return "Sorted on your phone, as RedGIFs can't. Each page of $results results is sorted separately."
        }

    /** One page of results in this order. Only what's on the page is sorted; nothing more is fetched. */
    fun arrange(page: List<Gif>): List<Gif> = onPhone?.let { page.sortedWith(it) } ?: page
}

/** Likes for each view; below any real share when the views aren't known. */
private fun Gif.likesPerView(): Double = if (views > 0) likes.toDouble() / views else -1.0

/**
 * A search built up in the search bar: clips must have every one of [tags], may match [text],
 * and are dropped when a tag or the description has one of the [exclude] words.
 */
data class SearchQuery(
    val tags: List<String> = emptyList(),
    val exclude: List<String> = emptyList(),
    val text: String = "",
    val order: SearchOrder = SearchOrder.Trending,
) {
    val isEmpty: Boolean get() = tags.isEmpty() && text.isBlank()

    val title: String
        get() = buildList {
            if (tags.isNotEmpty()) add(tags.joinToString(" + "))
            if (text.isNotBlank()) add("\"${text.trim()}\"")
            exclude.forEach { add("−$it") }
        }.joinToString(" ")

    /** Adds [tag] to the tags, or moves it there from the exclusions. */
    fun withTag(tag: String): SearchQuery = copy(
        tags = if (tags.any { it.equals(tag, ignoreCase = true) }) tags else tags + tag,
        exclude = exclude.filterNot { it.equals(tag, ignoreCase = true) },
    )

    fun withExcluded(word: String): SearchQuery = copy(
        tags = tags.filterNot { it.equals(word, ignoreCase = true) },
        exclude = if (exclude.any { it.equals(word, ignoreCase = true) }) exclude else exclude + word,
    )

    fun without(word: String): SearchQuery =
        copy(tags = tags - word, exclude = exclude - word)

    /** The plain listing when one will do, so a single tag can still be pinned or hidden. */
    fun toSource(): FeedSource = when {
        exclude.isEmpty() && order == SearchOrder.Trending && text.isBlank() && tags.size == 1 ->
            FeedSource.Tag(tags.single())
        exclude.isEmpty() && order == SearchOrder.Trending && tags.isEmpty() ->
            FeedSource.Search(text.trim())
        else -> FeedSource.Query(this)
    }

    /** The query string for v2/gifs/search, without paging. */
    fun apiParams(encode: (String) -> String): String = buildList {
        if (tags.isNotEmpty()) add("tags=" + encode(tags.joinToString(",")))
        if (text.isNotBlank()) add("query=" + encode(text.trim()))
        add("order=${order.api}")
    }.joinToString("&")

    fun toJson(): JSONObject = JSONObject()
        .put("tags", JSONArray(tags))
        .put("exclude", JSONArray(exclude))
        .put("text", text)
        .put("order", order.name)

    /** How a recent search is stored: plain text for a text-only search, JSON otherwise. */
    fun toRecent(): String =
        if (tags.isEmpty() && exclude.isEmpty() && order == SearchOrder.Trending) text.trim() else toJson().toString()

    companion object {
        /** Reads back [toRecent]; anything that isn't JSON is a plain text search from before. */
        fun fromRecent(stored: String): SearchQuery {
            if (!stored.startsWith("{")) return SearchQuery(text = stored)
            val json = runCatching { JSONObject(stored) }.getOrNull() ?: return SearchQuery(text = stored)
            return fromJson(json)
        }

        fun fromJson(json: JSONObject): SearchQuery {
            return SearchQuery(
                tags = json.strings("tags"),
                exclude = json.strings("exclude"),
                text = json.optString("text"),
                order = SearchOrder.entries.firstOrNull { it.name == json.optString("order") } ?: SearchOrder.Trending,
            )
        }

        private fun JSONObject.strings(key: String): List<String> {
            val array = optJSONArray(key) ?: return emptyList()
            return List(array.length()) { array.optString(it) }.filter { it.isNotEmpty() }
        }
    }
}

/** The search a listing came from, when it came from one. */
fun searchOf(source: FeedSource): SearchQuery? = when (source) {
    is FeedSource.Query -> source.search
    is FeedSource.Tag -> SearchQuery(tags = source.name.split(",").map { it.trim() }.filter { it.isNotEmpty() })
    is FeedSource.Search -> SearchQuery(text = source.query)
    is FeedSource.Similar -> source.tags.takeIf { it.isNotEmpty() && !source.discover }?.let { SearchQuery(tags = it) }
    else -> null
}

/** A search kept on the Searches tab. [seenUpTo] is when it was last opened, in Unix seconds. */
data class SavedSearch(val query: SearchQuery, val seenUpTo: Long) {
    fun toJson(): JSONObject = JSONObject().put("query", query.toJson()).put("seenUpTo", seenUpTo)

    companion object {
        fun fromJson(json: JSONObject): SavedSearch? {
            val query = json.optJSONObject("query")?.let(SearchQuery::fromJson) ?: return null
            return if (query.isEmpty) null else SavedSearch(query, json.optLong("seenUpTo"))
        }
    }
}

/** Clips posted after [since], from a page sorted newest first. */
internal fun countNew(newestFirst: List<Gif>, since: Long): Int = newestFirst.count { it.created > since }

/**
 * A clip's tags, least common first, for finding more like it. Tags too rare to turn anything
 * up are dropped, and when the sizes are unknown the clip's own order stands.
 */
internal fun distinctiveTags(tags: List<String>, sizes: Map<String, Long>, minSize: Long): List<String> {
    val usable = tags.filter { (sizes[it] ?: 0) >= minSize }.sortedBy { sizes[it] }
    return usable.ifEmpty { tags }
}
