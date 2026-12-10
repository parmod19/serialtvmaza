package com.serialtvmaza

import android.webkit.CookieManager
import android.content.Intent
import android.net.Uri
import com.fasterxml.jackson.annotation.JsonProperty
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.utils.*
import com.lagradost.cloudstream3.network.WebViewResolver
import org.jsoup.nodes.Element
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

class DesiTashanProvider : MainAPI() {
    override var mainUrl = "https://www.desitashan.su"
    override var name = "desitashan.su"
    override val hasMainPage = true
    override var lang = "hi"
    override val hasDownloadSupport = true
    override val supportedTypes = setOf(TvType.TvSeries, TvType.Movie)

    private val playerBase = "https://workers.showdetails.org/hls/"
    private val playerOrigin = "https://workers.showdetails.org/"

    // Show page ke kitne pages tak episodes laane hain (1 page = lagbhag 35 episodes)
    private val maxEpisodePages = 5

    private val episodeUrlRegex = Regex("/[0-9a-f]{16}/?$")

    override val mainPage = mainPageOf(
        "/" to "Latest Episodes",
        "/category/star-plus/" to "Star Plus",
        "/category/colors-tv/" to "Colors TV",
        "/category/zee-tv/" to "Zee TV",
        "/category/sony-tv/" to "Sony TV",
        "/category/sab-tv/" to "SAB TV",
        "/category/and-tv/" to "And TV",
        "/category/dangal-tv/" to "Dangal TV",
        "/category/bigg-boss-20/" to "Bigg Boss 20",
    )

    private data class Card(
        val title: String,
        val href: String,
        val poster: String?,
        val epNo: Int?,
        val date: String?,
        val showName: String?,
        val showUrl: String?
    )

