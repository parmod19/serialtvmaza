package com.mhdpirates

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URLEncoder

class MHDPiratesProvider : MainAPI() {
    override var mainUrl = "http://62.83.131.32/"
    override var name = "MHDPIRATES"
    override var lang = "hi"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val api = "$mainUrl/api/v1"

    override val mainPage = mainPageOf(
        "$api/home" to "Home"
    )

    private val hexId = Regex("[0-9a-f]{32}")

    private fun JSONObject.str(vararg keys: String): String? {
        for (k in keys) {
            val v = optString(k, "")
            if (v.isNotBlank() && v != "null") return v
        }
        return null
    }

    private fun fixUrl2(u: String?): String? {
        if (u.isNullOrBlank()) return null
        return when {
            u.startsWith("http") -> u
            u.startsWith("/") -> mainUrl + u
            else -> "$mainUrl/$u"
        }
    }

    private fun JSONObject.img(): String? =
        fixUrl2(str("poster", "thumbnail", "poster_url", "image"))

    private fun JSONObject.mediaIds(): List<String> {
        val arr = optJSONArray("media_ids")
        val list = ArrayList<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val v = arr.optString(i, "")
                if (v.isNotBlank()) list.add(v)
            }
        }
        if (list.isEmpty()) str("media_id")?.let { list.add(it) }
        return list
    }

    private fun parseList(body: String): List<JSONObject> {
        val arr = JSONObject(body).optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    // " S20E85" for shows, " E85" if no season; empty for movies
    private fun JSONObject.episodeTag(): String {
        val ep = optInt("episode", 0)
        if (ep <= 0) return ""
        val se = optInt("season", 0)
        return if (se > 0) " S${se}E${ep}" else " E$ep"
    }

    // mode: "show" (id is a show id), "movie" (id is a movie id), "auto" (id may be a media id)
    private fun JSONObject.toResult(mode: String): SearchResponse? {
        val showId = str("show_id")
        val id = showId ?: str("id", "_id") ?: return null
        val baseTitle = (if (showId != null) str("show_title") else null)
            ?: str("title", "name", "filename") ?: return null
        val title = baseTitle + episodeTag()
        val poster = img()
        val t = (str("type") ?: "") + " " + (str("category") ?: "")
        val looksShow = t.contains("show", true) || t.contains("series", true)

        val url: String
        val isShow: Boolean
        when {
            showId != null -> { url = "show:$showId"; isShow = true }
            mode == "show" -> { url = "show:$id"; isShow = true }
            mode == "movie" -> { url = "movie:$id"; isShow = false }
            else -> { url = "media:$id"; isShow = looksShow }
        }
        return if (isShow) newTvSeriesSearchResponse(title, url, TvType.TvSeries) { posterUrl = poster }
        else newMovieSearchResponse(title, url, TvType.Movie) { posterUrl = poster }
    }

    private fun List<SearchResponse>.dedupe(): List<SearchResponse> = distinctBy { it.url }

    private fun JSONObject.created(): String = optString("created_at", "")

    // One card per episode (or per movie): all file qualities are merged under one url.
    private fun groupCards(rows: List<JSONObject>, mode: String): List<SearchResponse> {
        val groups = LinkedHashMap<String, MutableList<JSONObject>>()
        for (r in rows) {
            val isEp = r.optInt("episode", 0) > 0
            val key = if (isEp) {
                "ep|${r.str("show_title", "title", "name", "filename")}|${r.optInt("season", 0)}|${r.optInt("episode", 0)}"
            } else {
                "mv|${r.str("title", "name", "filename")}|${r.str("year")}"
            }
            groups.getOrPut(key) { mutableListOf() }.add(r)
        }
        return groups.values.mapNotNull { list ->
            val rep = list.maxByOrNull { it.optInt("quality_rank", 0) } ?: return@mapNotNull null
            val ids = list.flatMap { it.mediaIds().ifEmpty { listOfNotNull(it.str("id", "_id")) } }.distinct()
            if (ids.isEmpty()) return@mapNotNull null
            val isEp = rep.optInt("episode", 0) > 0
            val baseTitle = rep.str("show_title", "title", "name", "filename") ?: return@mapNotNull null
            val title = if (isEp) baseTitle + rep.episodeTag() else baseTitle
            val poster = rep.img()
            if (isEp) {
                newTvSeriesSearchResponse(title, "groupep:" + ids.joinToString(","), TvType.TvSeries) { posterUrl = poster }
            } else {
                newMovieSearchResponse(title, "groupmv:" + ids.joinToString(","), TvType.Movie) { posterUrl = poster }
            }
        }.dedupe()
    }

    private suspend fun fetchAllJson(url: String, maxPages: Int = 200): ArrayList<JSONObject> {
        val first = app.get(url + "1").text
        val pages = (JSONObject(first).optJSONObject("pagination")?.optInt("pages", 1) ?: 1).coerceIn(1, maxPages)
        val all = ArrayList<JSONObject>()
        all.addAll(parseList(first))
        for (p in 2..pages) all.addAll(parseList(app.get(url + p).text))
        return all
    }

    private suspend fun rowAllPages(url: String, mode: String, maxPages: Int = 200): List<SearchResponse> =
        groupCards(fetchAllJson(url, maxPages).sortedByDescending { it.created() }, mode)

    private suspend fun rowFirstPage(url: String, mode: String): List<SearchResponse> =
        groupCards(parseList(app.get(url).text).sortedByDescending { it.created() }, mode)

    private suspend fun safeRow(block: suspend () -> List<SearchResponse>): List<SearchResponse> =
        try { block() } catch (e: Exception) { emptyList() }

    // Reads a list of names from an endpoint. Accepts ["a","b"], {"data":["a"]}
    // or {"data":[{"name":"a"}]} style responses.
    private suspend fun fetchNames(path: String): List<String> = try {
        val text = app.get("$api/$path").text.trim()
        val arr = if (text.startsWith("[")) org.json.JSONArray(text)
        else JSONObject(text).optJSONArray("data") ?: return emptyList()
        (0 until arr.length()).mapNotNull { i ->
            when (val v = arr.opt(i)) {
                is String -> v
                is JSONObject -> v.str("name", "value", "slug", "title", "label")
                else -> null
            }
        }.filter { it.isNotBlank() }.distinct()
    } catch (e: Exception) {
        emptyList()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(emptyList(), false)

        val lists = ArrayList<HomePageList>()
        fun add(name: String, items: List<SearchResponse>) {
            if (items.isNotEmpty()) lists.add(HomePageList(name, items, isHorizontalImages = true))
        }

        // Fixed rows (fetched once, also used to build OTT rows)
        val recentRows = try { parseList(app.get("$api/recent?page=1").text) } catch (e: Exception) { emptyList() }
        val movieRows = try { fetchAllJson("$api/movies?sort=recent&page=") } catch (e: Exception) { emptyList() }
        val showRows = try { fetchAllJson("$api/shows?sort=recent&page=") } catch (e: Exception) { emptyList() }
        add("Recent", groupCards(recentRows.sortedByDescending { it.created() }, "auto"))
        add("Movies", groupCards(movieRows.sortedByDescending { it.created() }, "movie"))
        add("Shows", groupCards(showRows.sortedByDescending { it.created() }, "show"))

        // OTT rows: one per distinct ott_platform value found in the items
        val allRows = recentRows + movieRows + showRows
        val platforms = allRows.mapNotNull { it.str("ott_platform") }.distinct().take(15)
        for (name in platforms) {
            val rows = allRows.filter { it.str("ott_platform") == name }.sortedByDescending { it.created() }
            add("OTT: $name", groupCards(rows, "auto"))
        }

        // Dynamic rows (languages / categories from server)
        for (name in fetchNames("languages").take(15)) {
            add("Language: $name", safeRow { rowAllPages("$api/search/language?q=${enc(name)}&page=", "auto") })
        }
        // Skip categories that just repeat the fixed rows (show / TV Show / movie / etc.)
        // and merge duplicates like "show" and "TV Show" into one row.
        val covered = setOf(
            "show", "shows", "tv show", "tv shows", "series", "tv series",
            "movie", "movies", "film", "films", "recent"
        )
        val seen = HashSet<String>()
        for (name in fetchNames("categories")) {
            val key = name.trim().lowercase()
            if (key in covered || !seen.add(key)) continue
            if (seen.size > 15) break
            add(name, safeRow { rowAllPages("$api/browse?category=${enc(name)}&page=", "auto") })
        }

        return newHomePageResponse(lists, false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val body = app.get("$api/search?q=$q&limit=40").text
        return parseList(body).mapNotNull { it.toResult("auto") }.dedupe()
    }

    private suspend fun loadMedia(url: String, id: String): LoadResponse {
        val d = try {
            JSONObject(app.get("$api/media/$id").text).optJSONObject("data")
        } catch (e: Exception) {
            null
        } ?: JSONObject()

        val sid = d.str("show_id")
        if (sid != null && sid != id) {
            return loadShow("show:$sid", sid)
        }
        val title = d.str("title", "show_title", "name") ?: "Video"
        return newMovieLoadResponse(title, url, TvType.Movie, id) {
            posterUrl = d.img() ?: fixUrl2("/media/thumb/$id")
            plot = d.str("description", "overview", "plot")
            year = d.str("year")?.toIntOrNull()
        }
    }

    private suspend fun loadShow(url: String, id: String): LoadResponse {
        val d = try {
            JSONObject(app.get("$api/shows/$id").text).optJSONObject("data")
        } catch (e: Exception) {
            null
        } ?: JSONObject()
        val title = d.str("title", "name") ?: "Show"
        val eps = ArrayList<Episode>()
        try {
            var page = 1
            var pages = 1
            while (page <= pages && page <= 40) {
                val body = app.get("$api/shows/$id/episodes?&page=$page").text
                val pg = JSONObject(body).optJSONObject("pagination")
                pages = pg?.optInt("pages", 1) ?: 1
                parseList(body).forEach { e ->
                    val ids = e.mediaIds()
                    if (ids.isNotEmpty()) {
                        eps.add(newEpisode(ids.joinToString(",")) {
                            name = e.str("episode_title", "title", "name")
                            season = e.str("season")?.toIntOrNull()
                            episode = e.str("episode", "episode_number")?.toIntOrNull()
                            posterUrl = e.img()
                        })
                    }
                }
                page++
            }
        } catch (e: Exception) {
        }
        eps.sortWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
        if (eps.isEmpty()) return loadMedia("media:$id", id)

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, eps) {
            posterUrl = d.img()
            plot = d.str("description", "overview", "plot")
        }
    }

    private suspend fun loadGroup(url: String): LoadResponse {
        val ids = hexId.findAll(url).map { it.value }.distinct().toList()
        val data = ids.joinToString(",")
        val d = try {
            JSONObject(app.get("$api/media/${ids.first()}").text).optJSONObject("data")
        } catch (e: Exception) {
            null
        } ?: JSONObject()
        val title = d.str("show_title", "title", "name") ?: "Video"
        val poster = d.img()
        val desc = d.str("description", "overview", "plot")
        return if (url.startsWith("groupep:")) {
            val ep = newEpisode(data) {
                name = d.str("episode_title")
                season = d.str("season")?.toIntOrNull()
                episode = d.str("episode")?.toIntOrNull()
                posterUrl = poster
            }
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, listOf(ep)) {
                posterUrl = poster
                plot = desc
            }
        } else {
            newMovieLoadResponse(title, url, TvType.Movie, data) {
                posterUrl = poster
                plot = desc
                year = d.str("year")?.toIntOrNull()
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        if (url.startsWith("groupep:") || url.startsWith("groupmv:")) return loadGroup(url)
        val id = hexId.find(url)?.value ?: url.substringAfter(":")
        return when {
            url.contains("show:") -> loadShow("show:$id", id)
            url.contains("media:") -> loadMedia("media:$id", id)
            else -> {
                val d = JSONObject(app.get("$api/movies/$id").text).optJSONObject("data") ?: JSONObject()
                val title = d.str("title", "name") ?: "Movie"
                val ids = d.mediaIds().ifEmpty { listOf(id) }
                newMovieLoadResponse(title, "movie:$id", TvType.Movie, ids.joinToString(",")) {
                    posterUrl = d.img()
                    plot = d.str("description", "overview", "plot")
                    year = d.str("year")?.toIntOrNull()
                }
            }
        }
    }

    private fun qualityOf(s: String?): Int {
        val n = Regex("(\\d{3,4})p").find(s ?: "")?.groupValues?.get(1)?.toIntOrNull()
        return n ?: Qualities.Unknown.value
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val ids = hexId.findAll(data).map { it.value }.distinct().toList()
        ids.forEachIndexed { i, mid ->
            val q = try {
                JSONObject(app.get("$api/media/$mid").text).optJSONObject("data")?.str("quality")
            } catch (e: Exception) {
                null
            }
            val label = if (q != null) "$name $q" else "$name ${i + 1}"
            callback(
                newExtractorLink(name, label, "$api/stream/$mid") {
                    this.quality = qualityOf(q)
                }
            )
        }
        return ids.isNotEmpty()
    }
}
