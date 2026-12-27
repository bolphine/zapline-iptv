package com.zapline.iptv.stream

/** Which seasons a release's name says it holds. */
object SeasonRange {
    private fun plain(s: String) = s.replace(Regex("[._\\[\\](){}]"), " ").replace(Regex("\\s+"), " ")
    private const val TO = " ?(?:-|–|~|to|thru|through) ?"

    /** "S01E01-S06E21": from an episode of one season to an episode of another. */
    fun acrossSeasons(name: String): IntRange? = Regex("(?i)\\bs(\\d{1,2}) ?e\\d{1,3}${TO}s(\\d{1,2}) ?e\\d{1,3}\\b").find(plain(name))
        ?.let { it.groupValues[1].toInt()..it.groupValues[2].toInt() }?.takeIf { it.first < it.last }

    /** The seasons named: "S01-S06", "Seasons 1 to 6", "S01 S02 S03", "Season 1, 2 & 3", "S03". Empty when it names none. */
    fun of(name: String): Set<Int> {
        acrossSeasons(name)?.let { return it.toSet() }
        val t = plain(name)
        for (re in listOf("\\bs(\\d{1,2})${TO}s?(\\d{1,2})\\b(?! ?e\\d)", "\\b(?:seasons?|series) ?(\\d{1,2})$TO(?:seasons? ?|series ?|s)?(\\d{1,2})\\b"))
            Regex("(?i)$re").find(t)?.let { m -> val r = m.groupValues[1].toInt()..m.groupValues[2].toInt(); if (r.first < r.last) return r.toSet() }
        Regex("(?i)\\b(?:seasons?|series) ?(\\d{1,2}(?: ?(?:,|\\+|&|and| ) ?\\d{1,2}\\b)+)").find(t)?.let { m ->
            val l = Regex("\\d{1,2}").findAll(m.groupValues[1]).map { it.value.toInt() }.toList(); if (l.zipWithNext().all { (a, b) -> b == a + 1 }) return l.toSet() }
        return Regex("(?i)(?:\\bs|\\b(?:season|series|staffel|saison|stagione|temporada) ?)(\\d{1,2})\\b").findAll(t).map { it.groupValues[1].toInt() }.toSet()
    }

    /** Whether it can hold [season]: named, or a complete series that names none. Null when it doesn't say. */
    fun holds(name: String, season: Int): Boolean? = of(name).let { s -> when { s.isNotEmpty() -> season in s; Regex("(?i)\\bcomplete\\b|\\ball seasons\\b|\\bbox ?set\\b").containsMatchIn(plain(name)) -> true; else -> null } }
}

/**
 * Picks the file to play inside a download. A box set can hold a whole show under any naming ("Season 3/04 - Name.mkv",
 * "Show - 304.mkv"), so the number is read from the file and the season from the file or the folders around it. When it
 * can't be told, that's what it says: a wrong episode is worse than none.
 */
object FilePicker {
    data class File(val id: Int, val name: String, val size: Long)

    private val videoExt = Regex("(?i)\\.(mkv|mp4|m4v|avi|mov|ts|m2ts|webm|wmv|mpg|mpeg)$")
    private val extraName = Regex("(?i)\\b(sample|trailer|featurette|extras?)\\b")
    private val extraFolder = Regex("(?i)\\b(samples?|trailers?|featurettes?|extras?|bonus|specials? features?|behind the scenes|deleted scenes|interviews?|making of)\\b")

    fun isVideo(name: String) = videoExt.containsMatchIn(name) && !extraName.containsMatchIn(name.substringAfterLast('/'))

    /** The videos that are the film or the episodes themselves, without samples, trailers and extras. */
    fun videos(files: List<File>): List<File> = files.filter { f -> isVideo(f.name) && (explicit(base(f)) != null || f.name.split('/').dropLast(1).drop(1).none { extraFolder.containsMatchIn(it) }) }
        .ifEmpty { files.filter { videoExt.containsMatchIn(it.name) } }

    /** [absolute]: the episode counted from the start of the show, for sets numbered straight through. */
    fun choose(files: List<File>, season: Int?, episode: Int?, fileIdx: Int? = null, absolute: Int? = null): File? {
        val videos = videos(files)
        if (videos.isEmpty()) return null
        if (episode == null) {
            fileIdx?.let { i -> files.firstOrNull { it.id == i && isVideo(it.name) }?.let { return it } }
            return videos.maxByOrNull { it.size }
        }
        byName(videos, season, episode, absolute)?.let { return it }
        fileIdx?.let { i -> files.firstOrNull { it.id == i }?.let { return it } }
        // One video: that's the one, unless it says it's another episode.
        return videos.singleOrNull()?.takeIf { explicit(base(it)) == null }
    }

