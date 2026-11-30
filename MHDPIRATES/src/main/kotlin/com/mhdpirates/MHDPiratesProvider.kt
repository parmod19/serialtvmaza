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
        "$api/recent?limit=24&page=" to "Recent",
        "$api/movies?sort=recent&limit=24&page=" to "Movies",
        "$api/shows?sort=recent&limit=24&page=" to "Shows"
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

    // mode: "show" (id is a show id), "movie" (id is a movie id), "auto" (id may be a media id)
    private fun JSONObject.toResult(mode: String): SearchResponse? {
        val showId = str("show_id")
        val id = showId ?: str("id", "_id") ?: return null
        val title = (if (showId != null) str("show_title") else null)
            ?: str("title", "name", "filename") ?: return null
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

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val mode = when {
            request.data.contains("/shows") -> "show"
            request.data.contains("/movies") -> "movie"
            else -> "auto"
        }

        // Server ignores sort=recent for shows/movies (returns alphabetical pages),
        // so load all pages on the first request and sort everything by created_at.
        if (request.data.contains("/shows") || request.data.contains("/movies")) {
            if (page > 1) return newHomePageResponse(request.name, emptyList())
            val first = app.get(request.data + 1).text
            val pages = (JSONObject(first).optJSONObject("pagination")?.optInt("pages", 1) ?: 1)
                .coerceIn(1, 50)
            val all = ArrayList<JSONObject>()
            all.addAll(parseList(first))
            for (p in 2..pages) {
                all.addAll(parseList(app.get(request.data + p).text))
            }
            val items = all
                .sortedByDescending { it.optString("created_at", "") }
                .mapNotNull { it.toResult(mode) }
                .dedupe()
            return newHomePageResponse(request.name, items)
        }

        val body = app.get(request.data + page).text
        val items = parseList(body)
            .sortedByDescending { it.optString("created_at", "") }
            .mapNotNull { it.toResult(mode) }
            .dedupe()
        return newHomePageResponse(request.name, items)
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
                val body = app.get("$api/shows/$id/episodes?limit=24&page=$page").text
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

    override suspend fun load(url: String): LoadResponse {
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
