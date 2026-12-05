package com.dangalplay

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject
import java.net.URLEncoder

class DangalPlayProvider : MainAPI() {
    override var mainUrl = "http://62.83.131.32:8901"
    override var name = "DangalPlay"
    override var lang = "hi"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)

    private fun api(path: String): JSONObject =
        JSONObject(app.get("$mainUrl$path").text)

    private fun shows(): List<JSONObject> {
        val array = api("/api/shows").optJSONArray("shows") ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), false)
        val results = shows().mapNotNull { show ->
            val id = show.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = show.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            newTvSeriesSearchResponse(title, "show:$id", TvType.TvSeries) {
                this.posterUrl = null
            }
        }
        return newHomePageResponse(request.name, results, false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return shows().mapNotNull { show ->
            val id = show.optString("id")
            val title = show.optString("name")
            if (id.isBlank() || !title.contains(query, ignoreCase = true)) return@mapNotNull null
            newTvSeriesSearchResponse(title, "show:$id", TvType.TvSeries)
        }
    }

    override suspend fun load(url: String): LoadResponse {
        val parts = url.split(":")
        if (parts.firstOrNull() == "episode") {
            val encoded = parts.getOrNull(1).orEmpty()
            val fields = encoded.split("|")
            val stream = fields.getOrNull(0).orEmpty()
            val title = fields.getOrNull(1).orEmpty().ifBlank { "Episode" }
            val poster = fields.getOrNull(2).orEmpty()
            return newMovieLoadResponse(title, url, TvType.Movie, stream) {
                this.posterUrl = poster
            }
        }

        val showId = parts.getOrNull(1) ?: url.removePrefix("show:")
        val show = shows().firstOrNull { it.optString("id") == showId }
        val title = show?.optString("name")?.takeIf { it.isNotBlank() } ?: "DangalPlay Show"
        val seasons = api("/api/shows/${showId}/seasons").optJSONArray("seasons")
        val episodes = mutableListOf<Episode>()
        if (seasons != null) {
            for (i in 0 until seasons.length()) {
                val season = seasons.optJSONObject(i) ?: continue
                val seasonId = season.optString("id")
                if (seasonId.isBlank()) continue
                val eps = api("/api/seasons/${seasonId}/episodes").optJSONArray("episodes") ?: continue
                for (j in 0 until eps.length()) {
                    val ep = eps.optJSONObject(j) ?: continue
                    val stream = ep.optString("hls_url")
                    if (stream.isBlank()) continue
                    val epTitle = ep.optString("title").ifBlank { "Episode ${ep.optInt("ep_num")}" }
                    val poster = ep.optString("thumbnail")
                    val epNum = ep.optInt("ep_num", j + 1)
                    val data = "episode:" + listOf(stream, epTitle, poster, epNum.toString())
                        .joinToString("|")
                    episodes.add(newEpisode(data) {
                        this.name = epTitle
                        this.episode = epNum
                        this.season = i + 1
                        this.posterUrl = poster
                        this.description = ep.optString("start_date").takeIf { it.isNotBlank() }
                    })
                }
            }
        }
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
            this.posterUrl = episodes.firstOrNull()?.posterUrl
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val stream = if (data.startsWith("http")) data else data
        if (!stream.startsWith("http")) return false
        callback(
            newExtractorLink(name, name, stream, ExtractorLinkType.M3U8) {
                this.quality = Qualities.Unknown.value
                this.referer = mainUrl
            }
        )
        return true
    }
}
