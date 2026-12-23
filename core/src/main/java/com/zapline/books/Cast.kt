package com.zapline.books

/** Someone (or somewhere) in the book, and every place they're named. */
data class Person(val name: String, val aliases: List<String>, val mentions: IntArray) {
    override fun equals(other: Any?) = other is Person && other.name == name && other.mentions.size == mentions.size
    override fun hashCode() = name.hashCode()
}

data class Quote(val text: String, val at: Int, val chapter: String?)

/** What the listener has been told about someone so far. Nothing after [upTo] is ever looked at. */
data class Known(
    val name: String,
    val aliases: List<String>,
    val timesNamed: Int,
    val first: Quote,
    /** Lines that say who they are, in the order they were told. */
    val facts: List<Quote>,
    val latest: Quote,
    /** Who they're usually with. */
    val with: List<String>,
    /** How often they're named in each chapter heard so far. */
    val perChapter: List<Pair<String, Int>>,
)

/** Everyone named in a text, grouped so "Andrew", "Prince Andrew" and "Andrew Bolkonski" are one person. */
class Cast(private val text: String, private val chapters: List<Pair<String, Int>>, private val limit: Int = text.length,
    /** Recognised speech is short and has no lower-case evidence: believe names even when they only start sentences. */
    private val loose: Boolean = false) {
    private fun chapterIndex(at: Int) = chapters.indexOfLast { it.second <= at }
    private fun chapterOf(at: Int) = chapters.getOrNull(chapterIndex(at))?.first

    val people: List<Person>

    init {
        // Words also used in lower case aren't names just because a sentence starts with them.
        val lower = HashMap<String, Int>(); val upper = HashMap<String, Int>()
        Regex("\\p{L}+").findAll(text.substring(0, limit)).forEach { m -> val v = m.value; val k = v.lowercase(); if (v[0].isUpperCase()) upper.merge(k, 1, Int::plus) else lower.merge(k, 1, Int::plus) }
        val not = lower.filter { (k, n) -> n * 2 >= (upper[k] ?: 0) }.keys
        // "In Moscow Pierre met…": two names side by side, not one person called Moscow Pierre.
        val front = chapters.indices.filter { Regex("(?i)\\b(preface|foreword|introduction|illustrations|contents|copyright|about the author|acknowledge?ments|project gutenberg)\\b").containsMatchIn(chapters[it].first) }
            .map { chapters[it].second until (chapters.getOrNull(it + 1)?.second ?: chapters[it].second) }
        val raw = Names.find(text, 0, limit, not).filter { h -> front.none { h.start in it } }
        val tally = raw.groupingBy { it.name }.eachCount()
        val hits = raw.flatMap { h ->
            val sp = h.name.indexOf(' ')
            if (sp < 0 || Names.norm(h.name.substring(0, sp)) in Names.titles) return@flatMap listOf(h)
            val a = h.name.substring(0, sp); val b = h.name.substring(sp + 1); val n = tally[h.name] ?: 0
            if (n <= 3 && (tally[a] ?: 0) > 4 * n + 4 && (tally[b] ?: 0) > 4 * n + 4 && Regex("(?i)\\b(?:in|to|from|at|near|of|after|before|left|reached|through) $").containsMatchIn(text.substring(maxOf(0, h.start - 9), h.start))) listOf(NameHit(a, h.start, h.start + a.length, h.sentenceStart), NameHit(b, h.start + sp + 1, h.end, false)) else listOf(h)
        }
        // A single word that's only ever capitalised at the start of sentences isn't trusted unless a full name contains it.
        val mid = hits.filter { !it.sentenceStart }.map { Names.core(it.name) }.toHashSet()
        val forms = LinkedHashMap<List<String>, ArrayList<NameHit>>()
        hits.forEach { h -> val c = Names.core(h.name); if (c.isNotEmpty() && (loose || c in mid || c.size > 1 || upper[c[0]].let { it != null && it >= 3 })) forms.getOrPut(c) { ArrayList() } += h }
        val full = forms.keys.filter { it.size > 1 && it[0] !in Names.titles }.sortedByDescending { forms[it]!!.size }
        val owner = HashMap<List<String>, List<String>>()
        // "Elizabeth" belongs to "Elizabeth Bennet" when she's the only (or by far the most named) Elizabeth.
        forms.keys.filter { it.size == 1 }.forEach { s ->
            val firstName = full.filter { s[0] == it.first() }
            // A bare surname usually means the man when there's a Mr: "Bingley" is Mr. Bingley, not Caroline Bingley.
            if (firstName.isEmpty() && listOf("mr", s[0]) in forms) { owner[s] = listOf("mr", s[0]); return@forEach }
            val c = firstName.ifEmpty { full.filter { s[0] in it } }
            val top = c.firstOrNull() ?: return@forEach
            val second = c.getOrNull(1)?.let { forms[it]!!.size } ?: 0
            if (c.size == 1 || forms[top]!!.size >= 3 * maxOf(1, second)) owner[s] = top
        }
        // "Prince Andrew" → whoever "Andrew" is; a shorter full name inside a longer one is the same person.
        forms.keys.filter { it.size == 2 && it[0] in Names.titles }.forEach { t -> val s = listOf(t[1]); val o = owner[s]
            if (o != null && o.first() == t[1]) owner[t] = o
            else if (t[0] == "mr" && full.count { it.last() == t[1] } == 1 && listOf("miss", "mrs", "lady").none { listOf(it, t[1]) in forms }) owner[t] = full.first { it.last() == t[1] }
            else if (o == null && s in forms && full.none { t[1] in it } && forms.keys.count { it.size == 2 && it[0] in Names.titles && it[1] == t[1] } == 1) owner[t] = s }
        full.forEach { f -> full.firstOrNull { it.size > f.size && it.containsAll(f) && it.first() == f.first() }?.let { owner[f] = it } }
        fun root(k: List<String>): List<String> { var x = k; repeat(5) { x = owner[x] ?: return x }; return x }
        val groups = LinkedHashMap<List<String>, ArrayList<NameHit>>()
        forms.forEach { (k, l) -> groups.getOrPut(root(k)) { ArrayList() } += l }
        // "the Rostovs" are the family, not another person.
        val names = groups.keys.toHashSet()
        people = groups.entries.filter { (k, _) -> !(k.size == 1 && k[0].endsWith("s") && listOf(k[0].dropLast(1)) in forms && names.size > 1) }.map { it.value }.map { l ->
            val counts = l.groupingBy { it.name }.eachCount()
            val best = counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value * (if (' ' in it.key) 2.2 else 1.0) }.thenByDescending { it.key.length }).first().key
            Person(best, counts.entries.sortedByDescending { it.value }.map { it.key }.filter { it != best }.distinctBy { it.lowercase() }.take(6), l.map { it.start }.sorted().toIntArray())
        }.sortedByDescending { it.mentions.size }
    }

    /** Whoever [name] is: an exact form first, then a shared word, then whatever sounds the same. */
    fun find(name: String): Person? {
        val c = Names.core(name)
        people.firstOrNull { p -> (listOf(p.name) + p.aliases).any { it.equals(name, true) } }?.let { return it }
        people.firstOrNull { p -> (listOf(p.name) + p.aliases).any { Names.core(it) == c } }?.let { return it }
        if (c.isNotEmpty()) people.firstOrNull { p -> val pc = Names.core(p.name); pc.isNotEmpty() && c.last() in pc && (c.size == 1 || pc.containsAll(c.filter { it !in Names.titles })) }?.let { return it }
        val all = people.flatMap { p -> (listOf(p.name) + p.aliases).map { it to p } }
        val pick = Names.closest(name, all.map { it.first }) ?: return null
        return all.first { it.first == pick }.second
    }

    /** What's been said about [c] before character [upTo] of the text. */
    fun known(c: Person, upTo: Int = limit): Known? {
        val seen = c.mentions.filter { it < upTo }
        if (seen.isEmpty()) return null
        val forms = (listOf(c.name) + c.aliases).sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        val rel = "wife|husband|son|daughter|brother|sister|mother|father|uncle|aunt|cousin|nephew|niece|friend|servant|maid|king|queen|captain|doctor|teacher|boss|partner|lover|fiancée?|bride|widow|heir|guard|general|leader|master|mistress|assistant|secretary|neighbou?r|companion|enemy|rival|priest|soldier|lawyer|detective|officer|girlfriend|boyfriend|girl|boy|man|woman"
        val tests = listOf(
            Regex("(?:$forms)(?:,| —|–) (?:an?|the|son|daughter|wife|husband|brother|sister|heir|one of)\\b") to 6.0,
            Regex("(?:$forms)(?:,| —|–) (?:his|her|their|my|our) (?:\\w+[ -]){0,2}(?:$rel)\\b") to 6.0,
            Regex("(?:$forms),? (?:who|whose)\\b") to 2.2,
            Regex("(?:$forms) (?:was|is|were|had been|had always been|became) (?:an?|the|his|her|their|my|our|one of)\\b") to 5.5,
            Regex("(?i)\\b(?:his|her|their|my|your|our|the|an?|old|young) (?:\\w+[ -]){0,2}(?:$rel),? (?-i:$forms)") to 5.5,
            Regex("(?:named|called|known as|name was|name is|introduced|this is|I am|I'm|I’m) (?:$forms)") to 5.0,
            Regex("(?:$forms)[’']s (?:$rel)") to 2.5,
        )
        val said = ArrayList<Triple<Double, IntRange, Int>>()
        var lastEnd = -1
        seen.forEachIndexed { i, at ->
            if (at <= lastEnd) return@forEachIndexed
            val r = sentence(at, upTo); lastEnd = r.last
            val s = text.substring(r.first, r.last + 1)
            var sc = tests.sumOf { (re, w) -> if (re.containsMatchIn(s)) w else 0.0 }
            sc += when { i == 0 -> 2.5; i < 5 -> 1.2; i < 15 -> 0.5; else -> 0.0 }
            if (s.length < 40) sc -= 1.5
            if (s.length > 420) sc -= 1.0
            said += Triple(sc, r, at)
        }
        fun q(r: IntRange, at: Int): Quote { val s = text.substring(r.first, r.last + 1).replace(Regex("\\s+"), " ").trim(); return Quote(if (s.length <= 340) s else trimAround(s, at - r.first), at, chapterOf(at)) }
        val first = said.first()
        val facts = said.drop(1).filter { it.first >= 4.5 }.sortedByDescending { it.first }.take(4).sortedBy { it.third }
        val near = HashMap<String, Int>()
        // People named within a few lines of them. (Only as far as has been heard.)
        people.take(120).forEach { p -> if (p.name != c.name) { var k = 0; var n = 0; for (m in seen) { while (k < p.mentions.size && p.mentions[k] < m - 260) k++; var j = k; while (j < p.mentions.size && p.mentions[j] <= m + 260 && p.mentions[j] < upTo) { n++; j++ } }; if (n > 1) near[p.name] = n } }
        val per = LinkedHashMap<Int, Int>(); seen.forEach { m -> per.merge(chapterIndex(m), 1, Int::plus) }
        return Known(c.name, c.aliases, seen.size, q(first.second, first.third), facts.map { q(it.second, it.third) }, (said.lastOrNull { it.second.last - it.second.first > 60 } ?: said.last()).let { q(it.second, it.third) }, near.entries.sortedByDescending { it.value }.take(5).map { it.key }, per.entries.filter { it.key >= 0 }.map { chapters[it.key].first to it.value })
    }

    /** "in Vienna", "from Meryton": things mostly spoken of as somewhere to be. */
    fun isPlace(p: Person): Boolean {
        val m = p.mentions.take(40)
        val n = m.count { at -> Regex("(?i)\\b(?:in|at|near|from|into|through|across|around|outside|leaving|reached)(?: the)? $").containsMatchIn(text.substring(maxOf(0, at - 14), at)) }
        return n > 0 && n >= m.size * 0.3
    }

    /** Everyone met before [upTo], most named first. */
    fun metBy(upTo: Int, min: Int = 2): List<Pair<Person, Int>> = people.map { p -> p to p.mentions.count { it < upTo } }.filter { it.second >= min }.sortedByDescending { it.second }

    private fun trimAround(s: String, at: Int): String { val a = (at - 150).coerceAtLeast(0); val b = (a + 330).coerceAtMost(s.length); return (if (a > 0) "…" else "") + s.substring(a, b).trim() + (if (b < s.length) "…" else "") }

    private fun sentence(at: Int, upTo: Int): IntRange {
        var a = at
        while (a > 0 && text[a - 1] != '\n' && !(a > 1 && text[a - 1].isWhitespace() && (text[a - 2] in "!?" || text[a - 2] == '.' && !abbreviation(a - 2) || text[a - 2] in "”\"" && a > 2 && text[a - 3] in ".!?,"))) a--
        var b = at
        while (b < upTo - 1 && b < text.length - 1 && text[b] != '\n' && !(text[b] in "!?" || text[b] == '.' && !abbreviation(b))) b++
        if (b + 1 < text.length && text[b + 1] in "”\"") b++
        return a..maxOf(a, minOf(b, upTo - 1).let { if (text[it] == '\n') it - 1 else it })
    }
    private fun abbreviation(dot: Int): Boolean { var k = dot; while (k > 0 && text[k - 1].isLetter()) k--; val w = text.substring(k, dot); return w in setOf("Mr", "Mrs", "Ms", "Dr", "St", "Jr") || w.length == 1 && w[0].isUpperCase() && w != "I" }
}
