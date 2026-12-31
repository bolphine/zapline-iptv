package com.zapline.iptv.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/** A film or series in a list. */
data class Title(
    val id: String,               // IMDb id
    val type: String,             // "movie" or "series"
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val year: String? = null,
    val rating: String? = null,
    val genres: List<String> = emptyList(),
    val description: String? = null,
    val cast: List<String> = emptyList(),
    val director: List<String> = emptyList(),
    /** How popular it is right now (Cinemeta's measure), 0 when unknown. */
    val popularity: Double = 0.0,
) {
    val isSeries get() = type == "series"
    val yearNumber: Int? get() = year?.take(4)?.toIntOrNull()
    val ratingNumber: Double? get() = rating?.toDoubleOrNull()
}

data class Episode(val season: Int, val episode: Int, val name: String, val overview: String?, val thumbnail: String?, val released: Long) {
    val code get() = "S%02dE%02d".format(season, episode)
}

/** Everything on a title's page. */
data class TitleDetail(
    val title: Title,
    val runtimeMin: Int?,
    val cast: List<String>,
    val director: List<String>,
    val episodes: List<Episode>,
    val trailerYoutube: String?,
    val tmdbId: Int?,
    val tvdbId: Int?,
) {
    val seasons: List<Int> get() = episodes.map { it.season }.distinct().sorted().let { s -> s.filter { it > 0 } + s.filter { it == 0 } }
    fun next(after: Episode): Episode? = episodes.filter { it.season > 0 }.sortedWith(compareBy({ it.season }, { it.episode }))
        .firstOrNull { it.season > after.season || (it.season == after.season && it.episode > after.episode) }
}

private fun httpGet(http: OkHttpClient, url: String): String =
    http.newCall(Request.Builder().url(url).header("User-Agent", "ZaplineStream/1.0").build()).execute().use { r ->
        if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
        r.body?.string().orEmpty()
    }

private fun JSONObject.str(k: String) = optString(k).takeIf { it.isNotBlank() && it != "null" }
private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).mapNotNull { optString(it).takeIf { s -> s.isNotBlank() } }
private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

