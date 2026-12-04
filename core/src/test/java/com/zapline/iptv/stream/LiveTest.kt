package com.zapline.iptv.stream

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Test

/** Against the real public services; run with ZAPLINE_LIVE=1. */
class LiveTest {
    @Test fun publicServices() = runBlocking {
        assumeTrue(System.getenv("ZAPLINE_LIVE") == "1")
        val c = Cinemeta()
        val top = c.catalog("series"); println("top series: ${top.take(3).map { it.name }}")
        assertTrue(top.size > 10)
        val d = c.detail("series", "tt0903747"); println("BB eps ${d.episodes.size}, seasons ${d.seasons}, runtime ${d.runtimeMin}, tmdb ${d.tmdbId} tvdb ${d.tvdbId}")
        assertTrue(d.episodes.size > 50)
        val seg = SkipTimes().get("tt0903747", 1, 2, d.tmdbId, d.tvdbId); println("skips $seg")
        assertTrue(seg.intro.isNotEmpty())
        val subs = Subtitles().find("series", "tt0903747", 1, 2); println("subs ${subs.take(3)}")
        assertTrue(subs.isNotEmpty())
        println("search: ${c.search("dune").take(4).map { "${it.name} ${it.type}" }}")
    }
}
