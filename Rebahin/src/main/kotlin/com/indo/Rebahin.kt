
package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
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
        "" to "Home",
        "movies" to "Movies",
        "tv" to "TV Series"
    )

    // ==============================
    // HALAMAN UTAMA
    // ==============================

    
override suspend fun getMainPage(
    page: Int,
    request: MainPageRequest
): HomePageResponse {

    val base = if (request.data.isBlank()) {
        mainUrl
    } else {
        "$mainUrl/${request.data.trim('/')}"
    }

    val targetUrl = if (page <= 1) {
        base
    } else {
        "$base/page/$page"
    }

    val items: List<SearchResponse> = try {

        val response = app.get(
            targetUrl,
            referer = "$mainUrl/"
        )

        val doc = response.document

        println("REBAHIN URL: $targetUrl")
        println("REBAHIN STATUS: ${response.code}")
        println("REBAHIN TITLE: ${doc.title()}")
        println("REBAHIN HTML SIZE: ${response.text.length}")
        println("REBAHIN IMAGES: ${doc.select("img").size}")
        println("REBAHIN LINKS: ${doc.select("a[href]").size}")

        parseHtmlCards(doc)

    } catch (e: Exception) {

        println("REBAHIN ERROR: ${e.message}")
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
    doc: org.jsoup.nodes.Document
): List<SearchResponse> {

    val results = mutableListOf<SearchResponse>()
    val seen = mutableSetOf<String>()

    val excludedPaths = setOf(
        "",
        "movies",
        "movie",
        "tv",
        "series",
        "genre",
        "country",
        "year",
        "category",
        "tag",
        "search",
        "page"
    )

    val anchors = doc.select(
        "article a[href], " +
        ".item a[href], " +
        ".movie a[href], " +
        ".film a[href], " +
        ".poster a[href], " +
        ".ml-item a[href], " +
        ".thumbnail a[href], " +
        ".card a[href], " +
        "a[href]"
    )

    for (a in anchors) {

        try {

            val href = a.attr("abs:href")
                .ifBlank {
                    fixUrl(a.attr("href"))
                }
                .trim()
                .substringBefore("#")
                .substringBefore("?")

            if (!href.startsWith(mainUrl, true)) continue

            val path = href
                .substringAfter(mainUrl)
                .trim('/')

            if (path.isBlank()) continue

            val firstPath = path
                .substringBefore("/")
                .lowercase()

            if (firstPath in excludedPaths) continue

            if (
                path.startsWith("page/", true) ||
                path.startsWith("wp-", true)
            ) continue

            if (!seen.add(href)) continue

            // Cari gambar poster
            val card = a.parent()
                ?.parent()
                ?: a.parent()

            val img = a.selectFirst("img")
                ?: a.parent()?.selectFirst("img")
                ?: card?.selectFirst("img")
                ?: a.parent()?.parent()
                    ?.selectFirst("img")

            // Ambil URL poster
            val posterCandidates = listOf(
                img?.attr("data-lazy-src"),
                img?.attr("data-src"),
                img?.attr("data-original"),
                img?.attr("data-thumb"),
                img?.attr("src"),
                a.attr("data-poster")
            )

            val poster = posterCandidates
                .firstOrNull {
                    !it.isNullOrBlank() &&
                    !it.startsWith("data:image")
                }
                ?.let {
                    fixUrl(it)
                }

            // Cari judul film
            val title = listOf(
                a.attr("title"),
                img?.attr("alt"),
                a.selectFirst(
                    "h1, h2, h3, h4, .title, .tt"
                )?.text(),
                card?.selectFirst(
                    ".title, .tt, h2, h3, h4"
                )?.text(),
                a.text(),
                card?.text()
            )
                .firstOrNull {
                    !it.isNullOrBlank()
                }
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                ?.takeIf {
                    it.length >= 2 &&
                    it.length <= 180
                }

            if (title.isNullOrBlank()) continue

            // Tentukan jenis konten
            val isSeries =
                path.contains("/series/", true) ||
                path.contains("/tv/", true) ||
                path.contains("/drama/", true) ||
                title.contains("episode", true)

            results.add(
                newMovieSearchResponse(
                    title,
                    href,
                    if (isSeries) {
                        TvType.TvSeries
                    } else {
                        TvType.Movie
                    }
                ) {
                    posterUrl = poster
                }
            )

        } catch (e: Exception) {
            println(
                "REBAHIN PARSE ITEM ERROR: ${e.message}"
            )
        }
    }

    println("REBAHIN TOTAL LINKS: ${anchors.size}")
    println("REBAHIN FOUND FILMS: ${results.size}")

    return results
}



    // ==============================
    // PENCARIAN
    // ==============================

    override suspend fun search(
        query: String
    ): List<SearchResponse> {

        return try {
            val encoded = URLEncoder.encode(query, "UTF-8")

            val doc = app.get(
                "$mainUrl/?s=$encoded",
                referer = "$mainUrl/"
            ).document

            parseHtmlCards(doc)

        } catch (e: Exception) {
            println("REBAHIN SEARCH ERROR: ${e.message}")
            emptyList()
        }
    }

    // ==============================
    // DETAIL FILM
    // ==============================

    override suspend fun load(url: String): LoadResponse {

        val doc = app.get(
            url,
            referer = "$mainUrl/"
        ).document

        val title = doc.selectFirst(
            "meta[property=og:title]"
        )?.attr("content")
            ?.trim()
            ?.substringBefore(" - ")
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: doc.selectFirst("h1")
                ?.text()
                ?.trim()
                ?.takeIf { it.isNotBlank() }
            ?: throw ErrorLoadingException("Title not found")

        val poster = doc.selectFirst(
            "meta[property=og:image]"
        )?.attr("content")
            ?.ifBlank { null }
            ?: doc.selectFirst("img")
                ?.attr("src")
                ?.ifBlank { null }

        val description = doc.selectFirst(
            "meta[property=og:description]"
        )?.attr("content")
            ?.ifBlank { null }

        val year = doc.selectFirst(
            ".year, .release, span:contains(20), span:contains(19)"
        )?.text()
            ?.let {
                Regex("""\b(19|20)\d{2}\b""")
                    .find(it)
                    ?.groupValues
                    ?.firstOrNull()
                    ?.toIntOrNull()
            }

        val tags = doc.select(
            "a[href*=genre], a[href*=category]"
        ).map {
            it.text().trim()
        }.filter {
            it.isNotBlank()
        }.distinct()

        val isTv = url.contains(
            "/tv/",
            ignoreCase = true
        ) || url.contains(
            "/series/",
            ignoreCase = true
        )

        return if (isTv) {

            val episodes = doc.select(
                "a[href*=/episode-], a[href*=eps], .ep-list a, .episodes a"
            ).mapNotNull { a ->

                val epUrl = a.attr("abs:href")
                    .ifBlank { fixUrl(a.attr("href")) }

                if (epUrl.isBlank()) {
                    return@mapNotNull null
                }

                val text = a.text().trim()

                val epNum = Regex("""(\d+)""")
                    .find(text)
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.toIntOrNull()

                newEpisode(epUrl) {
                    name = text.ifBlank {
                        "Episode ${epNum ?: ""}".trim()
                    }
                    episode = epNum
                }

            }.distinctBy {
                it.data
            }

            newTvSeriesLoadResponse(
                title,
                url,
                TvType.TvSeries,
                episodes
            ) {
                posterUrl = poster?.let { fixUrl(it) }
                plot = description
                this.tags = tags
                this.year = year
            }

        } else {

            newMovieLoadResponse(
                title,
                url,
                TvType.Movie,
                url
            ) {
                posterUrl = poster?.let { fixUrl(it) }
                plot = description
                this.tags = tags
                this.year = year
            }
        }
    }

    // ==============================
    // LINK VIDEO
    // ==============================

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {

        val resp = app.get(
            data,
            referer = "$mainUrl/"
        )

        val doc = resp.document
        val html = resp.text.replace("\\\"", "\"")

        var found = false

        doc.select(
            "iframe[src], source[src], video[src]"
        ).forEach { el ->

            val src = el.attr("abs:src")
                .ifBlank { el.attr("src") }
                .trim()

            if (src.isNotBlank()) {

                val fixed = fixUrl(src)
                found = true

                loadExtractor(
                    fixed,
                    "$mainUrl/",
                    subtitleCallback
                ) { link ->
                    callback(link)
                }

                callback(
                    newExtractorLink(
                        source = name,
                        name = "$name Embed",
                        url = fixed
                    ) {
                        referer = "$mainUrl/"
                        quality = Qualities.Unknown.value
                    }
                )
            }
        }

        Regex(""""playbackUrl"\s*:\s*"([^"]+)"""")
            .findAll(html)
            .forEach { match ->

                val videoUrl = match.groupValues[1]
                    .replace("\\/", "/")
                    .trim()

                if (videoUrl.isNotBlank()) {

                    found = true

                    callback(
                        newExtractorLink(
                            source = name,
                            name = "$name Stream",
                            url = fixUrl(videoUrl)
                        ) {
                            referer = "$mainUrl/"
                            quality = Qualities.Unknown.value
                        }
                    )
                }
            }

        return found
    }

    // ==============================
    // PERBAIKI URL
    // ==============================

    private fun fixUrl(url: String): String {

        val trimmed = url.trim()

        if (
            trimmed.startsWith("http://") ||
            trimmed.startsWith("https://")
        ) {
            return trimmed
        }

        if (trimmed.startsWith("//")) {
            return "https:$trimmed"
        }

        return "$mainUrl/${trimmed.trimStart('/')}"
    }
}
