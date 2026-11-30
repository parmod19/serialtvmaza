package com.mvapi

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URLEncoder

class MvApiProvider : MainAPI() {
    override var mainUrl = "https://mvapi-production.up.railway.app"
    override var name = "MV API"
    override var lang = "hi"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val api = "$mainUrl/api/v1"

    override val mainPage = mainPageOf(
        "$api/recent?limit=24&page=" to "Recent",
        "$api/trending?limit=24&page=" to "Trending",
        "$api/movies?limit=24&page=" to "Movies",
        "$api/shows?limit=24&page=" to "Shows"
    )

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

    private fun JSONObject.toResult(forceShow: Boolean = false): SearchResponse? {
        val showId = str("show_id")
        val id = showId ?: str("id", "_id") ?: return null
        val title = (if (showId != null) str("show_title") else null)
            ?: str("title", "name", "filename") ?: return null
        val poster = img()
        val t = (str("type") ?: "") + " " + (str("category") ?: "")
        val isShow = forceShow || showId != null || t.contains("show", true) || t.contains("series", true)
        val url = (if (isShow) "show:" else "movie:") + id
        return if (isShow) newTvSeriesSearchResponse(title, url, TvType.TvSeries) { posterUrl = poster }
        else newMovieSearchResponse(title, url, TvType.Movie) { posterUrl = poster }
    }

    private fun List<SearchResponse>.dedupe(): List<SearchResponse> = distinctBy { it.url }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val body = app.get(request.data + page).text
        val forceShow = request.data.contains("/shows")
        val items = parseList(body).mapNotNull { it.toResult(forceShow) }.dedupe()
        return newHomePageResponse(request.name, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val body = app.get("$api/search?q=$q&limit=40").text
        return parseList(body).mapNotNull { it.toResult() }.dedupe()
    }

    override suspend fun load(url: String): LoadResponse {
        val isShow = url.startsWith("show:")
        val id = url.substringAfter(":")

        if (!isShow) {
            val d = JSONObject(app.get("$api/movies/$id").text).optJSONObject("data") ?: JSONObject()
            val title = d.str("title", "name") ?: "Movie"
            val ids = d.mediaIds().ifEmpty { listOf(id) }
            return newMovieLoadResponse(title, url, TvType.Movie, ids.joinToString(",")) {
                posterUrl = d.img()
                plot = d.str("description", "overview", "plot")
                year = d.str("year")?.toIntOrNull()
            }
        }

        val d = JSONObject(app.get("$api/shows/$id").text).optJSONObject("data") ?: JSONObject()
        val title = d.str("title", "name") ?: "Show"
        val eps = parseList(app.get("$api/shows/$id/episodes?limit=500").text).mapNotNull { e ->
            val ids = e.mediaIds()
            if (ids.isEmpty()) return@mapNotNull null
            newEpisode(ids.joinToString(",")) {
                name = e.str("episode_title", "title", "name")
                season = e.str("season")?.toIntOrNull()
                episode = e.str("episode", "episode_number")?.toIntOrNull()
                posterUrl = e.img()
            }
        }.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, eps) {
            posterUrl = d.img()
            plot = d.str("description", "overview", "plot")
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
        val ids = data.split(",").filter { it.isNotBlank() }
        ids.forEachIndexed { i, mid ->
            val q = try {
                val d = JSONObject(app.get("$api/media/$mid").text).optJSONObject("data")
                d?.str("quality")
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
