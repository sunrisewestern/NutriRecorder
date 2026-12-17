package com.nutrirecorder.app.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class VoiceCorrectorTest {
    // ICU isn't on the JVM test classpath: the pinyin of the characters these tests use.
    private val pinyin = mapOf(
        '燕' to "yàn", '艳' to "yàn", '宴' to "yàn", '眼' to "yǎn", '麦' to "mài", '粥' to "zhōu", '周' to "zhōu",
        '我' to "wǒ", '早' to "zǎo", '上' to "shàng", '吃' to "chī", '了' to "le", '鸡' to "jī", '肌' to "jī",
        '肉' to "ròu", '想' to "xiǎng", '增' to "zēng", '米' to "mǐ", '饭' to "fàn", '范' to "fàn", '牛' to "niú",
        '刘' to "liú", '拉' to "lā", '面' to "miàn", '和' to "hé", '河' to "hé", '鲜' to "xiān", '奶' to "nǎi",
        '开' to "kāi", '心' to "xīn", '果' to "guǒ", '过' to "guò", '一' to "yī", '天' to "tiān",
    )

    private fun corrector(vararg terms: String) = VoiceCorrector(terms.toList()) { pinyin[it] }

    @Test fun chineseHomophoneBecomesTheDictionaryWord() {
        val r = corrector("燕麦粥").correct("我早上吃了艳麦粥")
        assertEquals("我早上吃了燕麦粥", r.text)
        assertEquals(listOf(VoiceCorrector.Fix("艳麦粥", "燕麦粥")), r.fixes)
    }

    @Test fun threeCharacterWordsNeedTheSameTones() {
        assertEquals("我早上吃了眼麦粥", corrector("燕麦粥").correct("我早上吃了眼麦粥").text)
        // 开心过 (guò) is not 开心果 (guǒ).
        assertEquals("开心过了一天", corrector("开心果").correct("开心过了一天").text)
    }

    @Test fun twoCharacterWordsAreLeftToTheRecognizer() {
        // 肌肉 sounds exactly like 鸡肉, and is the right word here.
        assertEquals("我想增肌肉", corrector("鸡肉").correct("我想增肌肉").text)
        assertEquals("吃了米范", corrector("米饭").correct("吃了米范").text)
    }

    @Test fun accentMergesOnlyForLongWords() {
        // n/l: 刘 (liú) for 牛 (niú) in a four-character word…
        assertEquals("牛肉拉面", corrector("牛肉拉面").correct("刘肉拉面").text)
        // …but not in a three-character one, where it would be a guess.
        assertEquals("刘肉面", corrector("牛肉面").correct("刘肉面").text)
    }

    @Test fun rightWordsStayAndLongestWins() {
        val r = corrector("燕麦", "燕麦粥").correct("燕麦粥和燕麦")
        assertEquals("燕麦粥和燕麦", r.text)
        assertTrue(r.fixes.isEmpty())
    }

    @Test fun neverCutsIntoADictionaryWord() {
        // 和鲜牛 sounds like 河鲜牛, but 鲜牛奶 is already right.
        assertEquals("和鲜牛奶", corrector("鲜牛奶", "河鲜牛").correct("和鲜牛奶").text)
    }

    @Test fun aFixMayContainAShorterDictionaryWord() {
        // 燕麦 is right, but 燕麦周 is the dish misheard.
        val r = corrector("燕麦", "燕麦粥").correct("我吃了燕麦周")
        assertEquals("我吃了燕麦粥", r.text)
        assertEquals(listOf(VoiceCorrector.Fix("燕麦周", "燕麦粥")), r.fixes)
    }

    @Test fun termsWithSymbolsAreNotRewrittenInto() {
        assertEquals("2 milk please", corrector("2% milk").correct("2 milk please").text)
    }

    @Test fun twoWordsThatSoundAlikeAreNotGuessed() {
        val c = corrector("燕麦粥", "艳麦粥", "燕麦")
        assertEquals("艳麦粥", c.correct("艳麦粥").text)
        // Ambiguous as a whole: not rewritten piece by piece either.
        assertEquals("宴麦周", c.correct("宴麦周").text)
    }

    @Test fun latinSpacingAndAccents() {
        val r = corrector("Oatmeal", "Açaí bowl").correct("I had oat meal and an acai bowl")
        assertEquals("I had oatmeal and an açaí bowl", r.text)
        assertEquals(2, r.fixes.size)
        // A sentence start keeps its capital.
        assertEquals("Oatmeal with honey", corrector("oatmeal").correct("Oat meal with honey").text)
    }

    @Test fun commonWordsAreNotTurnedIntoFoods() {
        val text = "I had a great run, walked to work, she can eat, I will be there, edamame at my desk, ice cream and tomato paste"
        val r = corrector("Yogurt", "Turkey", "Chicken", "Butter", "edamame", "Rice", "Pasta").correct(text)
        assertEquals(text, r.text)
        assertTrue(r.fixes.isEmpty())
    }

    @Test fun punctuationKeepsWordsApart() {
        assertEquals("oat. Meal", corrector("oatmeal").correct("oat. Meal").text)
    }

    @Test fun mixedChineseAndEnglish() {
        assertEquals("燕麦粥 and greek yogurt", corrector("燕麦粥", "Greek yogurt").correct("艳麦粥 and greek-yogurt").text)
    }

    @Test fun pinyinHelpers() {
        assertEquals("yan4", VoiceCorrector.toned("yàn"))
        assertEquals("yan4", VoiceCorrector.toned("yan4"))
        assertEquals("le5", VoiceCorrector.toned("le"))
        assertEquals("lv4", VoiceCorrector.toned("lǜ"))
        assertEquals("lu4", VoiceCorrector.toned("lù"))
        assertEquals("zan", VoiceCorrector.fuzzy("zhang"))
        assertEquals("lin", VoiceCorrector.fuzzy("ning"))
    }
}

