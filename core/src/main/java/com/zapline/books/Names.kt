package com.zapline.books

/** A person, place or thing named in a passage. */
data class NameHit(val name: String, val start: Int, val end: Int, val sentenceStart: Boolean)

/** Finds names in English prose without any model: capitals in the middle of sentences, titles, and joined-up full names. */
object Names {
    val titles = setOf("mr", "mrs", "ms", "miss", "dr", "doctor", "lord", "lady", "sir", "dame", "madam", "madame", "monsieur", "king", "queen", "prince", "princess", "captain", "colonel", "general", "major",
        "sergeant", "lieutenant", "corporal", "private", "admiral", "commander", "marshal", "father", "mother", "brother", "sister", "uncle", "aunt", "auntie", "grandpa", "grandma", "grandfather", "grandmother", "professor", "master", "mistress",
        "duke", "duchess", "count", "countess", "baron", "baroness", "earl", "emperor", "empress", "detective", "inspector", "officer", "agent", "president", "senator", "judge", "reverend", "saint", "st", "maester", "ser", "highprince", "brightlord", "brightlady", "archduke", "chief", "bishop", "pope", "nurse", "coach")
    /** Titles that tell two people with one surname apart ("Mr Bennet", "Mrs Bennet"). */
    private val telling = setOf("mr", "mrs", "ms", "miss", "lord", "lady", "sir", "king", "queen", "prince", "princess", "duke", "duchess", "count", "countess", "uncle", "aunt")
    private val joiners = setOf("of", "the", "de", "von", "van", "der", "den", "al", "el", "ap", "ibn", "bin", "du", "la", "le", "di", "da", "y", "ben")

    /** Words that start sentences or are capitalised without being anyone's name. */
    private val common = ("""a an the i im ive ill id we you he she it they me him her us them my your his its our their this that these those there here who whom whose which what when where why how
        and but or nor so yet for if then than as at by in into on onto of off to from with without within over under up down out about above across after again against all almost along already also although always among
        any anyone anything are arent as be because been before behind being below beside besides between both can cant cannot could couldnt did didnt do does doesnt dont done during each either else enough even ever every everybody everyone everything
        except few first finally go going gone good got great had hadnt half has hasnt have havent having hello hell hence hey hi however indeed inside instead is isnt just keep last later least less let lets like little look long lots many may maybe
        might mine more most much must my near nearly neither never next no nobody none nonsense not nothing now nowhere often oh ah okay ok yes yeah yep nope well right sure thanks thank please sorry once one only other others otherwise ought out outside own part perhaps quite rather really
        same second see seen several shall she should shouldnt since some somebody somehow someone something sometimes somewhere soon still stop such suddenly take tell ten than that thats theres theyre theyll third though three through throughout thus till today together tomorrow tonight too toward towards tried true try two
        unless until upon usually very wait was wasnt watch way were werent whatever whenever whether while will wont would wouldnt yesterday youre youll youve youd hes shes its were weve hed shed theyd
        come came get give given gave made make makes says said say think thought know knew known want wanted feel felt found find left leave turn turned looking listen remember forget
        four five six seven eight nine twenty hundred thousand another early late new old young big small dear sweet poor damn god christ jesus lord heaven dead alive evening morning night day days week month year years time times moment
        monday tuesday wednesday thursday friday saturday sunday january february march april june july august september october november december
        chapter part book prologue epilogue section volume end contents english french german russian american british spanish italian european roman greek latin chinese japanese indian african christian christmas easter internet tv
        mr mrs ms dr yours sincerely frenchman frenchmen englishman englishmen englishwoman russians germans americans italians irish irishman scottish scotsman welsh jewish jews turkish turks swedish dutch polish poles project gutenberg copyright audible audiobook audiobooks narrator men women man woman boy girl people nobody everyone war peace life death love""").split(Regex("\\s+")).filter { it.isNotEmpty() }.toHashSet()

    private val word = Regex("\\p{L}[\\p{L}\\p{M}]*(?:['’\\-]\\p{L}+)*")
    fun norm(w: String) = plain(w.lowercase().replace(Regex("['’](s|S)$"), "").replace(Regex("[^\\p{L}]"), ""))
    /** "Hélène" and "Helene" are the same name. */
    fun plain(s: String): String = if (s.all { it.code < 128 }) s else java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").replace("ß", "ss").replace("æ", "ae").replace("ø", "o").replace("ł", "l")
    private fun strip(w: String) = w.replace(Regex("['’]s$"), "").replace(Regex("['’]$"), "")

