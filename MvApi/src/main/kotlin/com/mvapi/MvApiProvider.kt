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

    private fun parseList(body: String): List<JSONObject> {
        val arr = JSONObject(body).optJSONArray("data") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun JSONObject.toResult(forceShow: Boolean = false): SearchResponse? {
        val id = str("id", "_id") ?: return null
        val title = str("title", "name", "filename") ?: return null
        val poster = str("poster", "poster_url", "thumbnail", "image")
        val t = str("type") ?: ""
        val isShow = forceShow || t.contains("show", true) || t.contains("series", true)
        val url = (if (isShow) "show:" else "movie:") + id
        return if (isShow) newTvSeriesSearchResponse(title, url, TvType.TvSeries) { posterUrl = poster }
        else newMovieSearchResponse(title, url, TvType.Movie) { posterUrl = poster }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val body = app.get(request.data + page).text
        val forceShow = request.data.contains("/shows")
        val items = parseList(body).mapNotNull { it.toResult(forceShow) }
        return newHomePageResponse(request.name, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val body = app.get("$api/search?q=$q&limit=40").text
        return parseList(body).mapNotNull { it.toResult() }
    }

    override suspend fun load(url: String): LoadResponse {
        val isShow = url.startsWith("show:")
        val id = url.substringAfter(":")

        if (!isShow) {
            val d = JSONObject(app.get("$api/movies/$id").text).optJSONObject("data") ?: JSONObject()
            val title = d.str("title", "name") ?: "Movie"
            return newMovieLoadResponse(title, url, TvType.Movie, id) {
                posterUrl = d.str("poster", "poster_url", "thumbnail", "image")
                plot = d.str("description", "overview", "plot")
                year = d.str("year")?.toIntOrNull()
            }
        }

        val d = JSONObject(app.get("$api/shows/$id").text).optJSONObject("data") ?: JSONObject()
        val title = d.str("title", "name") ?: "Show"
        val eps = parseList(app.get("$api/shows/$id/episodes?limit=500").text).mapNotNull { e ->
            val eid = e.str("id", "_id") ?: return@mapNotNull null
            newEpisode(eid) {
                name = e.str("title", "name")
                season = e.str("season")?.toIntOrNull()
                episode = e.str("episode", "episode_number")?.toIntOrNull()
                posterUrl = e.str("poster", "thumbnail", "image")
            }
        }
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, eps) {
            posterUrl = d.str("poster", "poster_url", "thumbnail", "image")
            plot = d.str("description", "overview", "plot")
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        callback(
            newExtractorLink(name, name, "$api/stream/$data") {
                this.quality = Qualities.Unknown.value
            }
        )
        return true
    }
}
