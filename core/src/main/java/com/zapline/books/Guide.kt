package com.zapline.books

/** Where the listener is, as told to the assistant. */
data class Place(val book: Book, val atMs: Long, val totalMs: Long, val chapter: String? = null, val chapterNo: Int = 0, val chapters: Int = 0, val finished: List<String> = emptyList())

/**
 * Turns "where am I and who are these people?" into questions an AI can answer well: it gets the book, the exact place,
 * the story heard so far and the last few minutes, and answers in a shape the screen can lay out while it's still arriving.
 */
object Guide {
    data class Person(val name: String, val who: String, val here: String = "")
    data class Scene(val now: String = "", val talking: String? = null, val people: List<Person> = emptyList(), val words: List<Pair<String, String>> = emptyList(), val unsure: Boolean = false) { val empty get() = now.isBlank() && people.isEmpty() }

    private const val STYLE = "Plain British English. Short sentences. No headings, no bullet points, no markdown, no preamble. Talk about the story directly; never mention transcripts, prompts, percentages or these instructions."

    /** [knows]: it may use what it knows about the book, up to the listener's place. Otherwise only what was heard. */
    fun system(knows: Boolean, spoil: Boolean = false) = if (spoil) "You are the companion inside an audiobook app. The listener has asked for the whole truth, spoilers included, about something in this book. Use everything you know of the book and its series, and the wiki notes given. If a name was misheard by the recogniser, work out who was meant. If you don't know, say so and don't make anything up.\n$STYLE" else "You are the companion inside an audiobook app. Someone has paused, a little lost, and wants to know where they are in the story.\n" + (if (knows) """
You may use: the words that were just read out; what you yourself know of this book and the earlier books in its series; and any wiki notes given.
The words were written down by a small speech recogniser. It mishears names and invented words, so match them to the real ones in the book and spell them properly without comment. Music and effects can turn into nonsense: ignore that.
Work out the exact scene from the words first, and only then from the time and chapter.
THE ONE RULE: the listener has not heard anything after this place. Never state, hint at or imply what comes later: no deaths, betrayals, hidden identities, reunions, outcomes, and no "for now", "not yet" or "little does he know". If you aren't certain that something is known by this point, leave it out. Anything from earlier books in the series is fine.
The plot and wiki notes cover the whole story. Use them to recognise people and place the scene. Someone may be obscure: still say who they are, as far as this point allows, such as their trade, their side, and whose story they belong to.
If you don't know this book, or can't place the scene, use only the words that were read out and don't make anything up.""" else """
Use only the words that were read out, given below. Use nothing you know about this book from elsewhere, and never hint at what happens later. If the words don't say, say so.
They were written down by a small speech recogniser that mishears names: treat close spellings as the same person.""") + "\n" + STYLE

