
package com.indo

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.*
import com.lagradost.nicehttp.Requests
import org.jsoup.nodes.Element
import org.jsoup.nodes.Document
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

    // HTTP CLIENT
    private val nimegamiHttp by lazy {
        Requests(
            baseClient = app.baseClient.newBuilder()
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                        .newBuilder()
                        .header("Accept-Encoding", "gzip")
                        .build()

                    chain.proceed(request)
                }
                .build(),
            defaultHeaders = app.defaultHeaders,
            defaultReferer = "$mainUrl/"
        )
    }

    // MAIN PAGE
    override val mainPage = mainPageOf(
        "$mainUrl/anime/?sort=updated" to "Terbaru",
        "$mainUrl/anime/" to "Anime",
        "$mainUrl/movie/" to "Movie"
    )

    // IMAGE
    private fun getImage(element: Element): String? {
        val image = element.selectFirst("img") ?: return null

        val raw = image.attr("data-src")
            .ifBlank { image.attr("data-lazy-src") }
            .ifBlank { image.attr("data-original") }
            .ifBlank { image.attr("src") }

        return fixUrlNull(raw)
    }

    // PARSE ANIME CARD
    private fun Element.toAnimeResult(): AnimeSearchResponse? {

        val link = if (tagName() == "a") {
            this
        } else {
            selectFirst("a[href]") ?: return null
        }

        val href = fixUrlNull(link.attr("href"))
            ?: return null

        if (!href.startsWith("$mainUrl/")) return null

        val path = href.removePrefix(mainUrl)
            .substringBefore("?")
            .trim('/')

        if (path.isBlank()) return null

        val excluded = listOf(
            "anime",
            "movie",
            "genre",
            "category",
            "bookmark",
            "login",
            "register",
            "search",
            "about",
            "contact",
            "privacy-policy",
            "terms"
        )

        if (path.lowercase() in excluded) return null

        val image = link.selectFirst("img")
            ?: link.parent()?.selectFirst("img")
            ?: link.parent()?.parent()?.selectFirst("img")

        val title = image?.attr("alt")?.trim()
            .orEmpty()
            .ifBlank {
                link.attr("aria-label")
                    .removePrefix("Lihat ")
                    .trim()
            }
            .ifBlank { link.attr("title").trim() }
            .ifBlank { link.text().trim() }

        if (title.length < 2) return null

        val poster = image?.let {
            it.attr("srcset")
                .substringBefore(",")
                .substringBefore(" ")
                .ifBlank { it.attr("src") }
                .ifBlank { it.attr("data-src") }
                .ifBlank { it.attr("data-lazy-src") }
                .ifBlank { it.attr("data-original") }
        }?.let { fixUrlNull(it) }

        return newAnimeSearchResponse(
            title,
            href,
            TvType.Anime
        ) {
            this.posterUrl = poster
        }
    }

    // PARSE CATALOG
    private fun parseAnimeCards(
        doc: Document
    ): List<SearchResponse> {

        val results = mutableListOf<SearchResponse>()

        doc.select(
            "article.anime-card > a.poster-link"
        ).forEach { link ->

            val result = link.toAnimeResult()
                ?: return@forEach

            results.add(result)
        }

        if (results.isEmpty()) {

            doc.select(
                ".anime-card a[href], " +
                ".poster-link[href], " +
                ".anime-item a[href]"
            ).forEach { element ->

                val result = element.toAnimeResult()
                    ?: return@forEach

                results.add(result)
            }
        }

        return results.distinctBy { it.url }
    }

    // HOME / CATALOG
    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {

        val targetUrl = when {

            request.data.contains("/movie/") -> {
                if (page > 1) {
                    "$mainUrl/movie/?page=$page"
                } else {
                    "$mainUrl/movie/"
                }
            }

            request.name == "Terbaru" -> {
                if (page > 1) {
                    "$mainUrl/anime/?sort=updated&page=$page"
                } else {
                    "$mainUrl/anime/?sort=updated"
                }
            }

            else -> {
                if (page > 1) {
                    "$mainUrl/anime/?page=$page"
                } else {
                    "$mainUrl/anime/"
                }
            }
        }

        val doc = nimegamiHttp.get(targetUrl).document

        val results = parseAnimeCards(doc)

        val hasNext = doc.selectFirst(
            "a.page-arrow[aria-label=Halaman berikutnya]"
        ) != null

        return newHomePageResponse(
            listOf(
                HomePageList(
                    request.name,
                    results
                )
            ),
            hasNext
        )
    }

    // SEARCH
    override suspend fun search(
        query: String
    ): List<SearchResponse> {

        val encoded = URLEncoder.encode(query, "UTF-8")

        val urls = listOf(
            "$mainUrl/anime/?q=$encoded",
            "$mainUrl/?q=$encoded"
        )

        for (url in urls) {

            val doc = nimegamiHttp.get(url).document
            val results = parseAnimeCards(doc)

            if (results.isNotEmpty()) {
                return results
            }
        }

        return emptyList()
    }

    // DETAIL ANIME
    override suspend fun load(
        url: String
    ): LoadResponse {

        val doc = nimegamiHttp.get(url).document

        val title = doc.selectFirst(
            "header.post-header h1, h1"
        )?.text()?.trim()
            ?.replace(
                Regex(
                    "^Nonton\\s+",
                    RegexOption.IGNORE_CASE
                ),
                ""
            )
            ?.replace(
                Regex(
                    "\\s+Episode\\s+\\d+.*$",
                    RegexOption.IGNORE_CASE
                ),
                ""
            )
            ?.takeIf { it.isNotBlank() }
            ?: "Nimegami"

        val poster = doc.selectFirst(
            "meta[property=og:image]"
        )?.attr("content")
            ?.let { fixUrlNull(it) }
            ?: doc.selectFirst(
                "div.detail-poster img, img[alt]"
            )?.let { getImage(it) }

        val plot = doc.selectFirst(
            ".sinopsis, .description, .entry-content, " +
            "[class*=synopsis], .synopsis-block"
        )?.text()?.trim()

        val tags = doc.select(
            "a[href*=genre], a[href*=category], " +
            ".genres a, .tags a, .post-genres a"
        )
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        // EPISODES
val episodes = mutableListOf<Episode>()

val episodeNumbers = doc.select("a[href]")
    .mapNotNull { element ->
        Regex("""/download/(\d+)/""")
            .find(element.attr("href"))
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
    }
    .distinct()
    .sorted()

episodeNumbers.forEach { number ->

    episodes.add(
        newEpisode("$url#episode_$number") {
            name = "Episode $number"
            episode = number
        }
    )
}

val sortedEpisodes = episodes

        // DETECT MOVIE
        val pageText = doc.text()

        val isMovie = pageText.contains(
            Regex("MOVIE", RegexOption.IGNORE_CASE)
        ) && !pageText.contains(
            Regex("TV SERIES", RegexOption.IGNORE_CASE)
        )

        // MOVIE RESPONSE
        if (isMovie && sortedEpisodes.isEmpty()) {

            return newMovieLoadResponse(
                title,
                url,
                TvType.AnimeMovie,
                url
            ) {
                this.posterUrl = poster
                this.plot = plot
                this.tags = tags
            }
        }

        // ANIME RESPONSE
        return newAnimeLoadResponse(
            title,
            url,
            TvType.Anime
        ) {
            this.posterUrl = poster
            this.plot = plot
            this.tags = tags

            addEpisodes(
                DubStatus.Subbed,
                sortedEpisodes
            )
        }
    }

    // VIDEO LINKS
    


