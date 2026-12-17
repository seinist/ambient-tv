package com.ambient.tv.data.mymedia.scrape

import com.ambient.tv.data.mymedia.scan.FileNameParser

/**
 * How well a search hit fits a file (plan section 6.2): title likeness against the title, the
 * original title and alternative titles, the year (one year off is normal for release dates),
 * popularity only to break ties. 0–100; [ACCEPT] and above is taken without asking.
 */
object MatchScoring {
    const val ACCEPT = 85

    data class Candidate(val id: String, val titles: List<String>, val year: Int?, val popularity: Double = 0.0)

    fun score(title: String, year: Int?, candidate: Candidate): Int {
        val wanted = variants(title)
        val similarity = candidate.titles.filter { it.isNotBlank() }.maxOfOrNull { other ->
            variants(other).maxOf { theirs -> wanted.maxOf { ours -> similarity(ours, theirs) } }
        } ?: 0.0
        var score = similarity * 100
        score += when {
            year == null || candidate.year == null -> -4.0
            year == candidate.year -> 4.0
            kotlin.math.abs(year - candidate.year) == 1 -> 0.0
            else -> -25.0
        }
        return score.coerceIn(0.0, 100.0).toInt()
    }

    /** Best candidate and its score; ties go to the more popular title. */
    fun best(title: String, year: Int?, candidates: List<Candidate>): Pair<Candidate, Int>? =
        candidates.map { it to score(title, year, it) }
            .sortedWith(compareByDescending<Pair<Candidate, Int>> { it.second }.thenByDescending { it.first.popularity })
            .firstOrNull()

    private val articles = setOf("the", "a", "an", "der", "die", "das", "ein", "eine", "le", "la", "les", "l", "el", "los", "las", "il", "lo", "gli", "de", "het")

    private fun variants(text: String): List<String> {
        val normalized = FileNameParser.normalize(text)
        val words = normalized.split(' ')
        val withoutArticle = if (words.size > 1 && words.first() in articles) words.drop(1).joinToString(" ") else normalized
        val compact = normalized.replace(" ", "")
        return listOf(normalized, withoutArticle, compact).distinct().filter(String::isNotEmpty)
    }

    /** 1 − edit distance / longer length; 1.0 for equal strings. */
    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val distance = levenshtein(a, b)
        return 1.0 - distance.toDouble() / maxOf(a.length, b.length)
    }

    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            val swap = previous; previous = current; current = swap
        }
        return previous[b.length]
    }
}