    /** Everything that stays the same while the listener keeps asking, so it's only paid for once. */
    fun context(p: Place, story: Memory.Story?, earlierChars: Int, latelyChars: Int = 3_600, notes: Notes = Notes()): String = buildString {
        val b = p.book; val e = b.edition
        append("BOOK: ").append(b.name).append(" by ").append(b.author.ifEmpty { "an unknown author" })
        b.mainSeries?.let { s -> append(" (").append(s.name); s.number?.let { append(", book ").append(it) }; append(")") }
        append(".\n")
        if (e.dramatised) append("EDITION: a dramatised version with a full cast, music and effects. The text is cut down from the novel and different actors speak the parts.").append(e.part?.let { " This is part $it" + (e.of?.let { n -> " of $n" } ?: "") + "." } ?: "").append("\n")
        else if (b.narrators.isNotEmpty()) append("READ BY: ").append(b.narrators.take(3).joinToString(", ")).append("\n")
        b.summary?.let { append("BLURB: ").append(it.replace(Regex("\\s+"), " ").take(700)).append("\n") }
        if (p.finished.isNotEmpty()) append("ALREADY FINISHED BY THE LISTENER: ").append(p.finished.take(12).joinToString("; ")).append("\n")
        append("PLACE: ").append(clock(p.atMs))
        if (p.totalMs > 0) { val f = p.atMs.toDouble() / p.totalMs; append(" into ").append(clock(p.totalMs)).append(", ").append(percent(f)).append(" through this recording")
            if (e.part != null && e.of != null) append(", so about ").append(percent((e.part - 1 + f) / e.of)).append(" through the whole novel") }
        p.chapter?.let { append(". Chapter: ").append(it); if (p.chapters > 1) append(" (").append(p.chapterNo).append(" of ").append(p.chapters).append(" in the recording)") }
        append(".\n")
        if (notes.cast.isNotEmpty()) append("\nEVERYONE IN THIS BOOK, SPELLED PROPERLY (some come later; don't say so):\n").append(notes.cast.take(400).joinToString(", ")).append("\n")
        notes.plot?.let { append("\nPLOT NOTES FOR THE WHOLE BOOK (to place the scene; never give away what comes after it):\n").append(it).append("\n") }
        notes.people.forEach { (n, t) -> append("\nWIKI NOTES ON ").append(n.uppercase()).append(" (whole story):\n").append(t).append("\n") }
        if (notes.meant.isNotEmpty()) append("\nNAMES THE RECOGNISER PROBABLY GOT WRONG: ").append(notes.meant.joinToString("; ") { (h, r) -> "\"$h\" is probably $r" }).append("\n")
        val all = story?.let { it.text.substring(0, it.upTo.coerceIn(0, it.text.length)) }.orEmpty()
        val lately = tail(all, latelyChars); val before = tail(all.dropLast(lately.length), earlierChars)
        if (story != null && before.isNotBlank()) {
            val cast = story.cast.metBy(story.upTo, if (story.fromBook) 3 else 2).take(20).mapNotNull { (q, _) -> story.known(q.name)?.let { k -> k.name + ": " + k.first.text.replace(Regex("\\s+"), " ").take(110) } }
            if (cast.isNotEmpty()) append("\nPEOPLE MET SO FAR, WITH HOW EACH WAS FIRST MENTIONED:\n").append(cast.joinToString("\n")).append("\n")
            append("\nEARLIER, AS READ OUT").append(if (story.fromBook) "" else " (there may be gaps)").append(":\n").append(before.trim()).append("\n")
        }
        append("\nTHE LAST FEW MINUTES, ENDING EXACTLY WHERE THE LISTENER IS").append(if (story?.fromBook == true) " (the book's own text)" else "").append(":\n").append(lately.trim().ifEmpty { "(nothing could be made out)" })
    }

    /** What the series' wiki adds: proper spellings, the plot, and pages about whoever was just named. */
    data class Notes(val cast: List<String> = emptyList(), val plot: String? = null, val people: List<Pair<String, String>> = emptyList(), val meant: List<Pair<String, String>> = emptyList())

    private fun tail(s: String, n: Int) = if (s.length <= n) s else s.takeLast(n).let { t -> val i = t.indexOfFirst { it == ' ' || it == '\n' }; if (i in 0..200) t.substring(i + 1) else t }
    private fun percent(f: Double) = "${(f * 100).toInt().coerceIn(0, 100)}%"
    private fun clock(ms: Long) = "${ms / 3_600_000} h ${ms / 60_000 % 60} min"

    const val SCENE = """Tell them where they are. Reply with these lines and nothing else, each on one line:
NOW: two or three short sentences saying where this is, who is there and what is going on. Say whose point of view it is if that's clear.
TALKING: who is speaking, or telling this part, at the very end
WHO: name | who they are, in at most 16 words, as someone who has forgotten would need it | what they're doing in this scene, in at most 9 words
WORD: an invented word, title, group or place that was just used | what it means, in at most 14 words
SURE: high, medium or low, for whether this is the right scene
Give one WHO line for each person in or talked about in this scene, up to six, the easiest to have forgotten first. Give up to three WORD lines, or none."""

