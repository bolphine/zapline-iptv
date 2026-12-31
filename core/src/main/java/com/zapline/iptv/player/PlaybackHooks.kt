package com.zapline.iptv.player

import com.zapline.iptv.model.Channel

/**
 * Lets another kind of library (debrid, in Zapline Stream) plug into the shared player: versions whose links
 * have to be fetched first, extra subtitles, skip times, and where watching got to.
 */
object PlaybackHooks {
    data class Subtitle(val url: String, val lang: String, val label: String, val note: String = "")

    data class Mark(val title: String, val startMs: Long, val endMs: Long)

    /** Tracks chosen for a show, so every episode opens the same way. */
    data class Tracks(val audioLang: String? = null, val audioLabel: String? = null, val subtitles: Boolean? = null, val subLang: String? = null)

    /** About the item playing and what's around it, for the page under the picture. */
    data class About(val title: String, val line: String? = null, val text: String? = null, val art: String? = null, val seasonLabel: String? = null)

    /** A version turned into something playable. */
    data class Resolved(
        val channel: Channel,
        val resumeMs: Long = 0,
        /** Found while the film is already starting, so they never hold it up. */
        val subtitles: (suspend () -> List<Subtitle>)? = null,
        /** The file's own chapters. */
        val chapters: (suspend () -> List<Mark>)? = null,
    )

    /** A segment to offer skipping: label ("Skip intro") and its range in ms. */
    data class Skip(val label: String, val startMs: Long, val endMs: Long)

    /** There are fewer versions than there were places for them. */
    class NoMore(message: String) : IllegalStateException(message)

    interface Resolver {
        fun handles(url: String): Boolean
        /** Fetches the real link for [ch] (one version of [entry]); [status] shows progress. Throws with a readable message on failure. */
        suspend fun resolve(entry: PlayEntry, ch: Channel, status: (String) -> Unit): Resolved
        /** The link failed while playing (expired, refused): forget it so the next try fetches a fresh one. */
        fun failed(entry: PlayEntry, ch: Channel) {}
        /** Start getting [entry] ready (the next episode, near the end of this one). */
        fun prepare(entry: PlayEntry) {}
    }

    interface Extras {
        /** Skip button to show at [posMs], if any. */
        fun skipAt(entry: PlayEntry, posMs: Long, durMs: Long): Skip? = null
        /** When to offer the next episode (credits start), or null to wait for the end. */
        fun upNextAt(entry: PlayEntry, durMs: Long): Long? = null
        fun progress(entry: PlayEntry, ch: Channel, posMs: Long, durMs: Long) {}
        /** Why [ch], [durMs] long, can't be the film (an addon's error clip, a sample), or null when it's fine. The next version is tried instead. */
        fun notReal(entry: PlayEntry, ch: Channel, durMs: Long): String? = null
        /** Text of one of the subtitles offered for the film. */
        suspend fun subtitleText(s: Subtitle): com.zapline.iptv.stream.SubtitleText? = null
        /** Chapters arrived for [entry] (some name the intro and credits). */
        fun chapters(entry: PlayEntry, marks: List<Mark>, durMs: Long) {}
        /** The version to switch to when [ch] keeps stopping to load, or null. */
        fun lighter(entry: PlayEntry, ch: Channel): Int? = null
        /** The version of [entry] a TV's own player is most likely to manage, or null for the first. [tried] didn't play on it. */
        suspend fun forTv(entry: PlayEntry, tried: Set<Int> = emptySet()): Int? = null
        /** Change to a lighter version without asking. */
        val autoLighter: Boolean get() = false
        /** Connection speed seen while playing. */
        fun measured(mbps: Double) {}
        /** The language to start films in (ISO 639-1), when this library has its own setting. */
        val language: String? get() = null
        fun tracks(entry: PlayEntry): Tracks? = null
        fun rememberTracks(entry: PlayEntry, t: Tracks) {}
        fun about(entry: PlayEntry): About? = null
        /** Parts of the film to mark on the seek bar (intro, recap, credits). */
        fun segments(entry: PlayEntry, durMs: Long): List<Skip> = emptyList()
        /** Skip intros without asking. */
        val autoSkip: Boolean get() = false
        /** Plain-text line under the title in the player ("S01E02 · Cat's in the Bag"). */
        fun subtitle(entry: PlayEntry): String? = null
        /** Label for a version in the versions list. */
        fun versionLabel(entry: PlayEntry, ch: Channel): String? = null
        /** The version's full name, to tell alike ones apart. */
        fun versionDetail(entry: PlayEntry, ch: Channel): String? = null
        /** What a TV's own player may not manage in it. */
        fun tvNote(entry: PlayEntry, ch: Channel): String? = null
    }

    @Volatile var resolver: Resolver? = null
    @Volatile var extras: Extras? = null
}