/** Stremio's public catalogue: popular lists, search, and full details with episodes. No key needed. */
class Cinemeta(
    private val http: OkHttpClient = TorBox.defaultClient, private val base: String = "https://v3-cinemeta.strem.io",
    /** Where details are kept, so titles opened before (and downloads) still open without a connection. */
    private val store: java.io.File? = null,
    private val offline: () -> Boolean = { false },
    /** Titles whose details are never cleared out. */
    private val always: () -> Set<String> = { emptySet() },
) {
    private val metaCache = ConcurrentHashMap<String, TitleDetail>()

    /** [list]: "top" (popular), "imdbRating" (best rated), "year". */
    suspend fun catalog(type: String, list: String = "top", genre: String? = null, skip: Int = 0, search: String? = null): List<Title> = withContext(Dispatchers.IO) {
        val extras = listOfNotNull(search?.let { "search=${enc(it)}" }, genre?.let { "genre=${enc(it)}" }, skip.takeIf { it > 0 }?.let { "skip=$it" })
        val url = "$base/catalog/$type/$list" + (if (extras.isEmpty()) "" else "/" + extras.joinToString("&")) + ".json"
        parseMetas(JSONObject(httpGet(http, url)).optJSONArray("metas"), type)
    }

    suspend fun search(q: String): List<Title> {
        val films = runCatching { catalog("movie", search = q) }.getOrDefault(emptyList())
        val series = runCatching { catalog("series", search = q) }.getOrDefault(emptyList())
        // Interleave so the best match of each kind shows near the top.
        val out = ArrayList<Title>()
        for (i in 0 until maxOf(films.size, series.size)) { films.getOrNull(i)?.let(out::add); series.getOrNull(i)?.let(out::add) }
        // Then the closest names first: "Breaking Bad" before "El Camino: A Breaking Bad Movie".
        val qn = norm(q)
        return out.withIndex().sortedWith(compareBy({ (_, t) ->
            val n = norm(t.name)
            when { n == qn -> 0; n.startsWith(qn) -> 1; n.contains(qn) -> 2; else -> 3 }
        }, { it.index })).map { it.value }
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9 ]"), "").replace(Regex("\\s+"), " ").trim()

    suspend fun detail(type: String, id: String): TitleDetail {
        metaCache[id]?.let { return it }
        if (offline()) return saved(id) ?: throw java.io.IOException("You're offline, and this one's details aren't on your phone.")
        return try {
            withContext(Dispatchers.IO) { val m = JSONObject(httpGet(http, "$base/meta/$type/$id.json")).getJSONObject("meta"); parseDetail(m, type).also { save(id, type, m) } }.also { metaCache[id] = it }
        } catch (e: java.io.IOException) { saved(id) ?: throw e }
    }

    /** The details as they were last seen. */
    suspend fun saved(id: String): TitleDetail? = metaCache[id] ?: withContext(Dispatchers.IO) { try { JSONObject(java.io.File(store ?: return@withContext null, "$id.json").readText()).let { parseDetail(it.getJSONObject("meta"), it.getString("type")) } } catch (_: Exception) { null } }

    private fun save(id: String, type: String, m: JSONObject) { val dir = store ?: return
        try {
            dir.mkdirs(); val t = java.io.File(dir, "$id.new"); t.writeText(JSONObject().put("type", type).put("meta", m).toString()); t.renameTo(java.io.File(dir, "$id.json"))
            val all = dir.listFiles().orEmpty(); if (all.size > 250) { val keep = always(); all.sortedBy { it.lastModified() }.filter { it.nameWithoutExtension !in keep }.take(all.size - 200).forEach { it.delete() } }
        } catch (_: java.io.IOException) {} }

    companion object {
        val genres = listOf("Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy", "History",
            "Horror", "Mystery", "Romance", "Sci-Fi", "Thriller", "War", "Western")

        fun parseMetas(arr: JSONArray?, type: String): List<Title> = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.str("imdb_id") ?: o.str("id") ?: return@mapNotNull null
            if (!id.startsWith("tt")) return@mapNotNull null
            Title(id, o.str("type") ?: type, o.str("name") ?: return@mapNotNull null, o.str("poster"), o.str("background"), o.str("logo"),
                o.str("releaseInfo") ?: o.str("year"), o.str("imdbRating"), o.optJSONArray("genre").strings().ifEmpty { o.optJSONArray("genres").strings() }, o.str("description"),
                o.optJSONArray("cast").strings().take(6), o.optJSONArray("director").strings().take(3), o.optDouble("popularity", 0.0).takeIf { !it.isNaN() } ?: 0.0)
        }

        fun parseDetail(m: JSONObject, type: String): TitleDetail {
            val t = parseMetas(JSONArray().put(m), type).firstOrNull() ?: throw java.io.IOException("No details for this title")
            val eps = m.optJSONArray("videos")?.let { a ->
                (0 until a.length()).mapNotNull { i ->
                    val v = a.optJSONObject(i) ?: return@mapNotNull null
                    val s = v.optInt("season", -1); val e = v.optInt("episode", v.optInt("number", -1))
                    if (s < 0 || e < 0) return@mapNotNull null
                    Episode(s, e, v.str("name") ?: v.str("title") ?: "Episode $e", v.str("overview") ?: v.str("description"), v.str("thumbnail"),
                        v.str("released")?.let { parseDate(it) } ?: 0L)
                }
            }.orEmpty().sortedWith(compareBy({ it.season }, { it.episode }))
            return TitleDetail(
                t, m.str("runtime")?.let { Regex("(\\d+)").find(it)?.value?.toIntOrNull() },
                m.optJSONArray("cast").strings(), m.optJSONArray("director").strings(), eps,
                m.optJSONArray("trailerStreams")?.optJSONObject(0)?.str("ytId") ?: m.optJSONArray("trailers")?.optJSONObject(0)?.str("source"),
                m.optInt("moviedb_id", 0).takeIf { it > 0 }, m.optInt("tvdb_id", 0).takeIf { it > 0 },
            )
        }

        private fun parseDate(s: String): Long = try { java.time.Instant.parse(s).toEpochMilli() } catch (_: Exception) { 0L }
    }
}