    const val CATCH_UP = "They're coming back after a break. Remind them, in four to seven short sentences: the main threads that matter right now and how they got here, then exactly where things stand at this moment. End on the present scene."
    const val SPOKEN = "They're driving, so this will be read aloud. In at most 50 words: who is in this scene, starting with whoever is easiest to have forgotten, and what is going on. Ordinary sentences only."
    const val EVERYTHING = "Tell me everything about this, spoilers included: who they are, what happens to them and why they matter. Up to eight short sentences."
    /** A question with whatever the wiki says about the people in it. */
    fun with(q: String, people: List<Pair<String, String>>) = people.joinToString("") { (n, t) -> "WIKI NOTES ON ${n.uppercase()} (whole story):\n$t\n\n" } + q
    fun about(name: String) = "Who is $name? In two to four short sentences: who they are, how they're connected to the people the listener already knows, and what they were last seen doing. If the name was misheard, say who was really meant."

    /** Reads an answer to [SCENE], finished or still arriving. Anything that ignores the shape is shown as it is. */
    fun parse(t: String): Scene {
        var now = ""; var talk: String? = null; val who = ArrayList<Person>(); val words = ArrayList<Pair<String, String>>(); var unsure = false; var last = ""
        val key = Regex("^[\\s*#\\-]*(NOW|TALKING|WHO|WORD|SURE)\\**\\s*:\\**\\s*(.*)$")
        t.lines().forEach { l ->
            val m = key.find(l)
            // Still arriving: "WH" is the start of a new line, not part of the story.
            if (m == null && l.trim().let { x -> x.length < 9 && listOf("NOW:", "TALKING:", "WHO:", "WORD:", "SURE:").any { k -> k.startsWith(x) } }) return@forEach
            if (m == null) { if (l.isNotBlank() && (last == "NOW" || last == "")) now = (now + " " + l.trim()).trim(); return@forEach }
            val v = m.groupValues[2].trim().trim('*').trim(); last = m.groupValues[1]
            val p = v.split('|').map { it.trim().trim('*').trim().trimEnd('.') }
            when (last) {
                "NOW" -> now = v
                "TALKING" -> talk = v.trimEnd('.').takeIf { it.isNotEmpty() && !Regex("(?i)^(n/?a|none|unknown|unclear|not clear).*").matches(it) }
                "WHO" -> if (p.size > 1 && p[0].isNotEmpty() && p[1].isNotEmpty()) who += Person(p[0], p[1].cap(), p.getOrElse(2) { "" }.cap())
                "WORD" -> if (p.size > 1 && p[0].isNotEmpty() && p[1].isNotEmpty() && !p[0].equals("none", true)) words += p[0] to p[1].cap()
                "SURE" -> unsure = v.startsWith("low", true)
            }
        }
        // A key that has only half arrived isn't part of the sentence before it.
        now = now.replace(Regex("\\s(?:T(?:A(?:L(?:K(?:I(?:NG?)?)?)?)?)?|W(?:HO?|O(?:RD?)?)?|SU?R?)$"), "")
        return Scene(now, talk, who.distinctBy { it.name.lowercase() }.take(8), words.distinctBy { it.first.lowercase() }.take(4), unsure)
    }
    private fun String.cap() = replaceFirstChar { it.uppercase() }

    /** How much of the earlier story to send. Small models cost next to nothing, so they get far more of it. */
    fun budget(model: String, knows: Boolean): Int = if (Regex("(?i)haiku|flash|mini|nano|luna|lite").containsMatchIn(model)) 150_000 else if (knows) 20_000 else 60_000
}

