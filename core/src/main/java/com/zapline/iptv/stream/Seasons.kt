package com.zapline.iptv.stream

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One thing in a seasonal list: a film, a series, or a single episode of one. */
data class Pick(val title: Title, val season: Int? = null, val episode: Int? = null, val episodeName: String? = null) {
    val key get() = title.id + (if (season != null) ":$season:$episode" else "")
}

data class SeasonGroup(val name: String, val picks: List<Pick>)

/** A time of year with films to go with it. */
data class Season(val id: String, val name: String, val groups: List<SeasonGroup>) {
    val picks: List<Pick> get() = groups.flatMap { it.picks }.distinctBy { it.key }
    /** What this year's new films for it are called: a word to search for, or a genre. */
    val words: List<String> get() = if (id == "christmas") listOf("christmas", "santa") else emptyList()
    val genre: String? get() = when (id) { "halloween" -> "Horror"; "valentines" -> "Romance"; else -> null }
    val freshName: String get() = when (id) { "halloween" -> "New horror"; "valentines" -> "New romances"; else -> "New this $name" }

    /** The best known ones, in a different order every day, so it isn't always the same three on screen. */
    fun today(date: LocalDate, n: Int = 30): List<Pick> = groups.firstOrNull()?.picks.orEmpty().shuffled(kotlin.random.Random(date.toEpochDay())).take(n)

    /** A line to go with the day. */
    fun line(d: LocalDate): String = when (id) {
        "christmas" -> { val day = LocalDate.of(d.year, 12, 25); val n = ChronoUnit.DAYS.between(d, day)
            when { n == 0L -> "Merry Christmas!"; n == 1L -> "It's Christmas Eve"; n in 2..60 -> "$n sleeps to go"; n == -1L -> "Boxing Day"; n in -6..-2 -> "That bit in between"; else -> "Any time of year" } }
        "newyear" -> if (d.monthValue == 1 && d.dayOfMonth == 1) "Happy New Year!" else if (d.monthValue == 12 && d.dayOfMonth == 31) "New Year's Eve" else "Out with the old"
        "valentines" -> if (d.monthValue == 2 && d.dayOfMonth == 14) "Happy Valentine's Day" else "Two on a sofa"
        "easter" -> { val e = Seasons.easter(d.year); when (ChronoUnit.DAYS.between(d, e)) { 0L -> "Happy Easter!"; 2L -> "Good Friday"; -1L -> "Easter Monday"; else -> "Four days off and a lot of chocolate" } }
        "summer" -> "Long evenings, big films"
        "halloween" -> { val n = ChronoUnit.DAYS.between(d, LocalDate.of(d.year, 10, 31)); when { n == 0L -> "Happy Halloween"; n == 1L -> "One night to go"; n in 2..30 -> "$n nights to go"; else -> "Lights off" } }
        else -> ""
    }

    /** Name and line in one, for a row's heading. */
    fun heading(d: LocalDate): String = line(d).let { if (name in it) it else "$name · $it" }

    fun on(d: LocalDate): Boolean { fun md(m: Int, day: Int) = LocalDate.of(d.year, m, day)
        return when (id) {
            "christmas" -> d >= md(11, 20) && d <= md(12, 30)
            "newyear" -> d >= md(12, 29) || d <= md(1, 3)
            "valentines" -> d >= md(2, 6) && d <= md(2, 15)
            "easter" -> Seasons.easter(d.year).let { d >= it.minusDays(9) && d <= it.plusDays(1) }
            "summer" -> d >= md(6, 21) && d <= md(8, 31)
            "halloween" -> d >= md(10, 1) && d <= md(11, 1)
            else -> false
        } }
}

object Seasons {
    private val names = mapOf("christmas" to "Christmas", "newyear" to "New Year", "valentines" to "Valentine's", "easter" to "Easter", "summer" to "Summer", "halloween" to "Halloween")

    /** Those going on at [d], the newest first. */
    fun current(all: List<Season>, d: LocalDate): List<Season> = all.filter { it.on(d) }.sortedBy { if (it.id == "newyear") 0 else 1 }

    /** Easter Sunday (the usual sum, good for any year in the calendar we use). */
    fun easter(y: Int): LocalDate {
        val a = y % 19; val b = y / 100; val c = y % 100; val d = b / 4; val e = b % 4; val g = (8 * b + 13) / 25; val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4; val k = c % 4; val l = (32 + 2 * e + 2 * i - h - k) % 7; val m = (a + 11 * h + 22 * l) / 451; val n = h + l - 7 * m + 114
        return LocalDate.of(y, n / 31, n % 31 + 1).also { check(it.dayOfWeek == DayOfWeek.SUNDAY) }
    }

    /** Reads the lists: "# season", "## group", then a line for each title. */
    fun parse(text: String): List<Season> {
        val out = ArrayList<Season>(); var id = ""; var groups = ArrayList<SeasonGroup>(); var name = ""; var picks = ArrayList<Pick>()
        fun endGroup() { if (picks.isNotEmpty()) groups.add(SeasonGroup(name, picks)); picks = ArrayList() }
        fun endSeason() { endGroup(); if (groups.isNotEmpty()) out += Season(id, names[id] ?: id, groups); groups = ArrayList() }
        for (l in text.lineSequence()) when {
            l.isBlank() || l.startsWith(";") -> {}
            l.startsWith("## ") -> { endGroup(); name = l.drop(3).trim() }
            l.startsWith("# ") -> { endSeason(); id = l.drop(2).trim() }
            else -> { val f = l.split('|'); if (f.size >= 6) { val i = f[0]; val art = "https://images.metahub.space"
                picks += Pick(Title(i, if (f[1] == "s") "series" else "movie", f[2], "$art/poster/small/$i/img", "$art/background/medium/$i/img", "$art/logo/medium/$i/img", f[3], f[4].ifEmpty { null }, f[5].split(',').filter { it.isNotEmpty() }),
                    f.getOrNull(6)?.toIntOrNull(), f.getOrNull(7)?.toIntOrNull(), f.getOrNull(8)) } }
        }
        endSeason(); return out
    }

    /** This year's and last year's films for [s], from the public catalogue and IMDb's suggestions (those the catalogue [knows], or their pages wouldn't open). */
    suspend fun fresh(s: Season, year: Int, catalog: suspend (genre: String?, search: String?) -> List<Title>, suggest: suspend (String) -> List<Title>, knows: suspend (Title) -> Boolean): List<Title> = coroutineScope {
        val l = ArrayList<Title>(); val more = ArrayList<Title>()
        for (w in s.words) { runCatching { catalog(null, w) }.getOrNull()?.let(l::addAll); runCatching { suggest("$w $year") }.getOrNull()?.let(more::addAll) }
        s.genre?.let { g -> runCatching { catalog(g, null) }.getOrNull()?.let(l::addAll) }
        val have = s.picks.map { it.title.id }.toSet()
        fun List<Title>.fit() = filter { !it.isSeries && it.poster != null && (it.yearNumber ?: 0) in (year - 1)..year && it.id !in have }.distinctBy { it.id }
        val sure = l.fit(); val extra = more.fit().filter { m -> sure.none { it.id == m.id } }.map { t -> async { t.takeIf { runCatching { knows(t) }.getOrDefault(false) } } }.awaitAll().filterNotNull()
        (sure + extra).sortedByDescending { it.yearNumber }.take(30)
    }
}
