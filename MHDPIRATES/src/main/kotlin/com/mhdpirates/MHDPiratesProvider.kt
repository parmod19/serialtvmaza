package com.mhdpirates

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URLEncoder

class MHDPiratesProvider : MainAPI() {
    override var mainUrl = "http://62.83.131.32:9091"
    override var name = "MHDPIRATES"
    override var lang = "hi"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    private val api = "$mainUrl/api/v1"
    private val hexId = Regex("[0-9a-f]{32}")

    override val mainPage = mainPageOf(
        "$api/recent?page=" to "Recently Added",
        "$api/shows?page=" to "All Shows"
    )

    // ---------- helpers ----------

    private fun JSONObject.str(vararg keys: String): String? {
        for (k in keys) {
            val v = optString(k, "")
            if (v.isNotBlank() && v != "null") return v
        }
        return null
    }

    private fun JSONObject.created(): String = optString("created_at", "")

    private fun fixUrl(u: String?): String? {
        if (u.isNullOrBlank()) return null
        return when {
            u.startsWith("http") -> u
            u.startsWith("/") -> mainUrl + u
            else -> "$mainUrl/$u"
        }
    }

    private fun JSONObject.img(): String? = fixUrl(str("poster", "thumbnail", "poster_url", "image"))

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

    // " S20E85" for episodes, " E85" if no season, "" for movies
    private fun JSONObject.episodeTag(): String {
        val ep = optInt("episode", 0)
        if (ep <= 0) return ""
        val se = optInt("season", 0)
        return if (se > 0) " S${se}E${ep}" else " E$ep"
    }

