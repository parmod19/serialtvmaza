package com.serialtvmaza.megaplays

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import org.json.JSONObject
import java.net.URLEncoder
import java.net.URLDecoder

class MegaPlays : MainAPI() {
    override var mainUrl = "https://hindi.megaplays.se"
    override var name = "MegaPlays"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.TvSeries)

    override val mainPage = listOf(
        com.lagradost.cloudstream3.mainPage(mainUrl, "Latest Episodes", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/and-tv/", "And TV", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/colors-tv/", "Colors TV", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/dangal-tv/", "Dangal TV", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/jiohotstar/", "JioHotstar", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/mtv/", "MTV", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/sab-tv/", "SAB TV", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/sayonee/", "Sayonee", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/sony-tv/", "Sony TV", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/star-bharat/", "Star Bharat", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/star-jalsha/", "Star Jalsha", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/star-maa/", "Star Maa", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/star-plus/", "Star Plus", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/sun-neo/", "Sun Neo", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/vijay-television/", "Vijay Television", horizontalImages = true),
        com.lagradost.cloudstream3.mainPage("$mainUrl/channel/zee-tv/", "Zee TV", horizontalImages = true)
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

        // Homepage par sirf latest show posters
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

            if (title.isBlank() || !href.startsWith("$mainUrl/")) {
                return@forEach
            }

            if (href.contains("/channel/")) {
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

    private fun addEpisode(
        results: LinkedHashMap<String, SearchResponse>,
        hrefValue: String,
        title: String,
        poster: String?
    ) {
        if (hrefValue.isBlank() || title.isBlank()) return

        val href = absolute(hrefValue)

        if (!href.startsWith("$mainUrl/")) return
        if (href.contains("/channel/")) return

        results.putIfAbsent(
            href,
            newTvSeriesSearchResponse(title, href) {
                posterUrl = poster
            }
        )
    }

    private fun parseChannelShows(
        doc: org.jsoup.nodes.Document,
        channelUrl: String
    ): List<SearchResponse> {
        val results = linkedMapOf<String, SearchResponse>()

        for (card in doc.select(".show-card")) {
            val episodeList = card.selectFirst(".episode-list") ?: continue
            val seriesId = episodeList.attr("data-series-id").toIntOrNull() ?: continue
            val posterLink = card.selectFirst("a.poster-link") ?: continue

            val title = posterLink.selectFirst(".poster-title")
                ?.text()?.trim()
                .orEmpty()
                .ifBlank { posterLink.attr("data-title") }

            if (title.isBlank()) continue

            val posterStyle = posterLink.selectFirst(".poster")
                ?.attr("style").orEmpty()

            val imagePath = Regex("""url\(['"]?(.*?)['"]?\)""", RegexOption.IGNORE_CASE)
                .find(posterStyle)?.groupValues?.getOrNull(1).orEmpty()

            val poster = if (imagePath.isNotBlank()) {
                absolute(imagePath)
            } else {
                posterLink.selectFirst("img")?.absUrl("src")
            }

            val showUrl = "$mainUrl/__megaplays_series__/$seriesId?channel=${URLEncoder.encode(channelUrl, "UTF-8")}"

            results[showUrl] = newTvSeriesSearchResponse(title, showUrl) {
                posterUrl = poster
            }
        }

        return results.values.toList()
    }

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        if (request.name == "Latest Episodes") {
            if (page > 1) {
                return newHomePageResponse(request,
                    emptyList(),
                    hasNext = false
                )
            }

            val allShows = linkedMapOf<String, SearchResponse>()
            val doc = app.get("$mainUrl/").document
            val firstPage = parseEpisodes(doc.outerHtml())

            firstPage.forEach { show ->
                allShows.putIfAbsent(show.url, show)
            }

            var offset = firstPage.size
            var hasMore = doc.selectFirst("#loadMoreBtn") != null
            var requests = 0

            while (hasMore && requests < 50) {
                val response = app.get(
                    "$mainUrl/load_more.php?offset=$offset&q="
                ).text

                val data = JSONObject(response)
                val html = data.optString("html", "")
                val count = data.optInt("count", 0)

                if (count <= 0 || html.isBlank()) break

                parseEpisodes(html).forEach { show ->
                    allShows.putIfAbsent(show.url, show)
                }

                offset += count
                hasMore = data.optBoolean("hasMore", false)
                requests++
            }

            return newHomePageResponse(request,
                allShows.values.toList(),
                hasNext = false
            )
        }

        if (page > 1) {
            return newHomePageResponse(request,
                emptyList(),
                hasNext = false
            )
        }

        val baseUrl = request.data.trimEnd('/')
        val doc = app.get("$baseUrl/").document
        val episodes = parseChannelShows(doc, baseUrl)

        return newHomePageResponse(request,
            episodes,
            hasNext = false
        )
    }

    override suspend fun search(query: String): List<SearchResponse> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val doc = app.get("$mainUrl/?s=$encoded").document
        return parseEpisodes(doc.outerHtml())
    }

    private suspend fun loadSeries(url: String): LoadResponse {
        val seriesId = Regex("""/__megaplays_series__/(\d+)""")
            .find(url)?.groupValues?.get(1)
            ?: throw Exception("Invalid show ID")

        val encodedChannel = Regex("""[?&]channel=([^&]+)""")
            .find(url)?.groupValues?.get(1)
            ?: throw Exception("Channel URL missing")

        val channelUrl = URLDecoder.decode(encodedChannel, "UTF-8")
        val doc = app.get(channelUrl).document

        val episodeList = doc.selectFirst(
            ".episode-list[data-series-id='$seriesId']"
        ) ?: throw Exception("Show not found")

        val card = episodeList.parents()
            .firstOrNull { it.hasClass("show-card") }
            ?: throw Exception("Show card not found")

        val posterLink = card.selectFirst("a.poster-link")
        val title = posterLink?.selectFirst(".poster-title")
            ?.text()?.trim()
            .orEmpty()
            .ifBlank { posterLink?.attr("data-title").orEmpty() }

        val posterStyle = posterLink?.selectFirst(".poster")
            ?.attr("style").orEmpty()

        val imagePath = Regex("""url\(['"]?(.*?)['"]?\)""", RegexOption.IGNORE_CASE)
            .find(posterStyle)?.groupValues?.getOrNull(1).orEmpty()

        val poster = if (imagePath.isNotBlank()) {
            absolute(imagePath)
        } else {
            posterLink?.selectFirst("img")?.absUrl("src")
        }

        val episodes = linkedMapOf<String, Episode>()

        fun addShowEpisode(hrefValue: String, label: String) {
            if (hrefValue.isBlank() || label.isBlank()) return

            val episodeUrl = absolute(hrefValue)
            if (!episodeUrl.startsWith("$mainUrl/")) return

            episodes.putIfAbsent(
                episodeUrl,
                newEpisode(episodeUrl) {
                    name = label
                    season = 1
                    episode = episodes.size + 1
                }
            )
        }

        episodeList.select("a.ep-link").forEach { link ->
            val label = link.ownText().trim().ifBlank { link.text().trim() }
            addShowEpisode(link.attr("href"), label)
        }

        var offset = episodeList.attr("data-offset").toIntOrNull() ?: 5
        var hasMore = true
        var requests = 0

        while (hasMore && requests < 100) {
            requests++

            val apiUrl = "$mainUrl/series-episodes.php?series_id=$seriesId&offset=$offset"

            val response = try {
                app.get(
                    apiUrl,
                    headers = mapOf(
                        "Referer" to channelUrl,
                        "User-Agent" to "Mozilla/5.0"
                    )
                ).text
            } catch (e: Exception) {
                break
            }

            val json = try {
                JSONObject(response)
            } catch (e: Exception) {
                break
            }

            val items = json.optJSONArray("episodes") ?: break
            if (items.length() == 0) break

            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                addShowEpisode(
                    item.optString("href"),
                    item.optString("label")
                )
            }

            offset += items.length()
            hasMore = json.optBoolean("hasMore", false)
        }

        return newTvSeriesLoadResponse(
            title.ifBlank { "MegaPlays Show" },
            url,
            TvType.TvSeries,
            episodes.values.toList()
        ) {
            posterUrl = poster
        }
    }

    override suspend fun load(url: String): LoadResponse {
        if (url.contains("/__megaplays_series__/")) {
            return loadSeries(url)
        }

        val doc = app.get(url).document

        val title = doc.selectFirst("h1")?.text()
            ?: doc.title()

        val poster = doc.selectFirst("article img, .post img")
            ?.let { it.attr("abs:src") }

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
            // The URL slug is authoritative: visible labels can be stale or duplicated.
            // Example: ...-part-2/ must always be episode 2, regardless of anchor text.
            val number = Regex("""-part-(\d+)(?:/|$)""", RegexOption.IGNORE_CASE)
                .find(partUrl)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex(
                    """\bPart\s*(\d+)\b""",
                    RegexOption.IGNORE_CASE
                ).find(label)?.groupValues?.get(1)?.toIntOrNull()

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
            val pageHtml = app.get(
                data,
                headers = mapOf("User-Agent" to "Mozilla/5.0")
            ).text

            // Use the page's actual player iframe, not embed URLs mentioned in
            // related-part links or hidden markup (which can point at Part 6).
            val pageDoc = Jsoup.parse(pageHtml, data)
            val iframeEmbeds = pageDoc.select("iframe[src], iframe[data-src]")
                .mapNotNull { frame ->
                    (frame.attr("src").ifBlank { frame.attr("data-src") })
                        .replace("&amp;", "&")
                        .takeIf { it.contains("embed.php", ignoreCase = true) }
                }

            // MegaPlays uses a shared slug with a separate ?part=N player parameter.
            // Prefer the iframe matching the requested /-part-N/ episode URL.
            val requestedPart = Regex(
                """-part-(\\d+)(?:/|$)""",
                RegexOption.IGNORE_CASE
            ).find(data)?.groupValues?.get(1)

            val iframeEmbed = requestedPart?.let { part ->
                iframeEmbeds.firstOrNull { embed ->
                    Regex(
                        """[?&]part=$part(?:&|$)""",
                        RegexOption.IGNORE_CASE
                    ).containsMatchIn(embed)
                }
            } ?: iframeEmbeds.firstOrNull()

            val embedPath = iframeEmbed
                ?: Regex(
                    """(?:https?:)?//?[^"'\s<>]*embed\.php\?[^"'\s<>]+|embed\.php\?[^"'\s<>]+"""
                ).find(pageHtml)?.value?.replace("&amp;", "&")
                ?: return false

            val embedUrl = when {
                embedPath.startsWith("http") -> embedPath
                embedPath.startsWith("//") -> "https:$embedPath"
                else -> java.net.URL(java.net.URL(data), embedPath).toString()
            }

            val embedHtml = app.get(
                embedUrl,
                headers = mapOf(
                    "Referer" to data,
                    "User-Agent" to "Mozilla/5.0"
                )
            ).text

            val rt = Regex(
                """var\s+RT\s*=\s*["']([^"']+)["']"""
            ).find(embedHtml)?.groupValues?.get(1)
                ?: return false

            val encodedRt = URLEncoder.encode(rt, "UTF-8")
            val apiUrl =
                "https://proxy.megaplays.se/?action=qualities&rt=$encodedRt"

            val response = app.get(
                apiUrl,
                headers = mapOf(
                    "Referer" to embedUrl,
                    "Origin" to mainUrl,
                    "User-Agent" to "Mozilla/5.0",
                    "Accept" to "application/json, text/plain, */*"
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

                callback(
                    newExtractorLink(
                        name,
                        "$name - Server 1 (Proxy) - $label",
                        "https://proxy.megaplays.se/?t=$encodedToken",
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
                        "https://vod.megaplays.se/?t=$encodedToken",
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