    /** [notNames]: words this book also uses in lower case, so a capital at the start of a sentence means nothing. */
    fun find(text: String, from: Int = 0, to: Int = text.length, notNames: Set<String> = emptySet()): List<NameHit> {
        val out = ArrayList<NameHit>()
        val toks = word.findAll(text.substring(from, to)).toList()
        var i = 0
        fun cap(k: Int): Boolean { val v = toks[k].value; return v[0].isUpperCase() && !(v.length > 3 && v.all { it.isUpperCase() || !it.isLetter() }) }
        fun gapOk(a: Int, b: Int): Boolean { val g = text.substring(from + toks[a].range.last + 1, from + toks[b].range.first); return g == " " || g == ". " && norm(toks[a].value) in setOf("mr", "mrs", "ms", "dr", "st", "jr") || g == ". " && toks[a].value.length == 1 }
        while (i < toks.size) {
            val t = toks[i]
            if (!cap(i)) { i++; continue }
            val at = from + t.range.first
            val start = sentenceStart(text, at)
            val n = norm(t.value)
            val isTitle = n in titles
            if (!isTitle && (n in common || n.length < 2 || start && n in notNames)) { i++; continue }
            // Take in the rest of the name: "Anna Pavlovna", "Leto the Second", "Mr. Bennet", "Dalinar's" stops at the 's.
            var j = i
            while (true) {
                if (toks[j].value.contains(Regex("['’]s$"))) break
                if (j + 1 < toks.size && gapOk(j, j + 1) && cap(j + 1) && norm(toks[j + 1].value).let { it !in common || it in titles && false }) { j++; continue }
                if (j + 2 < toks.size && !isTitleOnly(toks, i, j) && gapOk(j, j + 1) && gapOk(j + 1, j + 2) && toks[j + 1].value.lowercase() in joiners && toks[j + 1].value[0].isLowerCase() && cap(j + 2) && norm(toks[j + 2].value) !in common
                    && (toks[j + 1].value != "of" || norm(toks[j].value) in titles) && (toks[j + 1].value != "the" || Regex("(?i)(the) (great|first|second|third|elder|younger|old|young|bold|black|red|white|grey|gray|terrible|wise)").containsMatchIn("the " + toks[j + 2].value))) { j += 2; continue }
                break
            }
            if (j == i && isTitle) { i++; continue }       // "the Prince" on its own is nobody in particular
            val end = from + toks[j].range.last + 1
            val raw = strip(text.substring(at, end)).replace(Regex("\\s+"), " ")
            if (raw.length in 2..60) out += NameHit(raw, at, at + raw.length, start)
            i = j + 1
        }
        return out
    }

    private fun isTitleOnly(t: List<MatchResult>, a: Int, b: Int) = a == b && norm(t[a].value) in titles && false

    fun sentenceStart(text: String, at: Int): Boolean {
        var k = at - 1
        while (k >= 0 && (text[k].isWhitespace() || text[k] in "\"'“”‘’([—-*_")) { if (text[k] in "“‘") return true; k-- }
        return k < 0 || text[k] in ".!?:;…" && !Regex("\\b(?:Mr|Mrs|Ms|Dr|St|Jr)\\.$").containsMatchIn(text.substring(maxOf(0, k - 4), k + 1))
    }

    /** The part that identifies someone: titles dropped, except ones that tell relatives apart. */
    fun core(name: String): List<String> {
        val p = name.split(Regex("[ .]+")).map { it to norm(it) }.filter { it.second.isNotEmpty() && it.second !in joiners }
        val rest = p.filter { it.second !in titles }.map { it.second }
        val t = p.firstOrNull()?.second
        return if (rest.size == 1 && t != null && t in telling) listOf(t, rest[0]) else rest.ifEmpty { p.map { it.second } }
    }

    // ------------------------------------------------------------------------------------------ sounds alike

    /**
     * How a name sounds, roughly: speech recognition writes "Anapavlovna" for "Anna Pavlovna", and both come out
     * the same here. Voiced and unvoiced pairs are merged and vowels only kept at the front.
     */
    fun sound(s: String): String {
        var w = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("[^a-z]"), "")
        listOf("tch" to "c", "sch" to "s", "sh" to "s", "ch" to "c", "ph" to "f", "gh" to "g", "ck" to "k", "wh" to "w", "kn" to "n", "wr" to "r", "th" to "t", "qu" to "k", "x" to "ks", "ts" to "s", "tz" to "s", "dg" to "j").forEach { (a, b) -> w = w.replace(a, b) }
        val out = StringBuilder()
        for (i in w.indices) {
            val c = w[i]; val nx = w.getOrNull(i + 1)
            val m = when (c) {
                'a', 'e', 'i', 'o', 'u', 'y', 'h', 'w' -> if (i == 0 && c !in "hw") 'a' else null
                'b' -> 'p'; 'd' -> 't'; 'v' -> 'f'; 'z' -> 's'; 'j' -> 'c'; 'q' -> 'k'
                'g' -> if (nx != null && nx in "ei") 'c' else 'k'
                'c' -> if (w.getOrNull(i + 1)?.let { it in "eiy" } == true) 's' else 'k'
                else -> c
            } ?: continue
            if (out.isEmpty() || out.last() != m) out.append(m)
        }
        return out.toString()
    }

    fun likeness(a: String, b: String): Double {
        val ra = plain(a.lowercase()).replace(Regex("[^a-z]"), ""); val rb = plain(b.lowercase()).replace(Regex("[^a-z]"), "")
        if (ra.isEmpty() || rb.isEmpty()) return 0.0
        if (ra == rb) return 1.0
        val sa = sound(a); val sb = sound(b)
        val s = 1.0 - lev(sa, sb).toDouble() / maxOf(sa.length, sb.length, 1)
        val r = 1.0 - lev(ra, rb).toDouble() / maxOf(ra.length, rb.length)
        return s * 0.6 + r * 0.4
    }

    private fun lev(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[b.length]
    }

    /** The known name [heard] most likely was, or null when nothing's close. */
    fun closest(heard: String, known: Collection<String>, min: Double = 0.7): String? {
        val best = known.map { it to likeness(heard, it) }.maxByOrNull { it.second } ?: return null
        return best.takeIf { it.second >= (if (heard.length <= 4) 0.85 else min) }?.first
    }
}