    private fun qualityOf(s: String?): Int {
        val n = Regex("(\\d{3,4})p").find(s ?: "")?.groupValues?.get(1)?.toIntOrNull()
        return n ?: Qualities.Unknown.value
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // Response shape: {"success": true, "data": [...], "pagination": {"pages": N}}
    private fun parseList(body: String): List<JSONObject> {
        val arr = JSONObject(body).optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    // Loads every page of a paginated list. `url` must end with "page=".
    private suspend fun fetchAllJson(url: String, maxPages: Int = 200): List<JSONObject> {
        val first = app.get(url + "1").text
        val pages = (JSONObject(first).optJSONObject("pagination")?.optInt("pages", 1) ?: 1)
            .coerceIn(1, maxPages)
        val all = ArrayList<JSONObject>()
        all.addAll(parseList(first))
        for (p in 2..pages) all.addAll(parseList(app.get(url + p).text))
        return all
    }

    // mode: "show" (id is a show id), "movie" (id is a movie id), "auto" (id may be a media id)
    private fun JSONObject.toResult(mode: String): SearchResponse? {
        val showId = str("show_id")
        val id = showId ?: str("id", "_id") ?: return null
        val baseTitle = (if (showId != null) str("show_title") else null)
            ?: str("title", "name", "filename") ?: return null
        val title = baseTitle + episodeTag()
        val poster = img()
        // This API contains TV shows and episodes only.
        val url = "show:${showId ?: id}"
        return newTvSeriesSearchResponse(title, url, TvType.TvSeries) { posterUrl = poster }
    }

    private fun List<SearchResponse>.dedupe(): List<SearchResponse> = distinctBy { it.url }

    // Newest first, as cards
    private fun rowOf(rows: List<JSONObject>, mode: String): List<SearchResponse> =
        rows.sortedByDescending { it.created() }.mapNotNull { it.toResult(mode) }.dedupe()

    // ---------- home ----------

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(emptyList(), false)

        val lists = ArrayList<HomePageList>()
        fun add(title: String, items: List<SearchResponse>) {
            if (items.isNotEmpty()) lists.add(HomePageList(title, items, isHorizontalImages = true))
        }

        val recentRows = try { fetchAllJson("$api/recent?page=") } catch (e: Exception) { emptyList() }
        val showRows = try { fetchAllJson("$api/shows?page=") } catch (e: Exception) { emptyList() }
        add("Recently Added", rowOf(recentRows + showRows, "show"))
        add("All Shows", rowOf(showRows, "show"))

        for (name in (recentRows + showRows).mapNotNull { it.str("ott_platform") }.distinct().sorted()) {
            add("OTT: $name", rowOf((recentRows + showRows).filter { it.str("ott_platform") == name }, "show"))
        }

        val all = recentRows + showRows
        // Skip category values that duplicate the fixed Movies/Shows rows
        val categories = all.mapNotNull { it.str("category") }.distinct()
            .filterNot { it.equals("movie", true) || it.contains("show", true) || it.contains("trending", true) }
            .take(15)
        for (name in categories) {
            add(name, rowOf(all.filter { it.str("category") == name }, "auto"))
        }

        return newHomePageResponse(lists, false)
    }

    // ---------- search ----------

    override suspend fun search(query: String): List<SearchResponse> {
        val shows = try {
            parseList(app.get("$api/search/shows?q=${enc(query)}").text)
        } catch (e: Exception) {
            emptyList()
        }
        val episodes = try {
            parseList(app.get("$api/search/episodes?q=${enc(query)}").text)
        } catch (e: Exception) {
            emptyList()
        }
        return (shows + episodes).mapNotNull { it.toResult("show") }.dedupe()
    }

    // ---------- load ----------

    private suspend fun loadShow(url: String, id: String): LoadResponse {
        val d = try {
            JSONObject(app.get("$api/shows/$id").text).optJSONObject("data")
        } catch (e: Exception) {
            null
        } ?: JSONObject()
        val title = d.str("title", "name") ?: "Show"

        val episodeRows = ArrayList<JSONObject>()
        try {
            var page = 1
            var pages = 1
            while (page <= pages && page <= 40) {
                val body = app.get("$api/shows/$id/episodes?page=$page").text
                pages = JSONObject(body).optJSONObject("pagination")?.optInt("pages", 1) ?: 1
                episodeRows.addAll(parseList(body))
                page++
            }
        } catch (e: Exception) {
        }

        // The API can return one row per resolution/file. Merge rows belonging
        // to the same season + episode so Cloudstream displays a single episode.
        val groupedEpisodes = episodeRows.groupBy { e ->
            val seasonNo = e.str("season", "season_number")?.toIntOrNull()
            val episodeNo = e.str("episode", "episode_number")?.toIntOrNull()
            if (episodeNo != null) {
                "s${seasonNo ?: 0}:e$episodeNo"
            } else {
                "row:${e.str("id", "_id") ?: e.str("episode_title", "title", "name") ?: episodeRows.indexOf(e)}"
            }
        }

        val eps = groupedEpisodes.values.mapNotNull { rows ->
            val first = rows.first()
            val ids = rows.flatMap { it.mediaIds() }.distinct()
            if (ids.isEmpty()) return@mapNotNull null
            newEpisode(ids.joinToString(",")) {
                name = first.str("episode_title", "title", "name")
                season = first.str("season", "season_number")?.toIntOrNull()
                episode = first.str("episode", "episode_number")?.toIntOrNull()
                posterUrl = first.img()
            }
        }.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))

        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, eps) {
            posterUrl = d.img()
            plot = d.str("description", "overview", "plot")
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val id = hexId.find(url)?.value ?: url.substringAfter(":")
        return loadShow("show:$id", id)
    }

    // ---------- links ----------

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val ids = hexId.findAll(data).map { it.value }.distinct().toList()
        val sources = ids.map { mid ->
            val q = try {
                JSONObject(app.get("$api/media/$mid").text).optJSONObject("data")?.str("quality")
            } catch (e: Exception) {
                null
            }
            Triple(mid, q, qualityOf(q))
        }.sortedByDescending { it.third }

        val qualityCounts = HashMap<String, Int>()
        sources.forEach { (mid, q, quality) ->
            val qualityName = q ?: "Unknown quality"
            val count = (qualityCounts[qualityName] ?: 0) + 1
            qualityCounts[qualityName] = count
            val label = if (count == 1) "$name $qualityName" else "$name $qualityName (Alt $count)"
            callback(
                newExtractorLink(name, label, "$api/stream/$mid") {
                    this.quality = quality
                }
            )
        }
        return sources.isNotEmpty()
    }
}
