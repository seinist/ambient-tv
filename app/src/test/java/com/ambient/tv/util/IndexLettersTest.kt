package com.ambient.tv.util

import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IndexLettersTest {
    private val original = hanIndexFactory

    @After fun restore() {
        hanIndexFactory = original
    }

    @Test fun casedAlphabetsKeepOrFoldAccents() {
        assertEquals('A', indexLetter(" Äpfel", foldDiacritics = true, Locale.ROOT))
        assertEquals('Ä', indexLetter("Äpfel", foldDiacritics = false, Locale.ROOT))
        assertEquals('Е', indexLetter("ёлка", foldDiacritics = true, Locale.ROOT))
        assertEquals('П', indexLetter("первый канал", foldDiacritics = false, Locale.ROOT))
        assertEquals('Α', indexLetter("Άλφα", foldDiacritics = true, Locale.ROOT))
        assertEquals('Ł', indexLetter("łódź", foldDiacritics = true, Locale.ROOT))
        assertEquals('ß', indexLetter("ß", foldDiacritics = false, Locale.ROOT))
        assertEquals('I', indexLetter("ıstanbul", foldDiacritics = true, Locale.forLanguageTag("tr")))
    }

    @Test fun digitsSymbolsAndBlankTitles() {
        assertEquals('#', indexLetter("3sat", foldDiacritics = true, Locale.ROOT))
        assertEquals('#', indexLetter("~Title", foldDiacritics = false, Locale.ROOT))
        assertNull(indexLetter("   ", foldDiacritics = false, Locale.ROOT))
    }

    @Test fun hangulGroupsByInitialConsonant() {
        assertEquals('ㄱ', indexLetter("가족", foldDiacritics = false, Locale.ROOT))
        assertEquals('ㄱ', indexLetter("겨울", foldDiacritics = false, Locale.ROOT))
        assertEquals('ㄲ', indexLetter("꿈", foldDiacritics = false, Locale.ROOT))
        assertEquals('ㅎ', indexLetter("힘", foldDiacritics = false, Locale.ROOT))
        assertEquals('ㅇ', indexLetter("ㅇㅇ", foldDiacritics = false, Locale.ROOT))
    }

    @Test fun kanaGroupsByGojuonRowAcrossHiraganaAndKatakana() {
        assertEquals('か', indexLetter("がっこう", foldDiacritics = false, Locale.ROOT))
        assertEquals('か', indexLetter("カメラ", foldDiacritics = false, Locale.ROOT))
        assertEquals('あ', indexLetter("ぁ", foldDiacritics = false, Locale.ROOT))
        assertEquals('は', indexLetter("ポケット", foldDiacritics = false, Locale.ROOT))
        assertEquals('や', indexLetter("ニュース".drop(1), foldDiacritics = false, Locale.ROOT))
        assertEquals('わ', indexLetter("ン", foldDiacritics = false, Locale.ROOT))
        assertEquals('あ', indexLetter("ヴィラ", foldDiacritics = false, Locale.ROOT))
        assertEquals('か', indexLetter("ヶ月", foldDiacritics = false, Locale.ROOT))
    }

    @Test fun thaiSkipsLeadingVowelsAndArabicFoldsAlef() {
        assertEquals('พ', indexLetter("เพลง", foldDiacritics = false, Locale.ROOT))
        assertEquals('ข', indexLetter("ข่าว", foldDiacritics = false, Locale.ROOT))
        assertEquals('ا', indexLetter("أفلام", foldDiacritics = false, Locale.ROOT))
        assertEquals('ا', indexLetter("إذاعة", foldDiacritics = false, Locale.ROOT))
        assertEquals('ق', indexLetter("قناة", foldDiacritics = false, Locale.ROOT))
        assertEquals('क', indexLetter("कहानी", foldDiacritics = false, Locale.ROOT))
    }

    @Test fun hanUsesChineseReadingsOnlyInChineseUi() {
        hanIndexFactory = { locale -> HanIndex { text -> if (locale.script == "Hant") 'ㄏ' else if (text.startsWith("湖")) 'H' else 'Z' } }
        assertEquals(HAN_FALLBACK, indexLetter("湖南卫视", foldDiacritics = true, Locale.JAPANESE))
        assertEquals('H', indexLetter("湖南卫视", foldDiacritics = true, Locale.forLanguageTag("zh-Hans")))
        assertEquals('ㄏ', indexLetter("湖南衛視", foldDiacritics = true, Locale.forLanguageTag("zh-Hant")))
    }

    @Test fun missingPlatformIndexFallsBackToOneHanBucket() {
        hanIndexFactory = { error("no ICU") }
        assertEquals(HAN_FALLBACK, indexLetter("中文", foldDiacritics = true, Locale.forLanguageTag("zh-Hans")))
        hanIndexFactory = { HanIndex { null } }
        assertEquals(HAN_FALLBACK, indexLetter("中文", foldDiacritics = true, Locale.forLanguageTag("zh-Hans")))
    }

    @Test fun bucketOrderPutsSymbolsFirstAndUnreadHanLast() {
        val letters = listOf(HAN_FALLBACK, 'ㄱ', 'B', '#', 'А', 'か', null)
        assertEquals(listOf('#', 'B', 'А', 'か', 'ㄱ', HAN_FALLBACK, null), letters.sortedBy(::indexLetterOrder))
    }
}