/** What the listener thinks of books, and what an assistant suggests from it. Only books the shop really lists are kept. */
object Taste {
    data class Suggestion(val title: String, val author: String, val why: String, val dramatised: Boolean = false)
    data class Picked(val book: Book, val why: String, val alsoDramatised: Boolean = false) {
        fun json(): org.json.JSONObject = org.json.JSONObject().put("b", book.json()).put("w", why).put("d", alsoDramatised)
        companion object { fun from(o: org.json.JSONObject) = Picked(Book.from(o.getJSONObject("b")), o.optString("w"), o.optBoolean("d")) }
    }

    const val SYSTEM = "You recommend audiobooks to one person whose listening you can see. You have read widely and you're honest: no filler, no safe bestseller list. Every book must be real, already published, and sold as an English audiobook. Give the exact title and author. Plain British English, no markdown."

    /** [loved], [fine], [disliked], [now], [dropped], [saved]: "Title by Author". [not]: already suggested or turned down. */
    fun prompt(loved: List<String>, fine: List<String>, disliked: List<String>, now: List<String>, dropped: List<String>, saved: List<String>, not: List<String>, dramatised: Boolean, wish: String? = null, n: Int = 14): String = buildString {
        fun part(t: String, l: List<String>, most: Int = 40) { if (l.isNotEmpty()) append(t).append(": ").append(l.take(most).joinToString("; ")).append("\n") }
        part("Loved", loved); part("Finished", fine); part("Listening to now", now); part("Didn't like", disliked); part("Started and left", dropped); part("Saved for later", saved)
        if (dramatised) append("They like dramatised, full-cast versions such as GraphicAudio and BBC radio.\n")
        part("Don't suggest these, or anything above", not, 120)
        append("\n")
        if (!wish.isNullOrBlank()) append("What they're asking for: ").append(wish.trim()).append("\nThat request comes first; use their listening to judge taste within it.\n")
        else append("Suggest what they'd most enjoy next. Look at what the books they love have in common underneath the genre: voice, pace, stakes, kind of hero. Include two or three they're unlikely to have come across, and one from outside their usual shelves that fits for a reason. No more than one book per author, and the first book of any series they haven't started.\n")
        append("Reply with $n lines and nothing else, best first:\nBOOK: title | author | why this person would like it, in at most 24 words, naming the book of theirs it connects to, with no spoilers | yes or no: is there a dramatised full-cast audio version")
    }

    fun parse(t: String): List<Suggestion> = Regex("(?m)^[\\s*\\-\\d.]*BOOK\\**\\s*:\\**\\s*(.+)$").findAll(t).mapNotNull { m -> val p = m.groupValues[1].split('|').map { it.trim().trim('*', '"', '“', '”') }; if (p.size < 3 || p[0].isEmpty() || p[1].isEmpty()) null else Suggestion(p[0], p[1], p[2], p.getOrNull(3)?.startsWith("y", true) == true) }.toList()

    /** Finds the real book behind a suggestion, or null when the shop has never heard of it. */
    suspend fun check(s: Suggestion, shop: Audible, dramatised: Boolean): Picked? {
        val want = Matcher.words(Matcher.shortTitle(s.title)).filter { it != "the" && it != "a" }; val by = Matcher.surname(s.author)
        val l = shop.search(Matcher.tidy(Matcher.shortTitle(s.title) + " " + s.author), 20).filter { b -> (b.language == null || b.language == "english") && !b.abridged && !b.upcoming() && b.minutes > 20 && b.authors.any { Matcher.surname(it) == by }
            && Matcher.words(Matcher.short(b)).filter { it != "the" && it != "a" }.let { h -> h == want || h.containsAll(want) && h.size <= want.size + 2 } }
        val drama = l.filter { it.edition.dramatised }.minByOrNull { it.edition.part ?: 0 }; val plain = l.filter { !it.edition.dramatised }.maxByOrNull { it.ratings }
        val b = (if (dramatised) drama ?: plain else plain ?: drama) ?: return null
        return Picked(b, s.why.trimEnd('.') + ".", drama != null && b != drama)
    }
}
