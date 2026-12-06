package com.ambient.tv.util

import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Alphabet-rail bucket for a title in any script.
 *
 * Latin, Greek, Cyrillic and other cased alphabets keep one bucket per (optionally
 * accent-folded) capital letter. Scripts whose first character is not a useful bucket on
 * its own are grouped the way native indexes do it:
 * - Hangul syllables by their initial consonant (가/각/깨 → ㄱ),
 * - Japanese kana by gojūon row (が/カ/か → か),
 * - Thai by the first consonant (leading vowels เ แ โ ใ ไ are skipped),
 * - Arabic alef variants under ا,
 * - Han characters by Pinyin (Simplified Chinese UI) or Zhuyin (Traditional Chinese UI)
 *   when the platform collation provides it, otherwise in one shared 漢 bucket.
 * Digits and symbols stay in '#'. Blank titles have no bucket.
 */
fun indexLetter(title: String, foldDiacritics: Boolean, locale: Locale = Locale.getDefault()): Char? {
    val start = title.indexOfFirst { !it.isWhitespace() }
    if (start < 0) return null
    var codePoint = title.codePointAt(start)
    if (!Character.isLetter(codePoint)) return '#'
    var script = Character.UnicodeScript.of(codePoint)
    if (script == Character.UnicodeScript.THAI) {
        var offset = start
        while (codePoint in THAI_LEADING_VOWELS) {
            offset += Character.charCount(codePoint)
            if (offset >= title.length) return '#'
            codePoint = title.codePointAt(offset)
        }
        if (!Character.isLetter(codePoint)) return '#'
        script = Character.UnicodeScript.of(codePoint)
    }
    return when (script) {
        Character.UnicodeScript.HANGUL -> hangulInitial(codePoint)
        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> kanaRow(codePoint)
        Character.UnicodeScript.HAN -> hanBucket(title.substring(start), locale)
        Character.UnicodeScript.ARABIC -> arabicLetter(codePoint)
        else -> casedLetter(codePoint, foldDiacritics)
    }
}

/** Order of buckets in an ascending rail; '#' first, then by script block and letter. */
fun indexLetterOrder(letter: Char?): Int = when (letter) {
    null -> Int.MAX_VALUE
    '#' -> -1
    HAN_FALLBACK -> 0x10FFFF
    else -> letter.code
}

internal const val HAN_FALLBACK = '漢'

private val THAI_LEADING_VOWELS = 0x0E40..0x0E44

private fun casedLetter(codePoint: Int, foldDiacritics: Boolean): Char {
    val text = String(Character.toChars(codePoint))
    val base = if (foldDiacritics) {
        Normalizer.normalize(text, Normalizer.Form.NFD).firstOrNull { it.isLetter() } ?: text[0]
    } else {
        text[0]
    }
    // Only single-character upper forms are buckets (ß stays ß instead of becoming "SS").
    return base.uppercase(Locale.ROOT).singleOrNull() ?: base
}

/** Hangul compatibility jamo for the 19 initial consonants of precomposed syllables. */
private const val HANGUL_INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"

private fun hangulInitial(codePoint: Int): Char {
    if (codePoint in 0xAC00..0xD7A3) return HANGUL_INITIALS[(codePoint - 0xAC00) / (21 * 28)]
    // Compatibility jamo and conjoining initials are already letters of the index.
    if (codePoint in 0x3131..0x314E) return codePoint.toChar()
    if (codePoint in 0x1100..0x1112) return HANGUL_INITIALS[codePoint - 0x1100]
    return codePoint.toChar().takeIf { Character.charCount(codePoint) == 1 } ?: '#'
}

/** Gojūon row heads, with the last hiragana of each row. Katakana is folded to hiragana. */
private val KANA_ROWS = listOf(
    'あ' to 'お', 'か' to 'ご', 'さ' to 'ぞ', 'た' to 'ど', 'な' to 'の',
    'は' to 'ぽ', 'ま' to 'も', 'や' to 'よ', 'ら' to 'ろ', 'わ' to 'ん',
)

private fun kanaRow(codePoint: Int): Char {
    var c = codePoint
    if (c in 0x30A1..0x30F6) c -= 0x60 // Katakana → Hiragana
    if (c == 0x30F7 || c == 0x30F8) return 'わ' // ヷ ヸ
    if (c == 0x30F9 || c == 0x30FA) return 'わ' // ヹ ヺ
    if (c == 0x3094) return 'あ' // ヴ/ゔ (vu) sorts with u
    if (c == 0x3095 || c == 0x3096) return 'か' // ヵ/ゕ ヶ/ゖ (small ka/ke)
    if (c in 0x31F0..0x31FF) { // Small katakana extensions (Ainu)
        return when (c) {
            0x31F0 -> 'か'
            0x31F1, 0x31F2 -> 'さ'
            0x31F3, 0x31F4 -> 'た'
            0x31F5 -> 'な'
            in 0x31F6..0x31F9 -> 'は'
            0x31FA -> 'ま'
            else -> 'ら'
        }
    }
    for ((head, last) in KANA_ROWS) if (c in head.code - 1..last.code) return head
    return '#'
}

private fun arabicLetter(codePoint: Int): Char = when (codePoint) {
    0x0622, 0x0623, 0x0625, 0x0671 -> 'ا' // آ أ إ ٱ
    0x0649 -> 'ي' // ى
    else -> if (Character.charCount(codePoint) == 1) codePoint.toChar() else '#'
}

/** Platform alphabetic index (ICU) for Han readings; absent on plain JVM tests. */
fun interface HanIndex {
    fun bucket(text: String): Char?
}

private val hanIndexes = ConcurrentHashMap<String, HanIndex>()

/** Tests may replace the platform index; production builds it lazily from ICU. */
@Volatile
internal var hanIndexFactory: (Locale) -> HanIndex = ::platformHanIndex
    set(value) {
        field = value
        hanIndexes.clear()
    }

private fun hanBucket(text: String, locale: Locale): Char {
    if (locale.language != "zh") return HAN_FALLBACK
    val key = locale.toLanguageTag()
    val index = hanIndexes.getOrPut(key) {
        runCatching { hanIndexFactory(locale) }.getOrElse { HanIndex { null } }
    }
    return runCatching { index.bucket(text) }.getOrNull() ?: HAN_FALLBACK
}

private fun traditionalChinese(locale: Locale): Boolean =
    locale.script == "Hant" || (locale.script.isEmpty() && locale.country in setOf("TW", "HK", "MO"))

private fun platformHanIndex(locale: Locale): HanIndex {
    // Pinyin for Simplified Chinese, Zhuyin (Bopomofo) for Traditional Chinese.
    val collation = if (traditionalChinese(locale)) "zh-Hant-TW-u-co-zhuyin" else "zh-Hans-CN-u-co-pinyin"
    val index = android.icu.text.AlphabeticIndex<String>(Locale.forLanguageTag(collation))
        .buildImmutableIndex()
    return HanIndex { text ->
        val bucket = index.getBucket(index.getBucketIndex(text))
        bucket.label.singleOrNull()?.takeIf {
            bucket.labelType == android.icu.text.AlphabeticIndex.Bucket.LabelType.NORMAL && it.isLetter()
        }?.uppercaseChar()
    }
}
