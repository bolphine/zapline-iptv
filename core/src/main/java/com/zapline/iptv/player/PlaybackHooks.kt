package com.zapline.iptv.player

import com.zapline.iptv.model.Channel

/**
 * Lets another kind of library (debrid, in Zapline Stream) plug into the shared player: versions whose links
 * have to be fetched first, extra subtitles, skip times, and where watching got to.
 */
object PlaybackHooks {
    data class Subtitle(val url: String, val lang: String, val label: String)

    /** A version turned into something playable. */
    data class Resolved(val channel: Channel, val subtitles: List<Subtitle> = emptyList(), val resumeMs: Long = 0)

    /** A segment to offer skipping: label ("Skip intro") and its range in ms. */
    data class Skip(val label: String, val startMs: Long, val endMs: Long)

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
        /** Skip intros without asking. */
        val autoSkip: Boolean get() = false
        /** Plain-text line under the title in the player ("S01E02 · Cat's in the Bag"). */
        fun subtitle(entry: PlayEntry): String? = null
        /** Label for a version in the versions list. */
        fun versionLabel(entry: PlayEntry, ch: Channel): String? = null
    }

    @Volatile var resolver: Resolver? = null
    @Volatile var extras: Extras? = null
}
