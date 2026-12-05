package com.serialtvmaza

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*

class DesiTV : MainAPI() {
    override var mainUrl = "https://www.desitv.su"
    override var name = "DesiTV"
    override val hasMainPage = true
    override var lang = "hi"
    override val supportedTypes = setOf(TvType.TvSeries)

    private fun org.jsoup.nodes.Element.firstText(vararg selectors: String): String? =
        selectors.firstNotNullOfOrNull { selectFirst(it)?.text()?.trim()?.takeIf(String::isNotBlank) }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val doc = app.get(mainUrl + "/page/" + page + "/").document
        val items = doc.select("article, .post, .movie-item, .item").mapNotNull { card ->
            val a = card.selectFirst("a[href]") ?: return@mapNotNull null
            val href = a.absUrl("href")
            val title = card.firstText("h2", "h3", ".title", "img[alt]") ?: a.text().trim()
            if (href.isBlank() || title.isBlank()) return@mapNotNull null
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                posterUrl = card.selectFirst("img")?.let {
                    it.absUrl("src").ifBlank { it.absUrl("data-src") }
                }
            }
        }
        return newHomePageResponse(listOf(HomePageList("Latest", items)), hasNext = items.isNotEmpty())
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val doc = app.get(mainUrl + "/?s=" + query.replace(" ", "+")).document
        return doc.select("article, .post, .movie-item, .item").mapNotNull { card ->
            val a = card.selectFirst("a[href]") ?: return@mapNotNull null
            val href = a.absUrl("href")
            val title = card.firstText("h2", "h3", ".title", "img[alt]") ?: a.text().trim()
            if (href.isBlank() || title.isBlank()) return@mapNotNull null
            newTvSeriesSearchResponse(title, href, TvType.TvSeries) {
                posterUrl = card.selectFirst("img")?.let {
                    it.absUrl("src").ifBlank { it.absUrl("data-src") }
                }
            }
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        val doc = app.get(url).document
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
        // No Turnstile solving or bypass: only inspect media exposed to this HTTP session.
        val doc = app.get(data).document
        val candidates = linkedSetOf<String>()
        doc.select("video[src], video source[src], source[src], iframe[src]").forEach {
            val value = it.absUrl("src")
            if (value.startsWith("http")) candidates.add(value)
        }
        doc.select("a[href]").map { it.absUrl("href") }
            .filter { it.contains("getlink.php") || it.contains("/hls/play.php") }
            .forEach { launchUrl ->
                runCatching {
                    val response = app.get(launchUrl, referer = data)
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