/**
 * Search-as-you-type from IMDb's public suggestion service: fast, forgiving of half-typed words and typos, and
 * ordered by popularity. Only films and series are kept (no people or games).
 */
class Suggest(private val http: OkHttpClient = TorBox.defaultClient, private val base: String = "https://v3.sg.media-imdb.com/suggestion/x") {
    suspend fun titles(q: String): List<Title> = withContext(Dispatchers.IO) {
        val query = q.trim().lowercase()
        if (query.isEmpty()) return@withContext emptyList()
        parse(JSONObject(httpGet(http, "$base/${enc(query)}.json")))
    }

    companion object {
        fun parse(j: JSONObject): List<Title> {
            val arr = j.optJSONArray("d") ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.str("id")?.takeIf { it.startsWith("tt") } ?: return@mapNotNull null
                val type = when (o.str("qid")) { "movie", "tvMovie" -> "movie"; "tvSeries", "tvMiniSeries" -> "series"; else -> return@mapNotNull null }
                // Smaller poster for lists: IMDb image URLs take a size before the extension.
                val img = o.optJSONObject("i")?.str("imageUrl")?.replace("._V1_.jpg", "._V1_QL75_UX300_.jpg")
                Title(id, type, o.str("l") ?: return@mapNotNull null, poster = img, year = o.optInt("y", 0).takeIf { it > 0 }?.toString(),
                    cast = o.str("s")?.split(", ")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList())
            }
        }
    }
}

/**
 * A Stremio addon the user added (Torrentio, Comet, MediaFusion, AIOStreams… configured with their own debrid key).
 * Only the stream part is used: it adds more sources to the list.
 */
class StremioAddon(val manifestUrl: String, private val http: OkHttpClient = TorBox.defaultClient) {
    val base: String = manifestUrl.removeSuffix("/").removeSuffix("/manifest.json").replace(Regex("^stremio://"), "https://")
    var name: String = base.substringAfter("://").substringBefore('/'); private set

    suspend fun load(): StremioAddon = withContext(Dispatchers.IO) {
        val j = JSONObject(httpGet(http, "$base/manifest.json"))
        name = j.str("name") ?: name
        this@StremioAddon
    }

    suspend fun streams(type: String, imdb: String, season: Int?, episode: Int?): List<Source> = withContext(Dispatchers.IO) {
        val id = if (season != null && episode != null) "$imdb:$season:$episode" else imdb
        val arr = JSONObject(httpGet(http, "$base/stream/$type/$id.json")).optJSONArray("streams") ?: return@withContext emptyList()
        parseStreams(arr, name)
    }

    companion object {
        fun parseStreams(arr: JSONArray, addon: String): List<Source> = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val hints = o.optJSONObject("behaviorHints")
            val text = listOfNotNull(o.str("title"), o.str("description")).joinToString("\n")
            val lines = text.lines()
            // Addons decorate lines with emoji ("📂 Film.2024.2160p…"): strip those so the release name reads cleanly.
            fun clean(l: String) = l.replace(Regex("^[^\\p{L}\\p{N}\\[(]+"), "").trim()
            val file = hints?.str("filename") ?: lines.map(::clean).firstOrNull { Release.parse(it).let { r -> r.height > 0 || r.codec != null } }
                ?: lines.map(::clean).firstOrNull { it.isNotBlank() } ?: o.str("name") ?: return@mapNotNull null
            val size = hints?.optLong("videoSize", 0)?.takeIf { it > 0 } ?: sizeFrom(text)
            val seeds = Regex("👤\\s*(\\d+)").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: -1
            val name = o.str("name").orEmpty()
            val releaseName = fullName(file, lines.map(::clean), name)
            val cachedMark = when {
                Regex("\\[[A-Z]{2,3} download\\]|⏳|⬇|uncached|not cached", RegexOption.IGNORE_CASE).containsMatchIn(name + text) -> false
                Regex("\\[[A-Z]{2,3}\\+\\]|⚡|instant|\\bcached", RegexOption.IGNORE_CASE).containsMatchIn(name + text) -> true
                else -> null
            }
            val spoken = spokenIn(text)
            val url = o.str("url")
            val hash = o.str("infoHash")
            val headers = hints?.optJSONObject("proxyHeaders")?.optJSONObject("request")?.let { h -> h.keys().asSequence().associateWith { h.optString(it) } } ?: emptyMap()
            when {
                url != null && url.startsWith("http") -> Source(releaseName, sizeBytes = size, seeders = seeds, cached = cachedMark, kind = Source.Kind.DIRECT, url = url,
                    origin = addon, headers = headers, spoken = spoken)
                hash != null -> Source(releaseName, sizeBytes = size, seeders = seeds, kind = Source.Kind.TORRENT, hash = hash, fileIdx = o.optInt("fileIdx", -1).takeIf { it >= 0 }, origin = addon, spoken = spoken)
                else -> null
            }
        }

