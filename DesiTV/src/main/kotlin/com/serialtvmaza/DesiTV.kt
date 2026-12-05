package com.serialtvmaza

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*

class DesiTV : MainAPI() {
    override var mainUrl = "https://www.desitv.su"
    override var name = "DesiTV"
    override val hasMainPage = true
    override var lang = "hi"
    override val supportedTypes = setOf(TvType.TvSeries)

    private val episodePath = Regex("/[^/]+/[a-f0-9]{16}/?$", RegexOption.IGNORE_CASE)
    private val siteHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.9,hi;q=0.8"
    )

    private fun extractEpisodes(doc: org.jsoup.nodes.Document): List<SearchResponse> {
        return doc.select("a[href]").mapNotNull { a ->
            val href = a.absUrl("href").substringBefore("#")
            val parsed = runCatching { java.net.URI(href) }.getOrNull()
                ?: return@mapNotNull null
            val host = parsed.host?.lowercase().orEmpty()
            val path = parsed.path.orEmpty()
            if (!(host == "desitv.su" || host.endsWith(".desitv.su")) ||
                !episodePath.matches(path)
            ) {
                return@mapNotNull null
            }

            val title = a.text().trim()
                .ifBlank { a.attr("title").trim() }
                .ifBlank { a.selectFirst("img")?.attr("alt")?.trim().orEmpty() }
                .ifBlank { a.parent()?.text()?.trim().orEmpty() }
                .ifBlank { a.parent()?.parent()?.text()?.trim().orEmpty() }
            if (title.isBlank()) return@mapNotNull null

            val image = a.selectFirst("img")
                ?: a.parent()?.selectFirst("img")
                ?: a.parent()?.parent()?.selectFirst("img")
            val poster = image?.let {
                it.absUrl("src").ifBlank { it.absUrl("data-src") }
            }?.takeIf { it.startsWith("http") }

            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                posterUrl = poster
            }
        }.distinctBy { it.url }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val pageUrl = if (page <= 1) mainUrl else "$mainUrl/page/$page/"
        val doc = app.get(pageUrl, headers = siteHeaders).document
        val items = extractEpisodes(doc)
        return newHomePageResponse(
            listOf(HomePageList("Latest Episodes", items)),
            hasNext = doc.select("a[href]").any {
                it.absUrl("href").contains("/page/${page + 1}/")
            }
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = java.net.URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/?s=$encoded", headers = siteHeaders).document
        return extractEpisodes(doc)
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url, headers = siteHeaders).document
        val title = doc.selectFirst("meta[property=og:title]")?.attr("content")
            ?.substringBefore(" - ")?.trim()
            ?: doc.selectFirst("h1")?.text()?.trim()
            ?: return null
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
        val episode = newEpisode(url) {
            name = title
            posterUrl = poster
        }
        return newTvSeriesLoadResponse(title, url, TvType.TvSeries, listOf(episode)) {
            posterUrl = poster
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val doc = app.get(data, headers = siteHeaders).document
        val candidates = linkedSetOf<String>()
        doc.select("video[src], video source[src], source[src], iframe[src]").forEach {
            val value = it.absUrl("src")
            if (value.startsWith("http")) candidates.add(value)
        }
        doc.select("a[href]").map { it.absUrl("href") }
            .filter { it.contains("getlink.php") || it.contains("/hls/play.php") }
            .forEach { launchUrl ->
                runCatching {
                    val response = app.get(launchUrl, referer = data, headers = siteHeaders)
                    response.document.select("video[src], video source[src], source[src]").forEach {
                        val value = it.absUrl("src")
                        if (value.startsWith("http")) candidates.add(value)
                    }
                    val finalUrl = response.url
                    if (finalUrl.startsWith("http") &&
                        (finalUrl.contains(".m3u8") || finalUrl.contains(".mp4"))
                    ) candidates.add(finalUrl)
                }
            }
        candidates.filter { it.contains(".m3u8") || it.contains(".mp4") }.forEach { media ->
            callback(
                newExtractorLink(
                    name, name, media,
                    if (media.contains(".m3u8")) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                ) {
                    this.referer = data
                    this.quality = Qualities.Unknown.value
                }
            )
        }
        return candidates.any { it.contains(".m3u8") || it.contains(".mp4") }
    }
}