class VoiceTextTest {
    @Test fun appendsWithTheRightGlue() {
        assertEquals("hi", VoiceText.append("", " hi "))
        assertEquals("two eggs and toast", VoiceText.append("two eggs", "and toast"))
        assertEquals("eggs toast", VoiceText.append("eggs ", "toast"))
        assertEquals("我吃了燕麦粥", VoiceText.append("我吃了", "燕麦粥"))
        assertEquals("我吃了燕麦粥 and toast", VoiceText.append("我吃了燕麦粥", "and toast"))
        assertEquals("两个鸡蛋。还有", VoiceText.append("两个鸡蛋。", "还有"))
        assertEquals("eggs", VoiceText.append("eggs", "  "))
    }

    @Test fun fixesNote() {
        assertEquals(null, VoiceText.fixesNote(emptyList()))
        assertEquals("Fixed: 眼麦粥 → 燕麦粥, oat meal → oatmeal", VoiceText.fixesNote(listOf(VoiceCorrector.Fix("眼麦粥", "燕麦粥"), VoiceCorrector.Fix("oat meal", "oatmeal"))))
    }
}

class VoiceSettingsTest {
    @Test fun ownWordsSplitOnLinesAndCommas() {
        assertEquals(listOf("螺蛳粉", "Skyr", "燕麦", "牛奶"), VoiceSettings.splitWords("螺蛳粉\nSkyr, Skyr\n  \n燕麦、牛奶"))
    }

    @Test fun autoLanguageFollowsThePhone() {
        fun tag(vararg locales: String) = VoiceLanguage.autoTag(locales.map(Locale::forLanguageTag))
        assertEquals("zh-TW", tag("fr-FR", "zh-TW"))
        assertEquals("zh-CN", tag("zh-Hans-CN"))
        assertEquals("en-US", tag("en-CA", "zh-CN"))
        assertEquals("en-US", tag("de-DE"))
        assertEquals("zh-CN", VoiceLanguage.CHINESE.primaryTag(listOf(Locale.US)))
    }

    @Test fun autoSwitchesBetweenEnglishAndThePhonesChinese() {
        val taiwan = listOf(Locale.forLanguageTag("zh-TW"))
        assertEquals("zh-TW", VoiceLanguage.AUTO.primaryTag(taiwan))
        assertEquals(listOf("en-US"), VoiceLanguage.AUTO.alsoTags(taiwan))
        assertEquals(listOf("en-US", "zh-TW"), VoiceLanguage.offlineTags(taiwan))
        assertEquals("zh-TW", VoiceLanguage.CHINESE.primaryTag(taiwan))
        assertEquals(listOf("zh-CN"), VoiceLanguage.AUTO.alsoTags(listOf(Locale.US)))
        assertEquals(emptyList<String>(), VoiceLanguage.CHINESE.alsoTags(listOf(Locale.US)))
    }

    @Test fun languagesMatchAcrossTagStyles() {
        assertTrue(OfflineSpeech.sameLanguage("cmn-Hans-CN", "zh-CN"))
        assertFalse(OfflineSpeech.sameLanguage("cmn-Hant-TW", "zh-CN"))
        assertTrue(OfflineSpeech.sameLanguage("en-GB", "en-US"))
        assertFalse(OfflineSpeech.sameLanguage("en-US", "zh-CN"))
    }

    @Test fun dictionaryNamesAreCleaned() {
        assertEquals(listOf("Greek yogurt", "燕麦粥"), VoiceDictionary.clean(listOf("Greek yogurt (Fage)", "greek yogurt", "x", "燕麦粥（自制）")))
    }
}
