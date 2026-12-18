package dev.wonderdesk.memories

import java.text.Normalizer

/**
 * Finds words the way people look for them in photos. Reading text from a picture is never perfect, so letters that look alike count
 * as the same (0 and O, 1 and l and I, 5 and S, 8 and B, rn and m), accents and capitals don't matter, and a longer word may have a
 * letter or two wrong. Plain matches always rank above near ones.
 */
object TextMatch {
    private val MARKS = Regex("\\p{M}+")
    private val SPLIT = Regex("[^\\p{L}\\p{N}]+")

    fun plain(s: String): String = MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").lowercase()
    fun words(s: String): List<String> = SPLIT.split(plain(s)).filter { it.isNotEmpty() }
    /** The same for every letter shape a reader mixes up. */
    fun shape(word: String): String {
        val b = StringBuilder(word.length)
        for (c in word.replace("rn", "m").replace("vv", "w")) b.append(when (c) { '0' -> 'o'; '1', 'i', '|', '!' -> 'l'; '5' -> 's'; '8' -> 'b'; '2' -> 'z'; '6' -> 'g'; '9' -> 'q'; else -> c })
        return b.toString()
    }

    /** How many letters of [a] have to change to get [b], or [max] + 1 as soon as it is more than [max]. */
    fun distance(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var prev = IntArray(b.length + 1) { it }; var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i; var best = i
            for (j in 1..b.length) { cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1); if (cur[j] < best) best = cur[j] }
            if (best > max) return max + 1
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    /** How well the searched word [q] fits [word]: 4 the same, 3 starts with it, 2 contains it, 1 nearly, 0 not at all. */
    fun score(q: String, word: String): Int {
        if (word == q) return 4
        if (word.startsWith(q)) return 3
        if (q.length >= 3 && word.contains(q)) return 2
        // Only digits: a near match would be a different number.
        if (q.all { it.isDigit() } && word.all { it.isDigit() }) return 0
        val sq = shape(q); val sw = shape(word)
        if (sq.length >= 3 && (sw == sq || sw.startsWith(sq))) return 1
        val slack = when { sq.length >= 9 -> 2; sq.length >= 5 -> 1; else -> return 0 }
        if (distance(sq, sw, slack) <= slack) return 1
        // Still typing: compare with the start of a longer word.
        return if (sw.length > sq.length && distance(sq, sw.substring(0, sq.length), 1) <= 1 && sw[0] == sq[0]) 1 else 0
    }
}
