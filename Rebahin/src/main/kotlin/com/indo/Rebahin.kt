package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import java.net.URI
import java.net.URLEncoder

class Rebahin : MainAPI() {

    override var mainUrl = "https://rebahinxxi3.website"
    override var name = "Rebahin"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true

    override val supportedTypes = setOf(
        TvType.Movie,
        TvType.TvSeries
    )

    override val mainPage = mainPageOf(
        "" to "Home"
    )

    // Domain aktif setelah redirect/migrasi; diperbarui otomatis jika terdeteksi
    @Volatile
    private var activeBaseUrl: String = mainUrl

    private val defaultHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "id-ID,id;q=0.9,en-US;q=0.8,en;q=0.7"
    )

    // ==============================
    // HELPER LOG & REDIRECT DOMAIN
    // ==============================

    private fun extractOrigin(rawUrl: String): String? {
        return try {
            val uri = URI(rawUrl.trim())
            val host = uri.host ?: return null
            val scheme = uri.scheme ?: "https"
            val portPart = if (uri.port != -1) ":${uri.port}" else ""
            "$scheme://$host$portPart"
        } catch (_: Exception) {
            null
        }
    }

    private fun updateActiveBaseFromResponse(finalUrl: String, isChallenge: Boolean) {
        if (isChallenge) return
        val origin = extractOrigin(finalUrl) ?: return
        if (origin != activeBaseUrl) {
            println("REBAHIN REDIRECT DOMAIN: $activeBaseUrl -> $origin")
            activeBaseUrl = origin
        }
    }

    private fun logResponse(
        tag: String,
        requestedUrl: String,
        response: com.lagradost.nicehttp.NiceResponse
    ): Boolean {
        val body = response.text
        val isChallenge = response.code in listOf(403, 429, 503) ||
            body.contains("Just a moment", true) ||
            body.contains("cf-browser-verification", true) ||
            body.contains("challenge-platform", true)

        val serverHeader = response.headers["server"] ?: "-"
        val cfMitigated = response.headers["cf-mitigated"] ?: "-"

        println(
            "$tag | req=$requestedUrl | final=${response.url} | code=${response.code} | " +
                "len=${body.length} | challenge=$isChallenge | server=$serverHeader | cf-mitigated=$cfMitigated"
        )

        updateActiveBaseFromResponse(response.url, isChallenge)
        return isChallenge
    }

    private fun currentBaseUrl(): String = activeBaseUrl.trimEnd('/')

    private fun fixUrl(url: String, baseOverride: String? = null): String {
        val trimmed = url.trim()
        if (trimmed.isBlank()) return ""

        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed
        }

        if (trimmed.startsWith("//")) {
            return "https:$trimmed"
        }

        val base = (baseOverride ?: currentBaseUrl()).trimEnd('/')
        return "$base/${trimmed.trimStart('/')}"
    }

    // ==============================
    // HALAMAN UTAMA
    // ==============================

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        val base = if (request.data.isBlank()) {
            currentBaseUrl()
        } else {
            "${currentBaseUrl()}/${request.data.trim('/')}"
        }

        val targetUrl = if (page <= 1) {
            base
        } else {
            "$base/page/$page"
        }

        val items: List<SearchResponse> = try {
            val response = app.get(
                targetUrl,
                headers = defaultHeaders,
                referer = "${currentBaseUrl()}/"
            )

            val isChallenge = logResponse("REBAHIN MAIN", targetUrl, response)
            if (isChallenge) {
                println("REBAHIN MAIN BLOCKED: Melewati challenge Cloudflare tidak didukung langsung di HTTP client.")
                emptyList()
            } else {
                val doc = response.document
                println("REBAHIN TITLE: ${doc.title()} | IMG: ${doc.select("img").size} | A: ${doc.select("a[href]").size}")
                parseHtmlCards(doc, extractOrigin(response.url))
            }
        } catch (e: Exception) {
            println("REBAHIN MAIN ERROR: ${e.message}")
            emptyList()
        }

        println("REBAHIN FILMS: ${items.size}")
        return newHomePageResponse(
            request.name,
            items,
            hasNext = items.isNotEmpty()
        )
    }

    // ==============================
    // PARSE DAFTAR FILM
    // ==============================

    private fun parseHtmlCards(
        doc: org.jsoup.nodes.Document,
        baseOrigin: String? = null
    ): List<SearchResponse> {
        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()

        val primaryAnchors = doc.select(
            "a[href*=nonton-], a[href*=/series/], a[href*=/tv/], a[href*=/movie/]"
        )
        val anchors = if (primaryAnchors.isNotEmpty()) {
            primaryAnchors
        } else {
            doc.select("article a[href]:has(img), .movie a[href]:has(img), .film a[href]:has(img)")
        }

        for (a in anchors) {
            try {
                val rawHref = a.attr("href").trim()
                if (rawHref.isBlank()) continue

                val href = fixUrl(rawHref, baseOrigin)
                    .substringBefore("#")
                    .substringBefore("?")
                    .trim()

                if (href.isBlank() || !seen.add(href)) continue
                if (
                    href.contains("/genre/", true) ||
                    href.contains("/tag/", true) ||
                    href.contains("/year/", true) ||
                    href.contains("/category/", true)
                ) continue

                val card = listOfNotNull(a, a.parent(), a.parent()?.parent())
                    .firstOrNull { it.selectFirst("img") != null } ?: a.parent()

                val img = a.selectFirst("img") ?: card?.selectFirst("img")
                val poster = listOf(
                    img?.attr("data-lazy-src"),
                    img?.attr("data-src"),
                    img?.attr("data-original"),
                    img?.attr("data-wpfc-original-src"),
                    img?.attr("data-thumb"),
                    img?.attr("src"),
                    img?.attr("data-srcset")?.substringBefore(",")?.trim()?.substringBefore(" "),
                    a.attr("data-poster")
                ).firstOrNull { candidate ->
                    !candidate.isNullOrBlank() &&
                        !candidate.startsWith("data:image", true) &&
                        !candidate.contains("loader", true) &&
                        !candidate.contains("blank.", true)
                }?.let { fixUrl(it, baseOrigin) }

                val title = listOf(
                    card?.selectFirst(".entry-title, .title, .tt, h2, h3, h4")?.text(),
                    a.selectFirst(".entry-title, .title, .tt, h2, h3, h4")?.text(),
                    img?.attr("alt"),
                    a.attr("title"),
                    a.text()
                ).firstOrNull { !it.isNullOrBlank() }
                    ?.replace(Regex("\\s+"), " ")
                    ?.trim()
                    ?.takeIf { it.length in 2..180 }

                if (title.isNullOrBlank()) continue

                val isSeries = href.contains("/series/", true) ||
                    href.contains("/tv/", true) ||
                    href.contains("/episode-", true)

                results.add(
                    newMovieSearchResponse(
                        title,
                        href,
                        if (isSeries) TvType.TvSeries else TvType.Movie
                    ) {
                        posterUrl = poster
                    }
                )
            } catch (e: Exception) {
                println("REBAHIN ITEM ERROR: ${e.message}")
            }
        }

        println("REBAHIN CATALOG LINKS: ${anchors.size} | PARSED: ${results.size}")
        return results
    }

    // ==============================
    // PENCARIAN
    // ==============================

    override suspend fun search(query: String): List<SearchResponse> {
        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val searchUrl = "${currentBaseUrl()}/?s=$encoded"

            val response = app.get(
                searchUrl,
                headers = defaultHeaders,
                referer = "${currentBaseUrl()}/"
            )

            val isChallenge = logResponse("REBAHIN SEARCH", searchUrl, response)
            if (isChallenge) {
                emptyList()
            } else {
                parseHtmlCards(response.document, extractOrigin(response.url))
            }
        } catch (e: Exception) {
            println("REBAHIN SEARCH ERROR: ${e.message}")
            emptyList()
        }
    }

    // ==============================
    // DETAIL FILM & EPISODE
    // ==============================

    override suspend fun load(url: String): LoadResponse {
        val resolvedUrl = fixUrl(url)
        val response = app.get(
            resolvedUrl,
            headers = defaultHeaders,
            referer = "${currentBaseUrl()}/"
        )

        val isChallenge = logResponse("REBAHIN LOAD", resolvedUrl, response)
        if (isChallenge) {
            throw ErrorLoadingException("Blocked by Cloudflare / challenge")
        }

        val doc = response.document
        val pageOrigin = extractOrigin(response.url)

        val title = doc.selectFirst("meta[property=og:title]")
            ?.attr("content")
            ?.trim()
            ?.substringBefore(" - ")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1, .entry-title")
                ?.text()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("Title not found")

        val poster = listOf(
            doc.selectFirst("meta[property=og:image]")?.attr("content"),
            doc.selectFirst(".poster img, .thumb img, article img")?.attr("data-src"),
            doc.selectFirst(".poster img, .thumb img, article img")?.attr("src")
        ).firstOrNull { !it.isNullOrBlank() && !it.startsWith("data:image", true) }
            ?.let { fixUrl(it, pageOrigin) }

        val description = doc.selectFirst("meta[property=og:description]")
            ?.attr("content")
            ?.trim()
            ?.ifBlank { null }

        val year = doc.selectFirst(".year, .release, span:contains(20), span:contains(19)")
            ?.text()
            ?.let { text ->
                Regex("""\b(19|20)\d{2}\b""")
                    .find(text)
                    ?.groupValues
                    ?.firstOrNull()
                    ?.toIntOrNull()
            }

        val tags = doc.select("a[href*=genre], a[href*=category]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val episodeElements = doc.select(
            ".ep-list a[href], .episodes a[href], .episodelist a[href], " +
                "a[href*=/episode-], a[href*=-episode-]"
        )

        val isTv = resolvedUrl.contains("/tv/", ignoreCase = true) ||
            resolvedUrl.contains("/series/", ignoreCase = true) ||
            episodeElements.isNotEmpty()

        return if (isTv) {
            val episodes = episodeElements.mapNotNull { a ->
                val rawHref = a.attr("href").trim()
                if (rawHref.isBlank()) return@mapNotNull null

                val epUrl = fixUrl(rawHref, pageOrigin)
                    .substringBefore("#")
                    .trim()

                if (
                    epUrl.isBlank() ||
                    epUrl.equals(response.url, ignoreCase = true) ||
                    epUrl.contains("share=", true) ||
                    epUrl.contains("intent=", true)
                ) return@mapNotNull null

                val labelText = a.text().replace(Regex("\\s+"), " ").trim()
                val epNum = Regex("""(?:episode|eps|ep)?\s*[-:#]?\s*(\d{1,4})""", RegexOption.IGNORE_CASE)
                    .find(labelText)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.toIntOrNull()
                    ?: Regex("""episode[-/](\d{1,4})""", RegexOption.IGNORE_CASE)
                        .find(epUrl)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.toIntOrNull()

                newEpisode(epUrl) {
                    name = labelText.ifBlank { "Episode ${epNum ?: ""}".trim() }
                    episode = epNum
                }
            }
                .distinctBy { it.data }
                .sortedWith(compareBy<Episode> { it.episode ?: Int.MAX_VALUE }.thenBy { it.name })

            println("REBAHIN EPISODES: ${episodes.size} (raw=${episodeElements.size})")

            newTvSeriesLoadResponse(
                title,
                response.url,
                TvType.TvSeries,
                episodes
            ) {
                posterUrl = poster
                plot = description
                this.tags = tags
                this.year = year
            }
        } else {
            newMovieLoadResponse(
                title,
                response.url,
                TvType.Movie,
                response.url
            ) {
                posterUrl = poster
                plot = description
                this.tags = tags
                this.year = year
            }
        }
    }

    // ==============================
    // LINK VIDEO (LOADLINKS)
    // ==============================

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val targetUrl = fixUrl(data)
        val resp = app.get(
            targetUrl,
            headers = defaultHeaders,
            referer = "${currentBaseUrl()}/"
        )

        val isChallenge = logResponse("REBAHIN LINKS", targetUrl, resp)
        if (isChallenge) {
            return false
        }

        val doc = resp.document
        val pageOrigin = extractOrigin(resp.url)
        val html = resp.text.replace("\\\"", "\"")
        val seenLinks = mutableSetOf<String>()
        var found = false

        // 1. Embed / Iframe -> serahkan ke extractor Cloudstream
        val embedEls = doc.select(
            "iframe[src], iframe[data-src], source[src], video[src]"
        )
        println("REBAHIN EMBEDS FOUND: ${embedEls.size}")

        for (el in embedEls) {
            val rawSrc = listOf(
                el.attr("data-src"),
                el.attr("src")
            ).firstOrNull { !it.isNullOrBlank() }?.trim() ?: continue

            val fixed = fixUrl(rawSrc, pageOrigin)
            if (fixed.isBlank() || !seenLinks.add("embed:$fixed")) continue

            val isDirectMedia = fixed.contains(".m3u8", true) || fixed.contains(".mp4", true)
            if (isDirectMedia) {
                found = true
                callback(
                    newExtractorLink(
                        source = name,
                        name = "$name Direct",
                        url = fixed
                    ) {
                        referer = "${currentBaseUrl()}/"
                        quality = Qualities.Unknown.value
                    }
                )
            } else {
                val extracted = loadExtractor(
                    fixed,
                    "${currentBaseUrl()}/",
                    subtitleCallback,
                    callback
                )
                if (extracted) {
                    found = true
                } else {
                    println("REBAHIN EXTRACTOR MISS: $fixed")
                }
            }
        }

        // 2. Direct stream dari JSON/JS (playbackUrl / file / sources)
        val streamPatterns = listOf(
            Regex(""""playbackUrl"\s*:\s*"([^"]+)""""),
            Regex("""(?:file|src)\s*:\s*["']([^"']+\.(?:m3u8|mp4)[^"']*)["']""", RegexOption.IGNORE_CASE)
        )

        var regexHits = 0
        for (pattern in streamPatterns) {
            for (match in pattern.findAll(html)) {
                val candidate = match.groupValues[1]
                    .replace("\\/", "/")
                    .trim()
                val fixed = fixUrl(candidate, pageOrigin)
                if (fixed.isBlank() || !seenLinks.add("stream:$fixed")) continue

                regexHits++
                found = true
                callback(
                    newExtractorLink(
                        source = name,
                        name = "$name Stream",
                        url = fixed
                    ) {
                        referer = "${currentBaseUrl()}/"
                        quality = Qualities.Unknown.value
                    }
                )
            }
        }

        println("REBAHIN STREAM REGEX HITS: $regexHits | FOUND: $found")
        return found
    }
}