override suspend fun loadLinks(
    data: String,
    isCasting: Boolean,
    subtitleCallback: (SubtitleFile) -> Unit,
    callback: (ExtractorLink) -> Unit
): Boolean {

    // Ambil nomor episode
    val episodeNumber = Regex("""#episode_(\d+)""")
        .find(data)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()
        ?: return false

    val pageUrl = data.substringBefore("#")

    var found = false

    val candidates = linkedSetOf<String>()

    // Fungsi normalisasi URL
    val addCandidate: (String) -> Unit = { raw ->

        val cleaned = raw
            .replace("\\/", "/")
            .replace("&amp;", "&")
            .replace("\\u0026", "&")
            .trim()
            .trim('"', '\'', '`')
            .trimEnd(';', ',', ')', ']')

        val fixed = fixUrlNull(cleaned)

        if (
            fixed != null &&
            fixed.startsWith("http") &&
            !fixed.contains("javascript:", true)
        ) {
            candidates.add(fixed)
        }
    }

    // 1. Ambil halaman anime
    val pageDoc = try {
        nimegamiHttp.get(pageUrl).document
    } catch (e: Exception) {
        return false
    }

    // 2. Cari sumber video langsung
    pageDoc.select(
        "iframe[src], iframe[data-src], " +
        "video[src], video source[src], " +
        "[data-src], [data-url], " +
        "[data-embed], [data-player]"
    ).forEach { element ->

        val raw = element.attr("src")
            .ifBlank { element.attr("data-src") }
            .ifBlank { element.attr("data-url") }
            .ifBlank { element.attr("data-embed") }
            .ifBlank { element.attr("data-player") }

        addCandidate(raw)
    }

    // 3. Cari URL video di dalam JavaScript
    pageDoc.select("script").forEach { script ->

        val content = script.data() + script.html()

        val patterns = listOf(
            Regex("""https?://[^"'<>\\\s]+"""),
            Regex("""(?:file|src|url|embed|iframe)\s*[:=]\s*["']([^"']+)["']"""),
            Regex("""(?:file|src|url|embed|iframe)\s*[:=]\s*`([^`]+)`""")
        )

        patterns.forEachIndexed { index, pattern ->

            pattern.findAll(content).forEach { match ->

                val raw = if (index == 0) {
                    match.value
                } else {
                    match.groupValues.getOrNull(1).orEmpty()
                }

                if (
                    raw.contains(".m3u8", true) ||
                    raw.contains(".mp4", true) ||
                    raw.contains("embed", true) ||
                    raw.contains("player", true) ||
                    raw.contains("drive", true) ||
                    raw.contains("vidhide", true) ||
                    raw.contains("kraken", true)
                ) {
                    addCandidate(raw)
                }
            }
        }
    }

    // 4. Cari link download sesuai episode
    val downloadLinks = pageDoc.select("a[href*='/download/']")
        .mapNotNull { element ->

            val href = fixUrlNull(element.attr("href"))
                ?: return@mapNotNull null

            val match = Regex(
                """/download/(\d+)/(\d+p)/"""
            ).find(href) ?: return@mapNotNull null

            val number = match.groupValues[1].toIntOrNull()
                ?: return@mapNotNull null

            if (number != episodeNumber) {
                return@mapNotNull null
            }

            Triple(
                href,
                match.groupValues[2],
                element.text().trim()
            )
        }
        .sortedByDescending {
            it.second.removeSuffix("p").toIntOrNull() ?: 0
        }

    // 5. Periksa halaman download
    for ((downloadUrl, quality, serverName) in downloadLinks) {

        try {

            val response = nimegamiHttp.get(downloadUrl)

            val redirectUrl = response.url

            if (
                redirectUrl.startsWith("http") &&
                !redirectUrl.contains("nimegami.id", true)
            ) {
                addCandidate(redirectUrl)
            }

            val downloadDoc = response.document

            downloadDoc.select(
                "iframe[src], iframe[data-src], " +
                "video[src], video source[src], " +
                "[data-src], [data-url], " +
                "[data-embed], [data-player]"
            ).forEach { element ->

                val raw = element.attr("src")
                    .ifBlank { element.attr("data-src") }
                    .ifBlank { element.attr("data-url") }
                    .ifBlank { element.attr("data-embed") }
                    .ifBlank { element.attr("data-player") }

                addCandidate(raw)
            }
            //VIDEO LINK

override suspend fun loadLinks(
    data: String,
    isCasting: Boolean,
    subtitleCallback: (SubtitleFile) -> Unit,
    callback: (ExtractorLink) -> Unit
): Boolean {

    val episodeNumber = Regex("""#episode_(\d+)""")
        .find(data)
        ?.groupValues
        ?.getOrNull(1)
        ?.toIntOrNull()
        ?: return false

    val pageUrl = data.substringBefore("#")

    val candidates = linkedSetOf<String>()
    var found = false

    fun addUrl(raw: String, baseUrl: String) {
        val value = raw
            .replace("\\/", "/")
            .replace("&amp;", "&")
            .replace("\\u0026", "&")
            .trim()
            .trim('"', '\'', '`')
            .trimEnd(';', ',', ')', ']')

        if (
            value.isBlank() ||
            value.startsWith("javascript:", true) ||
            value.startsWith("data:", true)
        ) return

        val fixed = fixUrlNull(value)
        if (fixed != null && fixed.startsWith("http")) {
            candidates.add(fixed)
        }
    }

    // 1. Ambil halaman detail
    val detailDoc = try {
        nimegamiHttp.get(pageUrl).document
    } catch (e: Exception) {
        return false
    }

    // 2. Cari URL streaming episode
    val streamingUrls = detailDoc.select("a[href]")
        .mapNotNull { element ->

            val href = fixUrlNull(element.attr("href"))
                ?: return@mapNotNull null

            val match = Regex(
                """/streaming/(\d+)/(\d+p)/"""
            ).find(href) ?: return@mapNotNull null

            val number = match.groupValues[1].toIntOrNull()
                ?: return@mapNotNull null

            if (number != episodeNumber) {
                return@mapNotNull null
            }

            Triple(
                href,
                match.groupValues[2],
                element.text().trim()
            )
        }
        .distinctBy { it.first }
        .sortedByDescending {
            it.second.removeSuffix("p").toIntOrNull() ?: 0
        }

    // 3. Jika link tidak ditemukan, jangan langsung berhenti.
    // Periksa link download sebagai fallback.
    val downloadUrls = detailDoc.select("a[href*='/download/']")
        .mapNotNull { element ->

            val href = fixUrlNull(element.attr("href"))
                ?: return@mapNotNull null

            val match = Regex(
                """/download/(\d+)/(\d+p)/"""
            ).find(href) ?: return@mapNotNull null

            if (
                match.groupValues[1].toIntOrNull() != episodeNumber
            ) return@mapNotNull null

            Triple(
                href,
                match.groupValues[2],
                element.text().trim()
            )
        }

    val targets = (streamingUrls + downloadUrls)
        .distinctBy { it.first }
        .sortedByDescending {
            it.second.removeSuffix("p").toIntOrNull() ?: 0
        }

    // 4. Kunjungi setiap halaman player
    for ((targetUrl, quality, serverName) in targets) {

        try {

            val response = nimegamiHttp.get(targetUrl)
            val playerDoc = response.document

            // Redirect
            if (
                response.url.startsWith("http") &&
                !response.url.contains("nimegami.id", true)
            ) {
                candidates.add(response.url)
            }

            // 5. Cari iframe dan video
            playerDoc.select(
                "iframe[src], iframe[data-src], " +
                "video[src], video source[src], " +
                "[data-src], [data-url], " +
                "[data-embed], [data-player]"
            ).forEach { element ->

                val raw = element.attr("src")
                    .ifBlank { element.attr("data-src") }
                    .ifBlank { element.attr("data-url") }
                    .ifBlank { element.attr("data-embed") }
                    .ifBlank { element.attr("data-player") }


    // VIDEO LINKS
    
    // VIDEO LINKS
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {

        val episodeNumber = Regex("""#episode_(\d+)""")
            .find(data)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: return false

        val pageUrl = data.substringBefore("#")

        // URL kandidat dan referer asalnya
        val candidates = linkedMapOf<String, String>()

        fun addCandidate(raw: String, baseUrl: String) {
            val cleaned = raw
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .replace("\\u0026", "&")
                .trim()
                .trim('"', '\'', '`')
                .trimEnd(';', ',', ')', ']')

            if (
                cleaned.isBlank() ||
                cleaned.startsWith("javascript:", true) ||
                cleaned.startsWith("data:", true)
            ) return

            val resolved = try {
                java.net.URL(
                    java.net.URL(baseUrl),
                    cleaned
                ).toString()
            } catch (_: Exception) {
                return
            }

            val isVideo = resolved.contains(".m3u8", true) ||
                resolved.contains(".mp4", true) ||
                resolved.contains(".mpd", true)

            val isExternal = !resolved.contains(
                "nimegami.id",
                true
            )

            if (resolved.startsWith("http") && (isExternal || isVideo)) {
                candidates.putIfAbsent(resolved, baseUrl)
            }
        }

        // Memeriksa halaman player
        fun scanPlayer(
            doc: Document,
            baseUrl: String
        ) {

            // 1. Iframe dan video
            doc.select(
                "iframe[src], iframe[data-src], " +
                "video[src], video source[src], " +
                "source[src], [data-src], " +
                "[data-url], [data-embed], [data-player]"
            ).forEach { element ->

                val raw = element.attr("src")
                    .ifBlank { element.attr("data-src") }
                    .ifBlank { element.attr("data-url") }
                    .ifBlank { element.attr("data-embed") }
                    .ifBlank { element.attr("data-player") }

                addCandidate(raw, baseUrl)
            }

            // 2. Link eksternal
            doc.select("a[href]").forEach { element ->

                val href = element.attr("abs:href")
                    .ifBlank { element.attr("href") }

                if (
                    href.contains("hianime", true) ||
                    href.contains("player", true) ||
                    href.contains("stream", true) ||
                    href.contains("vid", true) ||
                    href.contains("embed", true)
                ) {
                    addCandidate(href, baseUrl)
                }
            }

            // 3. URL dalam JavaScript
            doc.select("script").forEach { script ->

                val content = script.data() + script.html()

                val patterns = listOf(
                    Regex("""https?://[^"'<>\\\s]+"""),
                    Regex(
                        """(?:file|src|url|embed|iframe)\s*[:=]\s*["']([^"']+)["']"""
                    ),
                    Regex(
                        """(?:file|src|url|embed|iframe)\s*[:=]\s*`([^`]+)`"""
                    )
                )

                patterns.forEachIndexed { index, pattern ->

                    pattern.findAll(content).forEach { match ->

                        val raw = if (index == 0) {
                            match.value
                        } else {
                            match.groupValues.getOrNull(1).orEmpty()
                        }

                        if (
                            raw.contains("hianime", true) ||
                            raw.contains("player", true) ||
                            raw.contains("embed", true) ||
                            raw.contains("stream", true) ||
                            raw.contains(".m3u8", true) ||
                            raw.contains(".mp4", true)

    // VIDEO LINKS
    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {

        val episodeNumber = Regex("""#episode_(\d+)""")
            .find(data)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
            ?: return false

        val pageUrl = data.substringBefore("#")
        val candidates = linkedMapOf<String, String>()

        // Normalisasi URL
        fun addCandidate(raw: String, baseUrl: String) {
            val cleaned = raw
                .replace("\\/", "/")
                .replace("&amp;", "&")
                .replace("\\u0026", "&")
                .trim()
                .trim('"', '\'', '`')
                .trimEnd(';', ',', ')', ']')

            if (
                cleaned.isBlank() ||
                cleaned.startsWith("javascript:", true) ||
                cleaned.startsWith("data:", true)
            ) return

            val resolved = try {
                java.net.URL(
                    java.net.URL(baseUrl),
                    cleaned
                ).toString()
            } catch (_: Exception) {
                return
            }

            if (
                resolved.startsWith("http") &&
                (
                    !resolved.contains("nimegami.id", true) ||
                    resolved.contains(".m3u8", true) ||
                    resolved.contains(".mp4", true) ||
                    resolved.contains(".mpd", true)
                )
            ) {
                candidates.putIfAbsent(resolved, baseUrl)
            }
        }

        // Scan halaman player
        fun scanPlayer(doc: Document, baseUrl: String) {

            // Iframe dan video
            doc.select(
                "iframe[src], iframe[data-src], " +
                "video[src], video source[src], " +
                "source[src], [data-src], [data-url], " +
                "[data-embed], [data-player]"
            ).forEach { element ->

                val raw = element.attr("src")
                    .ifBlank { element.attr("data-src") }
                    .ifBlank { element.attr("data-url") }
                    .ifBlank { element.attr("data-embed") }
                    .ifBlank { element.attr("data-player") }

                addCandidate(raw, baseUrl)
            }

            // Link player
            doc.select("a[href]").forEach { element ->

                val href = element.attr("abs:href")

                if (
                    href.contains("hianime", true) ||
                    href.contains("embed", true) ||
                    href.contains("player", true) ||
                    href.contains("stream", true)
                ) {
                    addCandidate(href, baseUrl)
                }
            }

            // JavaScript
            doc.select("script").forEach { script ->

                val content = script.data() + script.html()

                val patterns = listOf(
                    Regex("""https?://[^"'<>\\\s]+"""),
                    Regex(
                        """(?:file|src|url|embed|iframe)\s*[:=]\s*["']([^"']+)["']"""
                    ),
                    Regex(
                        """(?:file|src|url|embed|iframe)\s*[:=]\s*`([^`]+)`"""
                    )
                )

                patterns.forEachIndexed { index, pattern ->

                    pattern.findAll(content).forEach { match ->

                        val raw = if (index == 0) {
                            match.value
                        } else {
                            match.groupValues.getOrNull(1).orEmpty()
                        }

                        if (
                            raw.contains("hianime", true) ||
                            raw.contains("embed", true) ||
                            raw.contains("player", true) ||
                            raw.contains("stream", true) ||
                            raw.contains(".m3u8", true) ||
                            raw.contains(".mp4", true)
                        ) {
                            addCandidate(raw, baseUrl)
                        }
                    }
                }
            }
        }

        // 1. Ambil halaman detail
        val detailDoc = try {
            nimegamiHttp.get(pageUrl).document
        } catch (e: Exception) {
            return false
        }

        // 2. Ambil link download sesuai episode
        val downloadLinks = detailDoc.select("a[href]")
            .mapNotNull { element ->

                val href = element.attr("abs:href")
                    .ifBlank { element.attr("href") }

                val match = Regex(
                    """/download/(\d+)/(\d+p)/([^/?#]+)"""
                ).find(href) ?: return@mapNotNull null

                val number = match.groupValues[1].toIntOrNull()
                    ?: return@mapNotNull null

                if (number != episodeNumber) {
                    return@mapNotNull null
                }

                Triple(
                    href,
                    match.groupValues[2],
                    element.text().trim()
                )
            }
            .distinctBy { it.first }
            .sortedByDescending {
                it.second.removeSuffix("p").toIntOrNull() ?: 0
            }

        // 3. Scan halaman detail
        scanPlayer(detailDoc, pageUrl)

        // 4. Buka halaman download
        for ((downloadUrl, quality, server) in downloadLinks) {

            try {

                val response = nimegamiHttp.get(downloadUrl)

                if (response.url != downloadUrl) {
                    addCandidate(response.url, downloadUrl)
                }

                scanPlayer(
                    response.document,
                    response.url
                )

            } catch (e: Exception) {
                continue
            }
        }

        // 5. Jalankan extractor CloudStream
        var found = false

        for ((candidate, referer) in candidates) {

            try {

                val loaded = loadExtractor(
                    candidate,
                    referer,
                    subtitleCallback,
                    callback
                )

                if (loaded) {
                    found = true
                }

            } catch (e: Exception) {
                continue
            }
        }

        return found
    }

}