        /**
         * The file's name, with what it leaves out. Episodes in a season pack are often just "Show S01E01.mkv", and only the
         * pack's own name, or the addon's heading ("Torrentio 4k HDR"), says it's in 4K.
         */
        fun fullName(file: String, lines: List<String>, heading: String): String {
            if (Release.parse(file).height > 0) return file
            lines.firstOrNull { it != file && Release.parse(it).height > 0 }?.let { return "$it / $file" }
            val said = Regex("(?i)(?<![a-z0-9])(4k|2160p|1080p|720p|576p|480p|dolby ?vision|dovi|dv|hdr10\\+|hdr10|hdr)(?![a-z0-9])").findAll(heading).map { it.value }.distinctBy { it.lowercase() }.toList()
            return if (said.any { it[0].isDigit() }) "$file [${said.joinToString(" ")}]" else file
        }

        private val flags = mapOf("GB" to "en", "US" to "en", "AU" to "en", "IT" to "it", "FR" to "fr", "DE" to "de", "ES" to "es", "MX" to "es", "AR" to "es", "PT" to "pt", "BR" to "pt", "RU" to "ru", "UA" to "uk", "IN" to "hi", "JP" to "ja", "KR" to "ko", "CN" to "zh", "TW" to "zh", "HK" to "zh",
            "PL" to "pl", "NL" to "nl", "TR" to "tr", "SA" to "ar", "CZ" to "cs", "HU" to "hu", "SE" to "sv", "DK" to "da", "NO" to "no", "FI" to "fi", "TH" to "th", "GR" to "el", "RO" to "ro", "IL" to "he", "VN" to "vi", "ID" to "id")

        /** The languages an addon lists next to a file: as flags (Torrentio, Comet) or by name after a globe (MediaFusion). */
        fun spokenIn(text: String): Set<String> {
            val out = LinkedHashSet<String>()
            for (l in text.lines()) {
                // A line about subtitles says nothing about the sound.
                if (Regex("(?i)\\bsub(s|titles?)?\\b|💬|📝").containsMatchIn(l)) continue
                Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}").findAll(l).forEach { m -> val c = m.value.codePoints().toArray().map { 'A' + (it - 0x1F1E6) }.joinToString(""); flags[c]?.let { out += it } }
                if (Regex("🌐|🗣|🔊|🎙").containsMatchIn(l)) l.split(Regex("[+/,|·•&]|🌐|🗣️?|🔊|🎙️?")).forEach { w -> com.zapline.iptv.media.Languages3.named(w)?.let { out += it } }
                if (Regex("(?i)\\b(multi|dual)[ -]?audio\\b|🌐.*\\bmulti\\b").containsMatchIn(l)) out += MULTI
            }
            return out
        }

        fun sizeFrom(text: String): Long {
            val m = Regex("([0-9]+(?:[.,][0-9]+)?)\\s*(GB|MB|GiB|MiB|TB)", RegexOption.IGNORE_CASE).find(text) ?: return 0
            val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return 0
            return (n * when (m.groupValues[2].uppercase()) { "TB" -> 1L shl 40; "GB", "GIB" -> 1L shl 30; else -> 1L shl 20 }).toLong()
        }
    }
}