    private fun byName(videos: List<File>, season: Int?, episode: Int, absolute: Int?): File? {
        val said = videos.associateWith { explicit(base(it)) }
        said.filter { (_, n) -> n != null && (season == null || n.season == null || n.season == season) && episode in n.episodes }.keys.maxByOrNull { it.size }?.let { return it }
        // The rest carry a bare number; what it means depends on the files next to them.
        val loose = videos.filter { said[it] == null }.groupBy { it.name.substringBeforeLast('/', "") }
        val sure = ArrayList<File>(); val maybe = ArrayList<File>()
        for ((folder, l) in loose) {
            val folderSeason = folder.split('/').asReversed().firstNotNullOfOrNull { SeasonRange.of(it).singleOrNull() }
            val numbers = numbers(l)
            val top = numbers.values.filterNotNull().maxOrNull() ?: continue
            for (f in l) {
                val n = numbers[f] ?: continue
                val s = SeasonRange.of(base(f)).singleOrNull() ?: folderSeason
                val split = if (n in 101..9999 && n % 100 in 1..99) n / 100 to n % 100 else null      // 304: season 3, episode 4
                when {
                    s != null && split?.first == s -> if ((season == null || s == season) && split.second == episode) sure += f
                    s != null -> if ((season == null || s == season) && n == episode) sure += f
                    split != null && split.first == season && split.second == episode && absolute != n -> maybe += f
                    absolute != null && season != null && season > 1 && top >= absolute -> if (n == absolute) maybe += f
                    n == episode -> maybe += f
                }
            }
        }
        // Several files claiming the same number means the number is something else ("24 - 01", "24 - 02").
        fun only(l: List<File>) = l.takeIf { it.isNotEmpty() && it.size <= 2 && it.map { f -> f.name.substringBeforeLast('/', "") }.distinct().size == 1 }?.maxByOrNull { it.size }
        return only(sure) ?: if (sure.isEmpty()) only(maybe) else null
    }

    private fun base(f: File) = f.name.substringAfterLast('/').replace(videoExt, "")

    private val episodeCode = Regex("(?i)(?<![a-z0-9])s(\\d{1,2})[ ._-]{0,3}e(?:p[ ._]?)?(\\d{1,3})(?!\\d)(?:[ ._]?-?[ ._]?e(\\d{1,3})(?!\\d)|-(\\d{1,3})(?![\\dpi]))?")
    private val byCross = Regex("(?<![A-Za-z0-9])(\\d{1,2})x(\\d{2,3})(?!\\d)")
    private val inWords = Regex("(?i)\\b(?:season|series)[ ._-]*(\\d{1,2})[ ._,-]*(?:episode|ep)[ ._-]*(\\d{1,3})(?!\\d)")
    private data class Num(val season: Int?, val episodes: IntRange)

    /** "S03E04", "S03E04-E05", "3x04", "Season 3 Episode 4". */
    private fun explicit(base: String): Num? {
        episodeCode.find(base)?.let { m ->
            val a = m.groupValues[2].toInt(); val b = m.groupValues[3].ifEmpty { m.groupValues[4] }.toIntOrNull()?.takeIf { it in a..a + 5 } ?: a
            return Num(m.groupValues[1].toInt(), a..b)
        }
        val m = byCross.find(base) ?: inWords.find(base) ?: return null
        return Num(m.groupValues[1].toInt(), m.groupValues[2].toInt().let { it..it })
    }

    /** Numbers in a name that are never the episode: sizes, years, codecs, sound, checksums, the season itself. */
    private val noise = Regex("(?i)\\b\\d{3,4}[pi]\\b|\\b4k\\b|\\b(?:19|20)\\d\\d\\b|\\b[xh][ .]?26[456]\\b|\\b\\d{1,2}[ -]?bits?\\b|(?:\\b(?:ddp?a?|dd\\+|e?-?ac-?3|aac|dts|truehd|flac|opus|lpcm|pcm|ma|hd|atmos)[ ._-]?)?(?<!\\d)[257][ .][01](?!\\d)|\\bhdr10\\+?|\\[[0-9a-f]{8}]|\\bac-?3\\b|\\bmp[34]\\b|\\bs\\d{1,2}\\b|\\b(?:season|series)[ ._-]*\\d{1,2}\\b|\\b\\d+ ?(?:fps|hz|kbps|mb|gb)\\b")

    private val numberWord = Regex("(?i)(?<![a-z])(?:episode|ep|e|part|pt|chapter)[ ._-]*0*(\\d{1,4})(?!\\d)")
    private val bareNumber = Regex("(?<![\\dA-Za-z])0*(\\d{1,4})(?![\\dA-Za-z])")
    /** The episode number of each file in one folder: the first number after whatever the names all start with. */
    private fun numbers(l: List<File>): Map<File, Int?> {
        val clean = l.associateWith { noise.replace(base(it).replace('_', ' '), " ").replace('.', ' ') }
        var p = clean.values.reduce { a, b -> a.commonPrefixWith(b, ignoreCase = true) }.length
        if (l.size == 1) p = 0
        // Not half way into a number: "Show 01" and "Show 02" both start with "Show 0".
        val any = clean.values.first(); while (p > 0 && any[p - 1].isDigit()) p--
        return clean.mapValues { (_, name) ->
            val word = numberWord.find(name)
            (word ?: bareNumber.find(name, minOf(p, name.length)))?.groupValues?.get(1)?.toIntOrNull()
        }
    }

    /** File order as a person reads it: "Episode 2" before "Episode 10". */
    val natural: Comparator<File> = Comparator { a, b ->
        val x = Regex("\\d+|\\D+").findAll(a.name.lowercase()).map { it.value }.toList(); val y = Regex("\\d+|\\D+").findAll(b.name.lowercase()).map { it.value }.toList()
        x.zip(y).firstNotNullOfOrNull { (p, q) -> (if (p[0].isDigit() && q[0].isDigit()) p.toBigInteger().compareTo(q.toBigInteger()) else p.compareTo(q)).takeIf { it != 0 } } ?: x.size.compareTo(y.size)
    }
}
