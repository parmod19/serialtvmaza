
package com.serialtvmaza.megaplays

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import java.net.URLEncoder

class MegaPlays : MainAPI() {
    override var mainUrl = "https://hindi.megaplays.se"
    override var name = "MegaPlays"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    override val mainPage = listOf(
        com.lagradost.cloudstream3.mainPage(mainUrl, "Latest Episodes"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/and-tv/", "And TV"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/colors-tv/", "Colors TV"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/dangal-tv/", "Dangal TV"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/jiohotstar/", "JioHotstar"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/mtv/", "MTV"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/sab-tv/", "SAB TV"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/sayonee/", "Sayonee"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/sony-tv/", "Sony TV"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/star-bharat/", "Star Bharat"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/star-jalsha/", "Star Jalsha"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/star-maa/", "Star Maa"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/star-plus/", "Star Plus"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/sun-neo/", "Sun Neo"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/vijay-television/", "Vijay Television"),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/zee-tv/", "Zee TV")
    )

    private fun absolute(url: String): String {
        return when {
            url.startsWith("http") -> url
            url.startsWith("/") -> "$mainUrl$url"
            else -> "$mainUrl/$url"
        }
    }

    private fun parseEpisodes(html: String): List<SearchResponse> {
        val doc = Jsoup.parse(html, mainUrl)
        val results = linkedMapOf<String, SearchResponse>()

        val posters = doc.select("a.poster-link")
        val candidates = if (posters.isNotEmpty()) {
            posters
        } else {
            doc.select("a.ep-link")
        }

        candidates.forEach { a ->
            val href = a.absUrl("href").ifBlank {
                absolute(a.attr("href"))
            }

            val title = a.selectFirst(".poster-title")?.text()?.trim()
                ?: a.attr("data-title").trim().ifBlank {
                    a.text()
                        .replace("Copy Iframe", "")
                        .replace("▶", "")
                        .trim()
                }

            if (title.isBlank() || !href.startsWith(mainUrl)) {
                return@forEach
            }

            if (href == mainUrl || href.contains("/channel/")) {
                return@forEach
            }

            val style = a.selectFirst(".poster")?.attr("style").orEmpty()
            val imagePath = Regex(
                """url\(['"]?(.*?)['"]?\)""",
                RegexOption.IGNORE_CASE
            ).find(style)?.groupValues?.getOrNull(1).orEmpty()

            val poster = if (imagePath.isNotBlank()) {
                absolute(imagePath)
            } else {
                a.selectFirst("img")?.absUrl("src")
            }

            results.putIfAbsent(
                href,
                newTvSeriesSearchResponse(title, href) {
                    posterUrl = poster
                }
            )
        }

        return results.values.toList()
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val baseUrl = request.data.trimEnd('/')
        val url = if (page <= 1) {
            "$baseUrl/"
        } else {
            "$baseUrl/page/$page/"
        }

        val doc = app.get(url).document
        val episodes = parseEpisodes(doc.outerHtml())

        return newHomePageResponse(
            request.name,
            episodes,
            hasNext = episodes.isNotEmpty()
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/?s=$encoded").document
        return parseEpisodes(doc.outerHtml())
    }

    override suspend fun load(url: String): LoadResponse {
        val doc = app.get(url).document

        val title = doc.selectFirst("h1")?.text()
            ?: doc.title()

        val poster = doc.selectFirst(
            "article img, .post img"
        )?.let {
            it.attr("abs:src")
        }

        val description = doc.selectFirst(
            ".entry-content, .post-content, article"
        )?.text()

        val partLinks = doc.select("a.ep-link-watch")
        val episodes = linkedMapOf<Int, Episode>()

        partLinks.forEach { a ->
            val partUrl = a.absUrl("href").ifBlank {
                absolute(a.attr("href"))
            }

            val label = a.text().trim()
            val number = Regex(
                """(?:Part\s*)?(\d+)""",
                RegexOption.IGNORE_CASE
            ).find(label)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""part-(\d+)""", RegexOption.IGNORE_CASE)
                    .find(partUrl)?.groupValues?.get(1)?.toIntOrNull()

            if (number != null && partUrl.startsWith(mainUrl)) {
                episodes[number] = newEpisode(partUrl) {
                    name = "Part $number"
                    season = 1
                    episode = number
                }
            }
        }

        if (episodes.isEmpty()) {
            episodes[1] = newEpisode(url) {
                name = "Part 1"
                season = 1
                episode = 1
            }
        }

        return newTvSeriesLoadResponse(
            title,
            url,
            TvType.TvSeries,
            episodes.values.sortedBy { it.episode }
        ) {
            posterUrl = poster
            plot = description
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        return try {
            val html = app.get(data).text

            val rt = Regex("""var\s+RT\s*=\s*["']([^"']+)["']""")
                .find(html)?.groupValues?.get(1)
                ?: return false

            val encodedRt = URLEncoder.encode(rt, "UTF-8")
            val apiUrl =
                "https://proxy.megaplays.se/?action=qualities&rt=$encodedRt"

            val response = app.get(
                apiUrl,
                headers = mapOf(
                    "Referer" to data,
                    "User-Agent" to "Mozilla/5.0"
                )
            ).text

            val qualitiesBlock = Regex(
                """"qualities"\s*:\s*\{(.*?)\}""",
                RegexOption.DOT_MATCHES_ALL
            ).find(response)?.groupValues?.get(1)
                ?: return false

            val qualities = Regex(
                """"(\d{3,4}p)"\s*:\s*"([^"]+)""""
            ).findAll(qualitiesBlock)
                .map { it.groupValues[1] to it.groupValues[2] }
                .toList()

            if (qualities.isEmpty()) return false

            qualities.forEach { (label, token) ->
                val encodedToken = URLEncoder.encode(token, "UTF-8")
                val qualityValue = label.removeSuffix("p").toIntOrNull()
                    ?: Qualities.Unknown.value

                val proxyUrl =
                    "https://proxy.megaplays.se/?t=$encodedToken"

                val vodUrl =
                    "https://vod.megaplays.se/?t=$encodedToken"

                callback(
                    newExtractorLink(
                        name,
                        "$name - Server 1 (Proxy) - $label",
                        proxyUrl,
                        ExtractorLinkType.M3U8
                    ) {
                        this.referer = ""
                        this.quality = qualityValue
                    }
                )

                callback(
                    newExtractorLink(
                        name,
                        "$name - Server 2 (VOD) - $label",
                        vodUrl,
                        ExtractorLinkType.VIDEO
                    ) {
                        this.referer = ""
                        this.quality = qualityValue
                    }
                )
            }

            true
        } catch (e: Exception) {
            false
        }
    }
}