/** Intro, recap, credits and "previously on" times for skipping. */
data class Segments(val intro: List<LongRange> = emptyList(), val recap: List<LongRange> = emptyList(), val credits: List<LongRange> = emptyList(), val preview: List<LongRange> = emptyList()) {
    val isEmpty get() = intro.isEmpty() && recap.isEmpty() && credits.isEmpty() && preview.isEmpty()

    /** The segment playing at [posMs] (end = -1 means "until the end"), with its label. */
    fun at(posMs: Long, durMs: Long): Pair<String, LongRange>? {
        fun fix(r: LongRange) = if (r.last < 0) r.first..durMs.coerceAtLeast(r.first + 1) else r
        listOf("Skip intro" to intro, "Skip recap" to recap, "Skip preview" to preview, "Skip credits" to credits).forEach { (label, list) ->
            list.map(::fix).firstOrNull { posMs in it && it.last - posMs > 1500 }?.let { return label to it }
        }
        return null
    }

    /** When the credits start (for "next episode" timing), or null. */
    fun creditsStart(): Long? = credits.firstOrNull()?.first

    companion object {
        /** Discs and streaming rips often name their chapters "Opening", "Recap", "End Credits": use those. */
        fun fromChapters(ch: List<com.zapline.iptv.media.Chapter>, durMs: Long): Segments {
            fun pick(re: String, ok: (Long, Long) -> Boolean) = ch.filter { Regex("(?i)^\\W*(?:$re)\\W*$").matches(it.title.trim()) }
                .map { it.startMs..(if (it.endMs > it.startMs) it.endMs else durMs) }.filter { ok(it.first, it.last - it.first) }
            return Segments(
                intro = pick("op|opening|intro|introduction|opening (?:credits|titles|theme|song)|main titles?|title (?:sequence|card)|credits opening") { s, len -> s < durMs / 2 && len in 8_000..240_000 },
                recap = pick("recap|previously(?: on.*)?") { s, len -> s < durMs / 3 && len in 5_000..300_000 },
                credits = pick("ed|ending|outro|(?:end|closing|ending|final)(?: credits| titles| theme| song)?|credits") { s, len -> s > durMs / 2 && len > 10_000 },
                preview = pick("(?:next (?:episode|time).*|preview)") { s, _ -> s > durMs / 2 },
            )
        }
    }
}

/** TheIntroDB first (the bigger database), IntroDB as a fallback. Both are free and need no key to read. */
class SkipTimes(private val http: OkHttpClient = TorBox.defaultClient) {
    private val cache = ConcurrentHashMap<String, Segments>()

    suspend fun get(imdb: String, season: Int?, episode: Int?, tmdb: Int? = null, tvdb: Int? = null): Segments = withContext(Dispatchers.IO) {
        val k = "$imdb:$season:$episode"
        cache[k]?.let { return@withContext it }
        val q = buildString {
            append(when { tvdb != null -> "tvdb_id=$tvdb"; tmdb != null -> "tmdb_id=$tmdb"; else -> "imdb_id=$imdb" })
            if (season != null) append("&season=$season")
            if (episode != null) append("&episode=$episode")
        }
        var seg = runCatching { parseTheIntroDb(JSONObject(httpGet(http, "https://api.theintrodb.org/v4/media?$q"))) }.getOrDefault(Segments())
        if (seg.intro.isEmpty() && season != null) {
            val extra = runCatching { parseIntroDb(JSONObject(httpGet(http, "https://api.introdb.app/segments?imdb_id=$imdb&season=$season&episode=$episode"))) }.getOrNull()
            if (extra != null) seg = Segments(extra.intro, seg.recap.ifEmpty { extra.recap }, seg.credits.ifEmpty { extra.credits }, seg.preview)
        }
        cache[k] = seg
        seg
    }

    companion object {
        private fun ranges(a: JSONArray?): List<LongRange> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val s = if (o.isNull("start_ms")) 0L else o.optLong("start_ms", 0)
            val e = if (o.isNull("end_ms")) -1L else o.optLong("end_ms", -1)
            if (e >= 0 && e <= s) null else s..e
        }

