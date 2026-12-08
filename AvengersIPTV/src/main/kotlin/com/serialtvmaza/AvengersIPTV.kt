package com.serialtvmaza

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.jsoup.Jsoup
import java.net.URLEncoder

class AvengersIPTV : MainAPI() {
    override var mainUrl = "https://bb.avengersiptv.online"
    override var name = "Avengers IPTV"
    override var lang = "hi"
    override val hasMainPage = false
    override val hasDownloadSupport = false
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

    // The site exposes its catalogue search below the watch room URL.
    private val watchRoom = "TKD1UiCGgtAnrOBF"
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
            if (value is Number && value.toString().isNotBlank()) return value.toString()
        }
        return null
    }

    private fun JSONObject.firstImage(): String? =
        firstText("poster", "poster_url", "posterUrl", "thumbnail", "thumb", "image", "image_url", "cover", "artwork")
            ?.let { value ->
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
                val id = value.firstText("id", "content_id", "stream_id", "video_id", "item_id")
                val explicitUrl = value.firstText("url", "link", "watch_url", "href", "permalink")
                if (!title.isNullOrBlank() && (!id.isNullOrBlank() || !explicitUrl.isNullOrBlank())) {
                    output.add(value)
                }
                val keys = value.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    collectItems(value.opt(key), output, depth + 1)
                }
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
            val id = item.firstText("id", "content_id", "stream_id", "video_id", "item_id")
            val rawUrl = item.firstText("url", "link", "watch_url", "href", "permalink")
            val resultUrl = when {
                !rawUrl.isNullOrBlank() && rawUrl.startsWith("http", true) -> rawUrl
                !rawUrl.isNullOrBlank() && rawUrl.startsWith("/") -> "$mainUrl$rawUrl"
                !id.isNullOrBlank() -> "$watchPage#$id"
                else -> return@mapNotNull null
            }
            val poster = item.firstImage()
            newMovieSearchResponse(title, resultUrl, TvType.Movie) {
                this.posterUrl = poster
            }
        }.distinctBy { it.url }
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val response = app.get("$watchPage/search?q=$encoded", headers = headers)
        return parseSearch(response.text)
    }

    override suspend fun load(url: String): LoadResponse? {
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
            is JSONArray -> {
                for (i in 0 until value.length()) collectPlayableUrls(value.opt(i), output, depth + 1)
            }
            is String -> {
                val candidate = value.trim().replace("\\u0026", "&")
                if (candidate.startsWith("http", true) &&
                    (candidate.contains(".m3u8", true) || candidate.contains(".mp4", true)) &&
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
        // The watch-room fragment carries the selected content_id. Ask the site's
        // playback endpoint for a normal stream URL; never unwrap DRM proxy segments.
        val contentId = Regex("(?:#|[?&]content_id=)([A-Za-z0-9_-]+)")
            .find(data)?.groupValues?.getOrNull(1)
        val playUrl = if (data.contains("/play?")) data.substringBefore("#")
            else if (!contentId.isNullOrBlank()) "$watchPage/play?content_id=$contentId"
            else return false

        val response = app.get(playUrl, headers = headers)
        val media = linkedSetOf<String>()
        val body = response.text
        val json = runCatching { JSONTokener(body).nextValue() }.getOrNull()
        collectPlayableUrls(json, media)

        // Some deployments return a player document instead of JSON.
        if (media.isEmpty()) {
            val doc = Jsoup.parse(body, playUrl)
            doc.select("video[src], video source[src], source[src]").forEach { node ->
                val candidate = node.absUrl("src")
                if ((candidate.contains(".m3u8", true) || candidate.contains(".mp4", true)) &&
                    !candidate.contains("/drmproxy/", true) &&
                    !candidate.contains(".m4s", true) &&
                    !candidate.contains("license", true)
                ) media.add(candidate)
            }
        }

        media.forEach { stream ->
            callback(newExtractorLink(
                name, name, stream,
                if (stream.contains(".m3u8", true)) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
            ) {
                this.referer = watchPage
                this.quality = Qualities.Unknown.value
                this.headers = mapOf("User-Agent" to USER_AGENT, "Referer" to watchPage)
            })
        }
        return media.isNotEmpty()
    }
}
