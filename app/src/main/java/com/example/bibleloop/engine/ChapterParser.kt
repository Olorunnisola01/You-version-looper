package com.example.bibleloop.engine

import java.util.Locale

/** A parsed Bible reference such as "Psalms 23" or "1 Corinthians 13:4". */
data class ChapterRef(val book: String, val chapter: Int, val verse: Int? = null) {
    fun label(): String = if (verse != null) "$book $chapter:$verse" else "$book $chapter"
}

/**
 * Pulls a book name and chapter number out of the free-form track titles that
 * YouVersion publishes in its media session, e.g. "Psalm 23", "Psalms 23:1",
 * "1 Corinthians 13", "Romans 8 - NIV", "II Kings 2", "Romans: Chapter 8".
 * Book names may be in any language (Unicode letters).
 */
object ChapterParser {

    private val REFERENCE = Regex(
        "(?:^|(?<=[^\\p{L}\\d]))" +                         // start of text or after a non-letter/digit
            "(?:([1-3])\\s*|((?-i:III|II|I))\\s+)?" +       // optional book number: 1 / 2 / 3 or I / II / III
            "(\\p{L}[\\p{L}'’.]*(?:\\s+\\p{L}[\\p{L}'’.]*){0,3}?)" + // book name, up to 4 words
            "(?:\\s*[,:\\-–]?\\s*(?:chapter|chap|ch)\\.?)?" +   // optional "Chapter" / "Ch."
            "\\s+(\\d{1,3})" +                                  // chapter
            "(?:\\s*[:.]\\s*(\\d{1,3}))?" +                     // optional :verse
            "(?!\\d)",
        RegexOption.IGNORE_CASE
    )

    private val NOT_BOOKS = setOf(
        "chapter", "chap", "ch", "track", "episode", "part", "audio", "verse", "day", "page"
    )

    private val ALIASES = mapOf(
        "psalm" to "psalms",
        "ps" to "psalms",
        "song of songs" to "song of solomon",
        "revelations" to "revelation",
    )

    fun parse(text: String?): ChapterRef? {
        if (text.isNullOrBlank()) return null
        for (m in REFERENCE.findAll(text)) {
            val number = m.groups[1]?.value ?: m.groups[2]?.value?.let { romanToNumber(it) }
            val core = m.groups[3]?.value?.trim()?.trimEnd('.')?.trim() ?: continue
            if (core.isEmpty()) continue
            if (bookKey(core) in NOT_BOOKS) continue
            val chapter = m.groups[4]?.value?.toIntOrNull() ?: continue
            if (chapter !in 1..150) continue
            val verse = m.groups[5]?.value?.toIntOrNull()
            val book = if (number != null) "$number $core" else core
            return ChapterRef(book, chapter, verse)
        }
        return null
    }

    /** Returns the first reference found in the given candidate strings, in order. */
    fun parseFirst(vararg texts: String?): ChapterRef? {
        for (t in texts) {
            val ref = parse(t)
            if (ref != null) return ref
        }
        return null
    }

    /** Normalised comparison key: "Psalm" == "psalms", "II Kings" == "2 kings", "1Cor." == "1 cor". */
    fun bookKey(raw: String): String {
        var s = raw.lowercase(Locale.ROOT)
            .replace('’', '\'')
            .replace(".", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        s = s.replace(Regex("^(iii|ii|i) ")) { m ->
            when (m.groupValues[1]) {
                "iii" -> "3 "
                "ii" -> "2 "
                else -> "1 "
            }
        }
        s = s.replace(Regex("^(first|second|third) ")) { m ->
            when (m.groupValues[1]) {
                "first" -> "1 "
                "second" -> "2 "
                else -> "3 "
            }
        }
        s = s.replace(Regex("^([1-3])(?=\\p{L})"), "\$1 ")
        val numberPrefix = Regex("^([1-3]) (.*)$").find(s)
        return if (numberPrefix != null) {
            val rest = numberPrefix.groupValues[2]
            numberPrefix.groupValues[1] + " " + (ALIASES[rest] ?: rest)
        } else {
            ALIASES[s] ?: s
        }
    }

    /**
     * True when two book names refer to the same book. Tolerates extra leading words
     * (e.g. "NIV Romans" vs "Romans") but never treats "1 John" as "John".
     */
    fun booksMatch(a: String, b: String): Boolean {
        val ka = bookKey(a)
        val kb = bookKey(b)
        if (ka.isEmpty() || kb.isEmpty()) return false
        if (ka == kb) return true
        val (longer, shorter) = if (ka.length >= kb.length) ka to kb else kb to ka
        if (!longer.endsWith(" $shorter")) return false
        val extra = longer.removeSuffix(" $shorter").trim()
        return !extra.matches(Regex("[1-3]"))
    }

    private fun romanToNumber(roman: String): String = when (roman) {
        "III" -> "3"
        "II" -> "2"
        else -> "1"
    }
}