        fun parseTheIntroDb(j: JSONObject) = Segments(ranges(j.optJSONArray("intro")), ranges(j.optJSONArray("recap")), ranges(j.optJSONArray("credits")), ranges(j.optJSONArray("preview")))

        fun parseIntroDb(j: JSONObject): Segments {
            fun one(k: String): List<LongRange> {
                val o = j.optJSONObject(k) ?: return emptyList()
                val s = o.optLong("start_ms", -1); val e = o.optLong("end_ms", -1)
                return if (s >= 0 && e > s) listOf(s..e) else emptyList()
            }
            return Segments(one("intro"), one("recap"), one("outro"))
        }
    }
}

data class Subtitle(val url: String, val lang: String, val label: String, val release: String = "")

/** Subtitles from Stremio's public OpenSubtitles addon. */
class Subtitles(private val http: OkHttpClient = TorBox.defaultClient, private val base: String = "https://opensubtitles-v3.strem.io") {
    /** [release]: the file being played; subtitles made for the same release come first, because they're the ones in time with it. */
    suspend fun find(type: String, imdb: String, season: Int?, episode: Int?, langs: Set<String> = setOf("eng"), release: String? = null): List<Subtitle> = withContext(Dispatchers.IO) {
        val id = if (season != null && episode != null) "$imdb:$season:$episode" else imdb
        val arr = JSONObject(httpGet(http, "$base/subtitles/$type/$id.json")).optJSONArray("subtitles") ?: return@withContext emptyList()
        val all = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val url = o.str("url") ?: return@mapNotNull null
            val lang = o.str("lang") ?: "und"
            Subtitle(url, lang, langName(lang), o.str("subtitleFileName") ?: o.str("movieReleaseName") ?: "")
        }
        val playing = release?.let { Release.parse(it) }
        val wanted = all.filter { it.lang in langs }.let { l -> if (playing == null) l else l.sortedByDescending { match(playing, release, it.release) } }
        // A few of each wanted language is plenty; the first ones are the most downloaded.
        wanted.groupBy { it.lang }.flatMap { (_, l) -> l.take(4).mapIndexed { i, s -> if (i == 0) s else s.copy(label = "${s.label} ${i + 1}") } }
    }

    suspend fun load(s: Subtitle): SubtitleText = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(s.url).header("User-Agent", "ZaplineStream/1.0").build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("Those subtitles didn't download (HTTP ${r.code}).")
            SubtitleText.parse(SubtitleText.decode(r.body!!.bytes()))
        }
    }

    companion object {
        /** How likely subtitles for release [sub] are to be in time with the file [name]: same group, then same kind of source. */
        fun match(playing: Release, name: String, sub: String): Int {
            if (sub.isBlank()) return 0
            val r = Release.parse(sub)
            var n = 0
            if (playing.group != null && (r.group.equals(playing.group, true) || sub.contains(playing.group!!, true))) n += 6
            if (playing.source.rank > 0 && r.source == playing.source) n += 4
            else if (playing.source.label.contains("WEB", true) && r.source.label.contains("WEB", true)) n += 3
            else if ((playing.source.label.contains("Remux", true) || playing.source.label.contains("Blu", true)) && (r.source.label.contains("Remux", true) || r.source.label.contains("Blu", true))) n += 4
            if (Regex("(?i)extended|director|uncut|unrated").containsMatchIn(name) != Regex("(?i)extended|director|uncut|unrated").containsMatchIn(sub)) n -= 5
            return n
        }

        fun langName(code: String) = when (code) {
            "eng", "en" -> "English"; "spa" -> "Spanish"; "fre", "fra" -> "French"; "ger", "deu" -> "German"; "ita" -> "Italian"; "por", "pob" -> "Portuguese"
            "dut", "nld" -> "Dutch"; "pol" -> "Polish"; "ara" -> "Arabic"; "tur" -> "Turkish"; "jpn" -> "Japanese"; "kor" -> "Korean"; "chi", "zho" -> "Chinese"
            else -> code
        }
    }
}
