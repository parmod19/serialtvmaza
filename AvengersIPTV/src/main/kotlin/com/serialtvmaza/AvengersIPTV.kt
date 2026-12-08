package com.serialtvmaza

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.net.URLEncoder

class AvengersIPTV(
    private val savedShows: () -> List<Pair<String, String>> = { emptyList() },
    private val copyContentId: (String) -> Unit = {}
) : MainAPI() {
    override var mainUrl = "https://bb.avengersiptv.online"
    override var name = "Avengers IPTV"
    override var lang = "hi"
    override val hasMainPage = true
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    private val watchRoom = "9iSNEukMrtB4CaeA"

    private data class Channel(val name: String, val id: String, val logo: String)

    private val channels = listOf(
        Channel("Hindi", "1271698275", "https://img10.hotstar.com/image/upload/f_auto,q_90,w_384/sources/r1/cms/prod/2939/1793789292939-t"),
        Channel("Kannada", "1271698294", "https://img10.hotstar.com/image/upload/f_auto,q_90,w_384/sources/r1/cms/prod/374/1788795320374-t"),
        Channel("Malayalam", "1271698284", "https://img10.hotstar.com/image/upload/f_auto,q_90,w_384/sources/r1/cms/prod/5711/1789027865711-t"),
        Channel("Telugu", "1271698292", "https://img10.hotstar.com/image/upload/f_auto,q_90,w_384/sources/r1/cms/prod/4962/1794426494962-t"),
        Channel("Bengali", "1271693777", "https://img10.hotstar.com/image/upload/f_auto,q_90,w_384/sources/r1/cms/prod/3868/1788798303868-t"),
        Channel("Tamil", "1271698289", "https://img10.hotstar.com/image/upload/f_auto,q_90,w_384/sources/r1/cms/prod/8143/1789158098143-t")
    )

    private fun channelSearchResults(): List<SearchResponse> = channels.map { channel ->
        newMovieSearchResponse(
            "${channel.name} Live",
            "$watchPage#${channel.id}",
            TvType.Movie
        ) {
            this.posterUrl = channel.logo
        }
    }
    private val watchPage get() = "$mainUrl/watch/$watchRoom"
    private val headers = mapOf(
        "User-Agent" to USER_AGENT,
        "Accept" to "application/json, text/plain, */*",
        "Referer" to "$watchPage/"
    )

    private fun JSONObject.firstText(vararg keys: String): String? {
        for (key in keys) {
            val value = opt(key)
            if (value is String && value.isNotBlank() && value != "null") return value.trim()
            if (value is Number) return value.toString()
        }
        return null
    }

    private fun JSONObject.image(vararg keys: String): String? =
        firstText(*keys)?.let { value ->
            when {
                value.startsWith("//") -> "https:$value"
                value.startsWith("/") -> "$mainUrl$value"
                value.startsWith("http", true) -> value
                else -> null
            }
        }

    private fun collectItems(value: Any?, output: MutableList<JSONObject>, depth: Int = 0) {
        if (value == null || depth > 8) return
        when (value) {
            is JSONObject -> {
                val title = value.firstText("title", "name", "show_name", "content_name", "program_name")
                val id = value.firstText("content_id", "id", "stream_id", "video_id", "item_id")
                val explicitUrl = value.firstText("url", "link", "watch_url", "href", "permalink")
                if (!title.isNullOrBlank() && (!id.isNullOrBlank() || !explicitUrl.isNullOrBlank())) output.add(value)
                val keys = value.keys()
                while (keys.hasNext()) collectItems(value.opt(keys.next()), output, depth + 1)
            }
            is JSONArray -> for (i in 0 until value.length()) collectItems(value.opt(i), output, depth + 1)
        }
    }

    private fun parseSearch(body: String): List<SearchResponse> {
        val root = runCatching { JSONTokener(body).nextValue() }.getOrNull() ?: return emptyList()
        val objects = mutableListOf<JSONObject>()
        collectItems(root, objects)
        return objects.mapNotNull { item ->
            val title = item.firstText("title", "name", "show_name", "content_name", "program_name")
                ?: return@mapNotNull null
            val id = item.firstText("content_id", "id", "stream_id", "video_id", "item_id")
            val rawUrl = item.firstText("url", "link", "watch_url", "href", "permalink")
            val kind = item.firstText("kind", "series_kind", "content_type", "type").orEmpty()
            val isSeries = kind.contains("serial", true) || kind.contains("series", true)
            val resultUrl = when {
                !rawUrl.isNullOrBlank() && rawUrl.startsWith("http", true) -> rawUrl
                !rawUrl.isNullOrBlank() && rawUrl.startsWith("/") -> "$mainUrl$rawUrl"
                !id.isNullOrBlank() && isSeries -> "$watchPage/series?content_id=$id"
                !id.isNullOrBlank() -> "$watchPage#$id"
                else -> return@mapNotNull null
            }
            val poster = item.image("logo", "poster", "poster_url", "posterUrl", "thumbnail", "thumb", "image", "image_url", "cover", "artwork")
            if (isSeries) {
                newTvSeriesSearchResponse(title, resultUrl, TvType.TvSeries) {
                    this.posterUrl = poster
                }
            } else {
                newMovieSearchResponse(title, resultUrl, TvType.Movie) {
                    this.posterUrl = poster
                }
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) return newHomePageResponse(request.name, emptyList(), false)
        val savedList = savedShows().map { (title, id) ->
            newTvSeriesSearchResponse(title, "$watchPage/series?content_id=$id", TvType.TvSeries)
        }
        val lists = buildList {
            if (savedList.isNotEmpty()) add(HomePageList("Saved Shows", savedList))
            add(HomePageList("Live Channels", channelSearchResults()))
        }
        return newHomePageResponse(lists, false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val response = app.get("$watchPage/search?q=$encoded", headers = headers)
        return parseSearch(response.text)
    }

    override suspend fun load(url: String): LoadResponse? {
        if (url.contains("/series?")) {
            Regex("[?&]content_id=([A-Za-z0-9_-]+)").find(url)?.groupValues?.getOrNull(1)?.let { id -> runCatching { copyContentId(id) } }
            val response = app.get(url, headers = headers)
            val root = runCatching { JSONTokener(response.text).nextValue() as? JSONObject }.getOrNull()
                ?: return null
            val title = root.firstText("title", "program_name", "name") ?: "Avengers IPTV Series"
            val poster = root.image("logo", "poster", "poster_url", "image")
            val eps = root.optJSONArray("episodes") ?: JSONArray()
            val episodes = mutableListOf<Episode>()
            for (i in 0 until eps.length()) {
                val ep = eps.optJSONObject(i) ?: continue
                val id = ep.firstText("content_id", "id") ?: continue
                val epTitle = ep.firstText("title", "name") ?: "Episode ${i + 1}"
                val epPoster = ep.image("logo", "thumbnail", "poster", "image") ?: poster
                val epNo = ep.optInt("episode_no", i + 1)
                val seasonNo = ep.optInt("season_no", 1)
                val details = listOfNotNull(
                    ep.firstText("air_date"),
                    ep.firstText("duration"),
                    ep.firstText("description")
                ).joinToString(" • ").ifBlank { null }
                episodes.add(newEpisode("$watchPage/play?content_id=$id") {
                    this.name = epTitle
                    this.episode = epNo
                    this.season = seasonNo
                    this.posterUrl = epPoster
                    this.description = details
                })
            }
            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
            }
        }

        val response = app.get(url.substringBefore("#"), headers = headers)
        val doc = response.document
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")?.text()?.takeIf { it.isNotBlank() }
            ?: "Avengers IPTV"
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
        }
    }

    private fun collectPlayableUrls(value: Any?, output: MutableSet<String>, depth: Int = 0) {
        if (value == null || depth > 10) return
        when (value) {
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext()) collectPlayableUrls(value.opt(keys.next()), output, depth + 1)
            }
            is JSONArray -> for (i in 0 until value.length()) collectPlayableUrls(value.opt(i), output, depth + 1)
            is String -> {
                val candidate = value.trim().replace("\\u0026", "&")
                if (candidate.startsWith("http", true) &&
                    (candidate.contains(".m3u8", true) || candidate.contains(".mp4", true) || candidate.contains(".mpd", true) || candidate.contains(".ts", true)) &&
                    !candidate.contains("/drmproxy/", true) &&
                    !candidate.contains(".m4s", true) &&
                    !candidate.contains("license", true)
                ) output.add(candidate)
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val playUrl = if (data.contains("/play?")) data.substringBefore("#") else {
            val contentId = Regex("(?:#|[?&]content_id=)([A-Za-z0-9_-]+)")
                .find(data)?.groupValues?.getOrNull(1) ?: return false
            "$watchPage/play?content_id=$contentId"
        }

        val response = app.get(playUrl, headers = headers)
        val media = linkedSetOf<String>()
        val body = response.text
        val json = runCatching { JSONTokener(body).nextValue() }.getOrNull()
        collectPlayableUrls(json, media)

        if (media.isEmpty()) {
            val doc = Jsoup.parse(body, playUrl)
            doc.select("video[src], video source[src], source[src]").forEach { node ->
                val candidate = node.absUrl("src")
                if ((candidate.contains(".m3u8", true) || candidate.contains(".mp4", true) || candidate.contains(".mpd", true)) &&
                    !candidate.contains("/drmproxy/", true) &&
                    !candidate.contains(".m4s", true) &&
                    !candidate.contains("license", true)
                ) media.add(candidate)
            }
        }

        media.forEach { stream ->
            callback(newExtractorLink(
                name, name, stream,
                when { stream.contains(".m3u8", true) -> ExtractorLinkType.M3U8; stream.contains(".mpd", true) -> ExtractorLinkType.DASH; else -> ExtractorLinkType.VIDEO }
            ) {
                this.referer = watchPage
                this.quality = Qualities.Unknown.value
                this.headers = mapOf("User-Agent" to USER_AGENT, "Referer" to watchPage)
            })
        }
        return media.isNotEmpty()
    }
}
