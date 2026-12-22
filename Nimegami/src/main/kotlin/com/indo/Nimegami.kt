
package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.nodes.Element
import java.net.URLDecoder
import java.net.URLEncoder

class Nimegami : MainAPI() {

    override var mainUrl = "https://nimegami.id"
    override var name = "Nimegami"
    override val hasMainPage = true
    override var lang = "id"
    override val hasDownloadSupport = true

    override val supportedTypes = setOf(
        TvType.Anime,
        TvType.AnimeMovie,
        TvType.OVA
    )

    private val headers = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36",
        "Referer" to "$mainUrl/",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Encoding" to "gzip"
    )

    override val mainPage = mainPageOf(
        "$mainUrl/anime/?sort=updated" to "Anime Terbaru",
        "$mainUrl/anime/?status=RELEASING&sort=updated" to "Sedang Tayang",
        "$mainUrl/anime/?sort=popular" to "Anime Populer"
    )

    private fun absoluteUrl(url: String): String {
        if (url.isBlank()) return ""

        return when {
            url.startsWith("http") -> url
            url.startsWith("//") -> "https:$url"
            else -> fixUrl(url)
        }
    }

    // ================= POSTER =================

    private fun imageUrl(img: Element?): String? {
        if (img == null) return null

        val src = img.attr("srcset")
            .substringBefore(",")
            .substringBefore(" ")
            .ifBlank { img.attr("src") }
            .ifBlank { img.attr("data-src") }
            .ifBlank { img.attr("data-lazy-src") }

        if (src.isBlank()) return null

        val encoded = Regex("[?&]url=([^&]+)")
            .find(src)
            ?.groupValues
            ?.getOrNull(1)

        val finalUrl = if (encoded != null) {
            try {
                URLDecoder.decode(encoded, "UTF-8")
            } catch (_: Exception) {
                encoded
            }
        } else {
            src
        }

        return absoluteUrl(finalUrl)
    }

    // ================= CATALOG PARSER =================

    private fun findCards(
        doc: org.jsoup.nodes.Document
    ): List<SearchResponse> {

        val results = mutableListOf<SearchResponse>()
        val seen = mutableSetOf<String>()

        val cards = doc.select(
            "article.anime-card > a.poster-link"
        )

        for (link in cards) {

            val href = link.attr("abs:href")
                .ifBlank {
                    absoluteUrl(link.attr("href"))
                }

            if (href.isBlank()) continue
            if (!seen.add(href)) continue

            val img = link.selectFirst("img")

            val title = img?.attr("alt")
                ?.takeIf { it.isNotBlank() }
                ?: link.attr("aria-label")
                    .removePrefix("Lihat ")
                    .trim()

            if (title.isBlank()) continue

            val poster = imageUrl(img)

            val cardText = link.parent()?.text()
                ?.uppercase().orEmpty()

            val type = when {
                cardText.contains("MOVIE") -> TvType.AnimeMovie
                cardText.contains("OVA") -> TvType.OVA
                else -> TvType.Anime
            }

            results.add(
                newAnimeSearchResponse(
                    title,
                    href,
                    type
                ) {
                    this.posterUrl = poster
                }
            )
        }

        return results
    }

    // ================= MAIN PAGE =================

    private fun pageUrl(
        base: String,
        page: Int
    ): String {
        val separator = if (base.contains("?")) "&" else "?"
        return "$base${separator}page=$page"
    }

     suspend fun getMainPage(
     override suspend fun getMainPage(
    page: Int,
    request: MainPageRequest
): HomePageResponse {

    val url = "$mainUrl/anime/?sort=updated&page=$page"

    val response = app.get(
        url,
        headers = headers
    )

    val doc = response.document

    val cards = doc.select("article.anime-card > a.poster-link")

    val debug = newAnimeSearchResponse(
        "DEBUG | HTTP: ${response.code} | Judul: ${doc.title()} | Kartu: ${cards.size}",
        mainUrl,
        TvType.Anime
    )

    return newHomePageResponse(
        request.name,
        listOf(
            HomePageList(
                "Hasil Pemeriksaan",
                listOf(debug)
            )
        )
    )
}

    // ================= SEARCH =================

    override suspend fun search(
        query: String
    ): List<SearchResponse> {

        val encoded = URLEncoder.encode(
            query.trim(),
            "UTF-8"
        )

        val url = "$mainUrl/anime/?q=$encoded"

        val doc = app.get(
            url,
            headers = headers
        ).document

        return findCards(doc)
    }

    // ================= LOAD DETAILS =================

    override suspend fun load(url: String): LoadResponse {

        val doc = app.get(
            url,
            headers = headers
        ).document

        val rawTitle = doc.selectFirst("h1")?.text()
            ?: doc.selectFirst(
                "meta[property=og:title]"
            )?.attr("content")
            ?: "Anime"

        val title = rawTitle
            .replace(
                Regex("(?i)^Nonton\\s+"),
                ""
            )
            .replace(
                Regex("(?i)\\s+Episode\\s+\\d+.*$"),
                ""
            )
            .replace(
                Regex("(?i)\\s+Subtitle Indonesia.*$"),
                ""
            )
            .trim()

        val poster = doc.selectFirst(
            "meta[property=og:image]"
        )?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: imageUrl(doc.selectFirst("img"))

        val description = doc.selectFirst(
            ".synopsis, .anime-synopsis, #synopsis, " +
            "[class*=synopsis], meta[name=description]"
        )?.let {
            if (it.tagName() == "meta") {
                it.attr("content")
            } else {
                it.text()
            }
        }

        val genres = doc.select(
            "a[href*='/genre/'], a[href*='/genres/']"
        ).map {
            it.text().trim()
        }.filter {
            it.isNotBlank()
        }.distinct()

        val infoText = doc.text()

        val year = Regex(
            "\\b(19\\d{2}|20\\d{2})\\b"
        ).find(infoText)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()

        val episodeNumbers = mutableSetOf<Int>()

        val episodeSelectors = listOf(
            "a[href*=episode]",
            ".episode-list a",
            ".episodes a",
            "[class*=episode] a",
            "a[href*='#episode']"
        )

        for (selector in episodeSelectors) {
            doc.select(selector).forEach { element ->

                val text = element.text()
                val href = element.attr("href")

                val number = Regex(
                    "(?i)(?:episode|ep)[\\s\\-._]*(\\d+)"
                ).find("$text $href")
                    ?.groupValues
                    ?.getOrNull(1)
                    ?.toIntOrNull()

                if (number != null && number > 0) {
                    episodeNumbers.add(number)
                }
            }
        }

        if (episodeNumbers.isEmpty()) {

            val total = Regex(
                "(?i)(\\d+)\\s*episode"
            ).find(infoText)
                ?.groupValues
                ?.getOrNull(1)
                ?.toIntOrNull() ?: 1

            for (i in 1..total.coerceAtMost(300)) {
                episodeNumbers.add(i)
            }
        }

        val episodes = episodeNumbers.sorted().map { number ->
            newEpisode("$url::$number") {
                this.name = "Episode $number"
                this.episode = number
            }
        }

        val isMovie = infoText.contains(
            "Movie",
            ignoreCase = true
        ) && !infoText.contains(
            "TV Series",
            ignoreCase = true
        )

        if (isMovie || episodes.size <= 1) {

            return newMovieLoadResponse(
                title,
                url,
                TvType.AnimeMovie,
                "$url::1"
            ) {
                this.posterUrl = poster
                this.plot = description
                this.tags = genres
                this.year = year
            }
        }

        return newAnimeLoadResponse(
            title,
            url,
            TvType.Anime
        ) {
            this.posterUrl = poster
            this.plot = description
            this.tags = genres
            this.year = year

            addEpisodes(
                DubStatus.Subbed,
                episodes
            )
        }
    }

    // ================= VIDEO LINKS =================

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {

        val parts = data.split("::")
        val pageUrl = parts[0]

        val doc = app.get(
            pageUrl,
            headers = headers
        ).document

        var found = false

        val links = doc.select(
            "a[href], iframe[src]"
        )

        for (element in links) {

            val href = when (element.tagName()) {
                "iframe" -> element.attr("src")
                else -> element.attr("href")
            }

            if (href.isBlank()) continue

            val absolute = absoluteUrl(href)

            val isVideoHost = listOf(
                "mp4upload",
                "vidhide",
                "berkasdrive",
                "stream",
                "embed",
                "player",
                "workers.dev"
            ).any {
                absolute.contains(it, ignoreCase = true)
            }

            if (!isVideoHost) continue

            try {
                loadExtractor(
                    absolute,
                    pageUrl,
                    subtitleCallback,
                    callback
                )

                found = true

            } catch (_: Exception) {
                // Continue to next server.
            }
        }

        return found
    }
}
