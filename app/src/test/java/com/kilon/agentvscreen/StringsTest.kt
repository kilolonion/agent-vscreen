package com.kilon.agentvscreen

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.0.1-beta2: one text table with a column per language, named by S constants. */
class StringsTest {
    @After fun reset() { I18n.choice = I18n.Lang.ZH }

    @Test fun eachLanguageReadsItsOwnColumn() {
        I18n.choice = I18n.Lang.ZH
        assertEquals("设置", tr(S.app_settings))
        I18n.choice = I18n.Lang.EN
        assertEquals("Settings", tr(S.app_settings))
        I18n.choice = I18n.Lang.JA
        assertEquals("設定", tr(S.app_settings))
        I18n.choice = I18n.Lang.ES
        assertEquals("Ajustes", tr(S.app_settings))
        for ((lang, word) in listOf(I18n.Lang.ZH_HANT to "設定", I18n.Lang.KO to "설정", I18n.Lang.FR to "Paramètres", I18n.Lang.PT to "Configurações",
            I18n.Lang.RU to "Настройки", I18n.Lang.ID to "Setelan")) {
            I18n.choice = lang
            assertEquals(word, tr(S.app_settings))
        }
    }

    @Test fun everyLanguageOfTheAppIsAColumnAndTheOtherWayRound() {
        val langs = I18n.Lang.entries - I18n.Lang.AUTO
        assertEquals(langs.size, langs.map { Strings.column(it.key) }.filter { it >= 0 }.toSet().size)
        assertEquals(-1, Strings.column("xx"))
        assertTrue(langs.all { it.label.isNotEmpty() })
    }

    /** Indonesian has two codes ("in" on Android before 14), and Chinese two scripts that a locale may only hint at. */
    @Test fun followingTheSystemFindsTheColumn() {
        for ((tag, code) in listOf("id-ID" to "id", "zh-CN" to "zh", "zh-Hans-HK" to "zh", "zh-TW" to "zh-hant", "zh-HK" to "zh-hant", "zh-Hant" to "zh-hant",
            "zh-Hant-CN" to "zh-hant", "pt-PT" to "pt", "fr-CA" to "fr", "ko-KR" to "ko"))
            assertEquals(tag, code, I18n.codeOf(java.util.Locale.forLanguageTag(tag)))
        val old = java.util.Locale.getDefault()
        try {
            I18n.choice = I18n.Lang.AUTO
            for ((locale, word) in listOf(java.util.Locale("in", "ID") to "Setelan", java.util.Locale("zh", "TW") to "設定", java.util.Locale("de", "DE") to "Settings")) {
                java.util.Locale.setDefault(locale)
                assertEquals(word, tr(S.app_settings))
            }
        } finally { java.util.Locale.setDefault(old) }
    }

    /** What has no text of its own: English for most, Simplified Chinese for a reader of Traditional. */
    @Test fun theFallbackIsTheNearerOfTheTwo() {
        for ((lang, word) in listOf(I18n.Lang.RU to "Not in the table", I18n.Lang.ZH_HANT to "不在表里")) {
            I18n.choice = lang
            assertEquals(word, trPair("不在表里", "Not in the table"))
        }
    }

    @Test fun aReportReadsAnyLanguageBackIntoEnglish() {
        for (lang in I18n.Lang.entries - I18n.Lang.AUTO - I18n.Lang.EN) {
            I18n.choice = lang
            val said = tr(S.settings_check_for_updates)
            if (said.any { it.code > 127 }) assertEquals("Check for updates", Strings.toEnglish(said))
        }
    }

    @Test fun valuesFillInOrderAndLanguagesMayReorderThem() {
        I18n.choice = I18n.Lang.ZH
        assertEquals("在天气中操作了 3 步", tr(S.tasks_in, "天气", 3, steps(3)))
        I18n.choice = I18n.Lang.EN
        assertEquals("3 steps in Weather", tr(S.tasks_in, "Weather", 3, steps(3)))
        assertEquals("1 step", steps(1))
    }

    @Test fun agentRepliesStayChineseOrEnglish() {
        I18n.choice = I18n.Lang.JA
        assertEquals("Settings", I18n.with("en") { tr(S.app_settings) })
        assertEquals("设置", I18n.with("zh") { tr(S.app_settings) })
        assertEquals("Settings", I18n.with("en") { trPair("设置", "Settings") })
        // A data pair whose English is also a table text reads translated in Japanese.
        assertEquals("設定", trPair("设置", "Settings"))
        assertEquals("Not in the table", trPair("不在表里", "Not in the table"))
    }

    @Test fun fillLeavesOtherBracesAlone() {
        assertEquals("{x} a {5} {", Strings.fill("{x} {0} {5} {", arrayOf("a")))
        assertTrue(Strings.column("ja") > Strings.EN)
    }
}
