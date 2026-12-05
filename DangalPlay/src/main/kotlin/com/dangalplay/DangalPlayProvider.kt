package com.dangalplay

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONObject

class DangalPlayProvider : MainAPI() {
    override var mainUrl = "http://62.83.131.32:8901"
    override var name = "DangalPlay"
    override var lang = "hi"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)

    private suspend fun api(path: String): JSONObject {
        val response = app.get("$mainUrl$path")
        val body = response.text
        return try {
            JSONObject(body)
        } catch (e: Exception) {
            throw Exception("DangalPlay API returned non-JSON for $path (HTTP ${response.code}): ${body.take(160)}", e)
        }
    }

    private suspend fun showPoster(show: JSONObject): String? {
        val keys = listOf("poster", "poster_url", "posterUrl", "thumbnail", "image", "image_url", "cover")
        val direct = keys.firstNotNullOfOrNull { key ->
            show.optString(key).takeIf { it.startsWith("http", ignoreCase = true) }
        }
        if (direct != null) return direct

        // The show list may not include artwork; use the first episode thumbnail instead.
        return runCatching {
            val showId = show.optString("id")
            val seasons = api("/api/shows/$showId/seasons").optJSONArray("seasons")
            val firstSeasonId = seasons?.optJSONObject(0)?.optString("id").orEmpty()
            if (firstSeasonId.isBlank()) return@runCatching null
            val episodes = api("/api/seasons/$firstSeasonId/episodes").optJSONArray("episodes")
            episodes?.optJSONObject(0)?.optString("thumbnail")
                ?.takeIf { it.startsWith("http", ignoreCase = true) }
        }.getOrNull()
    }

    private suspend fun shows(): List<JSONObject> {
        val array = api("/api/shows").optJSONArray("shows") ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), false)
        val results = shows().mapNotNull { show ->
            val id = show.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = show.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val poster = showPoster(show)
            newTvSeriesSearchResponse(title, "$mainUrl/show/$id", TvType.TvSeries) {
                this.posterUrl = poster
            }
        }
        return newHomePageResponse(request.name, results, false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return shows().mapNotNull { show ->
            val id = show.optString("id")
            val title = show.optString("name")
            if (id.isBlank() || !title.contains(query, ignoreCase = true)) return@mapNotNull null
            newTvSeriesSearchResponse(title, "$mainUrl/show/$id", TvType.TvSeries) {
                this.posterUrl = showPoster(show)
            }
        }
    }

    override suspend fun load(url: String): LoadResponse {
        if (url.startsWith("episode|")) {
            val fields = url.removePrefix("episode|").split("|")
            val stream = fields.getOrNull(0).orEmpty()
            val title = fields.getOrNull(1).orEmpty().ifBlank { "Episode" }
            val poster = fields.getOrNull(2).orEmpty()
            return newMovieLoadResponse(title, url, TvType.Movie, stream) {
                this.posterUrl = poster
            }
        }

        val showId = url.substringBefore("?").trimEnd('/').substringAfterLast("/")
        val show = shows().firstOrNull { it.optString("id") == showId }
        val title = show?.optString("name")?.takeIf { it.isNotBlank() } ?: "DangalPlay Show"
        val seasons = api("/api/shows/$showId/seasons").optJSONArray("seasons")
        val episodes = mutableListOf<Episode>()
        if (seasons != null) {
            for (i in 0 until seasons.length()) {
                val season = seasons.optJSONObject(i) ?: continue
                val seasonId = season.optString("id")
                if (seasonId.isBlank()) continue
                val eps = api("/api/seasons/$seasonId/episodes").optJSONArray("episodes") ?: continue
                for (j in 0 until eps.length()) {
                    val ep = eps.optJSONObject(j) ?: continue
                    val stream = ep.optString("hls_url")
                    if (stream.isBlank()) continue
                    val epTitle = ep.optString("title").ifBlank { "Episode ${ep.optInt("ep_num")}" }
                    val poster = ep.optString("thumbnail")
                    val epNum = ep.optInt("ep_num", j + 1)
                    val data = "episode|" + listOf(stream, epTitle, poster, epNum.toString())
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
        val stream = data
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