    // ---------------- Home ----------------
    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val base = mainUrl + request.data
        val url = if (page <= 1) base else "${base}page/$page/"
        val doc = app.get(url, referer = "$mainUrl/").document
        val items = extractCards(doc)
            .map { it.toSearch() }
            .distinctBy { it.url }
        return newHomePageResponse(request.name, items, items.isNotEmpty())
    }

    // ---------------- Search ----------------
    override suspend fun search(query: String): List<SearchResponse> {
        val q = URLEncoder.encode(query, "UTF-8")
        val res = app.get("$mainUrl/search.php?s=$q", referer = "$mainUrl/")
        val out = ArrayList<SearchResponse>()
        val seen = HashSet<String>()

        // Search page ke JSON-LD list mein har episode ka url, name aur image hota hai
        val ld = Regex(
            "\"url\":\"([^\"]+)\",\"name\":\"((?:[^\"\\\\]|\\\\.)*)\"(?:,\"image\":\"([^\"]*)\")?"
        )
        ld.findAll(res.text).forEach { m ->
            val url = unescapeJson(m.groupValues[1])
            if (!episodeUrlRegex.containsMatchIn(url) || !seen.add(url)) return@forEach
            val title = unescapeJson(m.groupValues[2]).trim()
            if (title.isBlank()) return@forEach
            val poster = fixUrlNull(unescapeJson(m.groupValues[3]).ifBlank { null })
            out.add(newMovieSearchResponse(title, url, TvType.Movie) { this.posterUrl = poster })
        }

        if (out.isEmpty()) {
            extractCards(res.document).forEach { c ->
                if (seen.add(c.href)) {
                    out.add(newMovieSearchResponse(c.title, c.href, TvType.Movie) { this.posterUrl = c.poster })
                }
            }
        }
        return out
    }

    // ---------------- Load ----------------
    override suspend fun load(url: String): LoadResponse? {
        return if (url.contains("/category/")) loadShow(url) else loadEpisode(url)
    }

    private suspend fun loadShow(showUrl: String): LoadResponse {
        val first = app.get(showUrl, referer = "$mainUrl/").document
        val title = first.selectFirst("h1")?.text()?.trim()
            ?.removePrefix("Latest ")?.removeSuffix(" Episodes")?.trim()
            ?.ifBlank { null } ?: "Unknown"
        val lastPage = first.select("a.page-numbers[data-page]")
            .mapNotNull { it.attr("data-page").toIntOrNull() }
            .maxOrNull() ?: 1

        val cards = ArrayList<Card>()
        cards.addAll(extractCards(first))

        val base = showUrl.trimEnd('/')
        // Fetch extra pages without adding a coroutine dependency to this plugin.
        for (p in 2..minOf(lastPage, maxEpisodePages)) {
            try {
                cards.addAll(extractCards(app.get("$base/page/$p/", referer = "$mainUrl/").document))
            } catch (_: Exception) {
                // Continue if one archive page is unavailable.
            }
        }

        val unique = cards.distinctBy { it.href }
        val ordered = if (unique.isNotEmpty() && unique.all { it.epNo != null }) {
            unique.sortedBy { it.epNo }
        } else {
            unique.reversed()
        }

        val poster = fixUrlNull(first.selectFirst("meta[property=og:image]")?.attr("content"))
            ?: unique.firstOrNull()?.poster

        val episodes = ArrayList<Episode>()
        var n = 0
        for (c in ordered) {
            // Keep series listing responsive: part discovery is deferred to playback.
            val partCount = 1
            for (p in 1..partCount) {
                n++
                val label = listOfNotNull(
                    c.epNo?.let { "Ep $it" },
                    c.date,
                    if (partCount > 1) "Part $p" else null
                ).joinToString(" • ").ifBlank { c.title }
                val number = n
                val episodeData = if (partCount > 1) "${c.href}#part=$p" else c.href
                episodes.add(
                    newEpisode(episodeData) {
                        this.name = label
                        this.episode = number
                        this.posterUrl = c.poster
                    }
                )
            }
        }

        return newTvSeriesLoadResponse(title, showUrl, TvType.TvSeries, episodes) {
            this.posterUrl = poster
        }
    }

    private suspend fun loadEpisode(url: String): LoadResponse {
        val doc = app.get(url, referer = "$mainUrl/").document
        val title = doc.selectFirst("h1")?.text()?.trim()
            ?: doc.selectFirst("meta[property=og:title]")?.attr("content")
                ?.removePrefix("Watch ")?.substringBefore(" on Desi Tashan")?.trim()
            ?: "Unknown"

        // Episode ke title se pehchano ki kaun sa category link "show" ka hai
        val show = doc.select("a[href*=/category/]")
            .map { it.text().trim() to fixUrl(it.attr("href")) }
            .filter { (t, _) -> t.isNotBlank() && title.startsWith(t, ignoreCase = true) }
            .maxByOrNull { it.first.length }
        if (show != null) return loadShow(show.second)

        val poster = fixUrlNull(doc.selectFirst("meta[property=og:image]")?.attr("content"))
        return newMovieLoadResponse(title, url, TvType.Movie, url) {
            this.posterUrl = poster
        }
    }

    // ---------------- Links ----------------
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val target = Regex("#part=(\\d+)$").find(data)?.groupValues?.get(1)?.toIntOrNull()
        val pageUrl = data.substringBefore("#part=")

        // A selected Part entry must resolve only its matching token.
        val rawGetlinkUrls = fetchGetlinkUrls(pageUrl).distinct()
        if (rawGetlinkUrls.isEmpty()) return false
        val getlinkUrls = if (target != null) {
            rawGetlinkUrls.flatMap { expandPartUrls(it) }.distinct()
        } else {
            rawGetlinkUrls
        }
        if (target != null && getlinkUrls.size > 1 && target > getlinkUrls.size) return false

        var found = false
        for ((idx, getlinkUrl) in getlinkUrls.withIndex()) {
            if (target != null && getlinkUrls.size > 1 && idx != target - 1) continue
            try {
                val playbackHeaders = buildMap {
                    put("X-Requested-With", "XMLHttpRequest")
                    try {
                        CookieManager.getInstance().getCookie(pageUrl)
                            ?.takeIf { it.isNotBlank() }
                            ?.let { put("Cookie", it) }
                    } catch (_: Exception) { }
                    WebViewResolver.webViewUserAgent?.let { put("User-Agent", it) }
                }
                val response = app.get(
                    getlinkUrl,
                    headers = playbackHeaders,
                    referer = pageUrl
                )
                // getlink.php redirects to a short-lived, signed play.php download URL.
                val videoUrl = sequenceOf(response.url, response.text)
                    .mapNotNull { value ->
                        Regex("""https?://[^"'\s<>]+/hls/play\.php\?[^"'\s<>]+""")
                            .find(value.replace("&amp;", "&"))?.value
                    }
                    .firstOrNull()
                    ?: response.url.takeIf { it.contains("/hls/play.php") }
                    ?: continue

                callback(
                    newExtractorLink(
                        this.name,
                        "${this.name} ${if (getlinkUrls.size == 1) "Full Episode" else "Part ${idx + 1}"}",
                        videoUrl,
                        ExtractorLinkType.VIDEO
                    ) {
                        this.referer = pageUrl
                        this.quality = Qualities.P720.value
                    }
                )
                found = true
            } catch (_: Exception) {
                // Try the next available part/source.
            }
        }
        return found
    }

    // Read the episode's embedded getlink URL and count its available part tokens.
    // Keep this lightweight: show listing should not launch a WebView for every episode.
    private suspend fun getEpisodePartCount(pageUrl: String): Int {
        // Keep series listing fast: inspect the normal HTML only.
        // WebView resolution belongs in loadLinks(), not once per episode card.
        return try {
            val html = app.get(pageUrl, referer = "$mainUrl/").text.replace("&amp;", "&")
            val links = Regex("""(?:https?:)?//[^"'\s<>]*getlink\.php\?[^"'\s<>]*|(?:/|\./|\.\./)?[^"'\s<>]*getlink\.php\?[^"'\s<>]*""", RegexOption.IGNORE_CASE)
                .findAll(html)
                .mapNotNull { match ->
                    try { URI(pageUrl).resolve(match.value.trimEnd(')', ';', ',')).toString() }
                    catch (_: Exception) { null }
                }
                .distinct()
            links.maxOfOrNull { link ->
                Regex("""[?&](?:v|part\d+)=([^&"'\s]+)""", RegexOption.IGNORE_CASE)
                    .findAll(link)
                    .count()
            }?.coerceAtLeast(1) ?: 1
        } catch (_: Exception) {
            1
        }
    }

    // A single hjs getlink URL can contain v (part 1), part2, part3...
    // Resolve each token separately so CloudStream receives every MP4 part.
    private fun expandPartUrls(url: String): List<String> {
        return try {
            val uri = URI(url)
            val params = (uri.rawQuery ?: return listOf(url)).split("&")
                .mapNotNull { item ->
                    val i = item.indexOf("=")
                    if (i <= 0) null else item.substring(0, i) to item.substring(i + 1)
                }
            val tokens = params.filter { (key, value) ->
                (key == "v" || key.matches(Regex("part\\d+"))) && value.isNotBlank()
            }
            if (tokens.size <= 1) return listOf(url)

            tokens.sortedBy { (key, _) ->
                if (key == "v") 1 else key.removePrefix("part").toIntOrNull() ?: 99
            }.map { (_, token) ->
                val retained = params.filterNot { (key, _) ->
                    key == "v" || key.matches(Regex("part\\d+"))
                }
                val query = (listOf("v=$token") + retained.map { (key, value) -> "$key=$value" })
                    .joinToString("&")
                "${uri.scheme}://${uri.rawAuthority}${uri.rawPath}?$query"
            }.distinct()
        } catch (_: Exception) {
            listOf(url)
        }
    }

    // Capture the complete getlink.php URL; its response supplies an expiring play.php URL.
    private suspend fun fetchGetlinkUrls(pageUrl: String): List<String> {
        fun extract(html: String): List<String> =
            Regex("""(?:https?:)?//[^"'\s<>]*getlink\.php\?[^"'\s<>]*|(?:/|\./|\../)?[^"'\s<>]*getlink\.php\?[^"'\s<>]*""", RegexOption.IGNORE_CASE)
                .findAll(html.replace("&amp;", "&"))
                .mapNotNull { match ->
                    val raw = match.value.trimEnd(')', ';', ',')
                    try { URI(pageUrl).resolve(raw).toString() } catch (_: Exception) { null }
                }
                .filter { it.startsWith("http") && it.contains("getlink.php?", ignoreCase = true) }
                .distinct()
                .toList()

        // WebView cookies must be attached to the very first provider request after the
        // user completes Turnstile; otherwise this request sees the locked page again.
        val cookies = try { CookieManager.getInstance().getCookie(pageUrl) } catch (_: Exception) { null }
        val requestHeaders = buildMap {
            if (!cookies.isNullOrBlank()) put("Cookie", cookies)
            WebViewResolver.webViewUserAgent?.let { put("User-Agent", it) }
        }

        try {
            val pageHtml = app.get(
                pageUrl,
                headers = requestHeaders,
                referer = "$mainUrl/"
            ).text
            val direct = extract(pageHtml)
            if (direct.isNotEmpty()) return direct

            // Cloudflare Turnstile must be completed by the user in the app's visible WebView.
            // Do not attempt to solve, forge, or bypass the challenge in the provider.
            if (
                pageHtml.contains("stream-access-gate", ignoreCase = true) ||
                pageHtml.contains("stream-unlock.php", ignoreCase = true) ||
                pageHtml.contains("Complete verification to view the streaming sources", ignoreCase = true) ||
                pageHtml.contains("\"verify\":true", ignoreCase = true)
            ) {
                val handoff = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("cloudstream-desitashan://verify?url=" + Uri.encode(pageUrl))
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                CloudStreamApp.context?.startActivity(handoff)
                return emptyList()
            }
        } catch (_: Exception) { }

        if (!cookies.isNullOrBlank()) {
            val headers = buildMap {
                put("Cookie", cookies)
                WebViewResolver.webViewUserAgent?.let { put("User-Agent", it) }
            }
            repeat(3) {
                try {
                    val found = extract(app.get(pageUrl, headers = headers, referer = "$mainUrl/").text)
                    if (found.isNotEmpty()) return found
                } catch (_: Exception) { }
                Thread.sleep(1000)
            }
        }

        val script = """
            (function () {
                if (window.__desiTashanResolverInstalled) return;
                window.__desiTashanResolverInstalled = true;
                var clicked = new WeakSet();

                function visible(el) {
                    var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                    return !!(rect && rect.width > 0 && rect.height > 0);
                }

                function scan() {
                    var bodyText = document.body ? document.body.innerText : '';
                    var nodes = Array.from(document.querySelectorAll(
                        'a,button,[role="button"],input[type="button"],input[type="submit"]'
                    ));

                    nodes.forEach(function (el) {
                        if (clicked.has(el) || !visible(el)) return;
                        var label = ((el.innerText || el.value || el.getAttribute('aria-label') || '') + '')
                            .trim().toLowerCase();
                        if (/^(verify|verify you are human|try verification again|check access|continue|proceed|confirm|unlock)$/.test(label)) {
                            clicked.add(el);
                            el.click();
                        }
                    });

                    var chooser = /choose a source|choose source|select source|available sources|choose server|select server/i.test(bodyText);
                    if (!chooser) return;

                    var candidates = nodes.filter(function (el) {
                        if (clicked.has(el) || !visible(el)) return false;
                        var label = ((el.innerText || el.value || el.getAttribute('aria-label') || '') + '').trim();
                        if (!label || /verify|captcha|cloudflare|continue|proceed|confirm|unlock|choose a source|select source/i.test(label)) return false;
                        return label.length < 100;
                    });
                    if (candidates.length) {
                        clicked.add(candidates[0]);
                        candidates[0].click();
                    }
                }

                scan();
                new MutationObserver(scan).observe(document.documentElement, {
                    childList: true, subtree: true, attributes: true
                });
                setInterval(scan, 500);
            })();
        """.trimIndent()

        return try {
            // Intercept the real getlink.php request itself. This also catches requests
            // made inside cross-origin iframes, which document-level JS cannot inspect.
            // Disable OkHttp so Cloudflare/player requests use WebView's own network stack.
            val resolver = WebViewResolver(
                interceptUrl = Regex("""getlink\.php(?:\?|$)""", RegexOption.IGNORE_CASE),
                additionalUrls = listOf(),
                useOkhttp = false,
                script = script,
                timeout = 45_000L
            )
            val result = app.get(pageUrl, referer = "$mainUrl/", interceptor = resolver)
            if (result.url.contains("getlink.php?", ignoreCase = true)) {
                listOf(result.url)
            } else {
                extract(result.text)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // Episode page se getlink ke tokens nikalta hai. Pehle seedha fetch try karta hai
    // (gate na ho to); agar gate mil jaaye, to WebView se verification hone deta hai.
    // First-party verification browser ki cookies use karo. Gate ka exact HTML marker
    // stable nahi hai, isliye marker na milne par jaldi empty return mat karo.
    private suspend fun fetchTokens(pageUrl: String): List<Pair<String, String>> {
        var html = ""
        try {
            html = app.get(pageUrl, referer = "$mainUrl/").text
            if (html.contains("getlink.php")) {
                val parsed = parseTokens(html)
                if (parsed.isNotEmpty()) return parsed
            }
        } catch (_: Exception) {
            // Continue with the verified WebView session below.
        }

        // Visible settings WebView stores the completed first-party challenge cookies.
        val browserCookies = try {
            CookieManager.getInstance().getCookie(pageUrl)
        } catch (_: Exception) {
            null
        }

        if (!browserCookies.isNullOrBlank()) {
            val headers = buildMap {
                put("Cookie", browserCookies)
                WebViewResolver.webViewUserAgent?.let { put("User-Agent", it) }
            }
            repeat(3) {
                html = try {
                    app.get(pageUrl, headers = headers, referer = "$mainUrl/").text
                } catch (_: Exception) {
                    ""
                }
                if (html.contains("getlink.php")) {
                    val parsed = parseTokens(html)
                    if (parsed.isNotEmpty()) return parsed
                }
                Thread.sleep(1000)
            }
        }

        // Final WebView attempt: run the episode page JS and capture its generated getlink URL.
        val waitScript = """
            (function poll() {
                var el = document.getElementById('episode-player');
                if (el && el.innerHTML.indexOf('getlink.php') !== -1) {
                    location.href = 'https://cs-done.invalid/?data=' + encodeURIComponent(el.innerHTML);
                } else {
                    setTimeout(poll, 500);
                }
            })();
        """.trimIndent()

        return try {
            val resolver = WebViewResolver(
                interceptUrl = Regex("cs-done\\.invalid"),
                additionalUrls = listOf(),
                useOkhttp = false,
                script = waitScript,
                timeout = 45_000L
            )
            val resolved = app.get(pageUrl, referer = "$mainUrl/", interceptor = resolver)
            val signalUrl = resolved.url
            val encoded = Regex("[?&]data=([^&]+)").find(signalUrl)?.groupValues?.get(1)
                ?: return emptyList()
            val innerHtml = URLDecoder.decode(encoded, "UTF-8")
            parseTokens(innerHtml)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseTokens(html: String): List<Pair<String, String>> {
        val links = Regex("https?://[^\"'\\s<>]*getlink\\.php\\?[^\"'\\s<>]*")
            .findAll(html.replace("&amp;", "&")).map { it.value }.toList()
        val link = links.firstOrNull { it.contains("type=jwplayer") } ?: links.firstOrNull()
            ?: return emptyList()

        return Regex("[?&](v|part\\d+)=([^&\\s\"']+)")
            .findAll(link)
            .map { it.groupValues[1] to pctDecode(it.groupValues[2]) }
            .distinctBy { it.second }
            .sortedBy { partOrder(it.first) }
            .toList()
    }

    // Prefer the site's original card markup, but fall back to episode links
    // directly so a front-end card redesign cannot leave the CloudStream home blank.
    private fun extractCards(root: Element): List<Card> {
        val standard = root.select("article.card")
            .mapNotNull { it.toCard() }
            .distinctBy { it.href }
        if (standard.isNotEmpty()) return standard

        return root.select("a[href]").mapNotNull { a ->
            val href = fixUrl(a.attr("href"))
            if (!episodeUrlRegex.containsMatchIn(href)) return@mapNotNull null

            val p1 = a.parent()
            val p2 = p1?.parent()
            val container = p2 ?: p1 ?: a
            val img = a.selectFirst("img")
                ?: p1?.selectFirst("img")
                ?: p2?.selectFirst("img")
            val title = a.text().trim()
                .ifBlank { a.attr("title").trim() }
                .ifBlank { img?.attr("alt")?.trim().orEmpty() }
                .ifBlank { img?.attr("title")?.trim().orEmpty() }
            if (title.isBlank()) return@mapNotNull null

            val show = container.select("a[href*=/category/]")
                .map { it.text().trim() to fixUrl(it.attr("href")) }
                .filter { (name, _) -> name.isNotBlank() && title.startsWith(name, ignoreCase = true) }
                .maxByOrNull { it.first.length }

            Card(
                title = title,
                href = href,
                poster = fixUrlNull(img?.let { it.absUrl("src").ifBlank { it.attr("src") } }),
                epNo = Regex("(\\d+)")
                    .find(container.selectFirst("span.episode-number-card")?.text().orEmpty())
                    ?.groupValues?.get(1)?.toIntOrNull(),
                date = container.selectFirst("div.episode-date-card")?.text()?.trim()?.ifBlank { null },
                showName = show?.first,
                showUrl = show?.second
            )
        }.distinctBy { it.href }
    }

    // ---------------- Helpers ----------------
    private fun Element.toCard(): Card? {
        val a = selectFirst("div.content h3 a") ?: selectFirst("div.thumbnail a") ?: return null
        val href = fixUrl(a.attr("href"))
        if (!episodeUrlRegex.containsMatchIn(href)) return null
        val img = selectFirst("div.thumbnail img")
        val title = a.text().trim().ifBlank { img?.attr("title").orEmpty().trim() }
        if (title.isBlank()) return null
        val poster = fixUrlNull(img?.attr("src")?.takeIf { it.isNotBlank() })
        val epNo = Regex("(\\d+)")
            .find(selectFirst("span.episode-number-card")?.text().orEmpty())
            ?.groupValues?.get(1)?.toIntOrNull()
        val date = selectFirst("div.episode-date-card")?.text()?.trim()?.ifBlank { null }
        val show = select("div.post-meta a[href*=/category/]")
            .map { it.text().trim() to fixUrl(it.attr("href")) }
            .filter { (t, _) -> t.isNotBlank() && title.startsWith(t, ignoreCase = true) }
            .maxByOrNull { it.first.length }
        return Card(title, href, poster, epNo, date, show?.first, show?.second)
    }

    private fun Card.toSearch(): SearchResponse {
        val sUrl = showUrl
        val sName = showName
        return if (sUrl != null && sName != null) {
            newTvSeriesSearchResponse(sName, sUrl, TvType.TvSeries) {
                this.posterUrl = poster
            }
        } else {
            newMovieSearchResponse(title, href, TvType.Movie) {
                this.posterUrl = poster
            }
        }
    }

    private fun unescapeJson(s: String): String {
        return Regex("\\\\u([0-9a-fA-F]{4})")
            .replace(s) { it.groupValues[1].toInt(16).toChar().toString() }
            .replace("\\/", "/")
            .replace("\\\"", "\"")
    }

    // %XX ko decode karo, par '+' ko mat chhedo (base64 token ka hissa hai)
    private fun pctDecode(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val h = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (h != null) {
                    sb.append(h.toChar())
                    i += 3
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString().replace(' ', '+')
    }

    private fun partOrder(key: String): Int =
        if (key == "v") 1 else key.removePrefix("part").toIntOrNull() ?: 99

    data class MediaMeta(
        @JsonProperty("source") val source: MediaSource? = null,
        @JsonProperty("poster") val poster: String? = null
    )

    data class MediaSource(
        @JsonProperty("file") val file: String? = null,
        @JsonProperty("mimeType") val mimeType: String? = null,
        @JsonProperty("title") val title: String? = null
    )
}