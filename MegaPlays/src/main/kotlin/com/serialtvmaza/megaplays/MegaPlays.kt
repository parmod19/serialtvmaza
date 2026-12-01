package com.serialtvmaza.megaplays

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import org.jsoup.Jsoup
import java.net.URLEncoder

class MegaPlays : MainAPI() {
    override var mainUrl = "https://hindi.megaplays.se"
    override var name = "MegaPlays"
    override val hasMainPage = true
    override val supportedTypes = setOf(TvType.Movie)

    private fun absolute(url: String): String {
        return when {
            url.startsWith("http") -> url
            url.startsWith("/") -> "$mainUrl$url"
            else -> "$mainUrl/$url"
        }
    }

    private fun parseEpisodes(html: String): List<SearchResponse> {
        val doc = Jsoup.parse(html, mainUrl)
        val posters = linkedMapOf<String, String>()
        val results = linkedMapOf<String, SearchResponse>()

        doc.select("a.poster-link").forEach { a ->
            val href = a.absUrl("href").ifBlank {
                absolute(a.attr("href"))
            }

            val style = a.selectFirst(".poster")?.attr("style").orEmpty()
            val imagePath = Regex(
                """url\(['"]?(.*?)['"]?\)""",
                RegexOption.IGNORE_CASE
            ).find(style)?.groupValues?.getOrNull(1).orEmpty()

            if (href.startsWith(mainUrl) && imagePath.isNotBlank()) {
                posters[href] = absolute(imagePath)
            }
        }

        val episodeLinks = doc.select("a.ep-link")
        val candidates = if (episodeLinks.isNotEmpty()) {
            episodeLinks
        } else {
            doc.select("a.poster-link")
        }

        candidates.forEach { a ->
            val href = a.absUrl("href").ifBlank {
                absolute(a.attr("href"))
            }

            val title = a.text().trim().ifBlank {
                a.attr("data-title").trim()
            }

            if (title.isBlank() || !href.startsWith(mainUrl)) {
                return@forEach
            }

            if (href == mainUrl || href.contains("/channel/")) {
                return@forEach
            }

            val poster = posters[href]

            results.putIfAbsent(
                href,
                newMovieSearchResponse(title, href, TvType.Movie) {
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
        val url = if (page <= 1) {
            mainUrl
        } else {
            "$mainUrl/page/$page/"
        }

        val doc = app.get(url).document
        val episodes = parseEpisodes(doc.outerHtml())

        return newHomePageResponse(
            "Latest Hindi Episodes",
            episodes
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

        return newMovieLoadResponse(
            title,
            url,
            TvType.Movie,
            url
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
            val apiUrl = "https://proxy.megaplays.se/?action=qualities&rt=$encodedRt"

            val response = app.get(
                apiUrl,
                headers = mapOf(
                    "Referer" to data,
                    "User-Agent" to "Mozilla/5.0"
                )
            ).text

            val hls = Regex(""""hls"\s*:\s*true""")
                .containsMatchIn(response)

            val qualitiesBlock = Regex(""""qualities"\s*:\s*\{(.*?)\}""", RegexOption.DOT_MATCHES_ALL)
                .find(response)?.groupValues?.get(1)
                ?: return false

            val qualities = Regex(""""(\d{3,4}p)"\s*:\s*"([^"]+)"""")
                .findAll(qualitiesBlock)
                .map { it.groupValues[1] to it.groupValues[2] }
                .toList()

            if (qualities.isEmpty()) return false

            qualities.forEach { (label, token) ->
                val encodedToken = URLEncoder.encode(token, "UTF-8")
                val host = if (hls) {
                    "https://proxy.megaplays.se"
                } else {
                    "https://vod.megaplays.se"
                }

                val streamUrl = "$host/?t=$encodedToken"

                callback(
                    newExtractorLink(
                        name,
                        "$name $label",
                        streamUrl,
                        if (hls) ExtractorLinkType.M3U8 else ExtractorLinkType.VIDEO
                    ) {
                        this.referer = ""
                        this.quality = label.removeSuffix("p").toIntOrNull()
                            ?: Qualities.Unknown.value
                    }
                )
            }

            true
        } catch (e: Exception) {
            false
        }
    }
}
