package com.example

import com.example.core.language.BanglishTransliterator
import com.example.core.language.KeyboardLayoutKind
import com.example.core.language.KeyboardLayouts
import com.example.core.language.LanguageDetector
import com.example.core.language.OfflineDictionaryEngine
import com.example.core.multimodal.SpeechAndTtsManager
import com.example.core.multimodal.VoiceCommand
import com.example.core.multimodal.VoiceCommandParser
import com.example.core.platform.KeyboardThemeId
import com.example.data.local.KeyboardPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FinalMasterDirectiveTest {

    @Test
    fun freshPreferencesMatchReferenceDefaults() {
        val prefs = KeyboardPreferences()
        assertEquals(KeyboardThemeId.SUNSET_HORIZON, prefs.themeId)
        assertTrue(prefs.showNumberRow)
        assertEquals(52, prefs.keyHeightDp)
        assertEquals(19, prefs.fontSizeSp)
        assertTrue(prefs.voiceEnabled)
        assertTrue(prefs.showTypingSpeedMeter)
    }

    @Test
    fun allMandatorySection4BanglaWordsTransliterateAccurately() {
        val expected = mapOf(
            "ami" to "আমি",
            "bangladesh" to "বাংলাদেশ",
            "bhalobasha" to "ভালোবাসা",
            "valobasha" to "ভালোবাসা",
            "swadhinota" to "স্বাধীনতা",
            "projukti" to "প্রযুক্তি",
            "computer" to "কম্পিউটার",
            "kompiutar" to "কম্পিউটার",
            "shikkha" to "শিক্ষা",
            "proyojon" to "প্রয়োজন",
            "byabostha" to "ব্যবস্থা",
            "bebostha" to "ব্যবস্থা",
            "proshno" to "প্রশ্ন",
            "juktakkhor" to "যুক্তাক্ষর"
        )
        expected.forEach { (latin, bangla) ->
            assertEquals(
                "Transliteration mismatch for '$latin'",
                bangla,
                BanglishTransliterator.transliterateWord(latin)
            )
        }
        assertEquals("আমি ভালো আছি", BanglishTransliterator.transliterateSentence("ami valo achi"))
    }

    @Test
    fun avroSuggestionsReturnPureBanglaScriptCandidates() {
        val engine = OfflineDictionaryEngine()
        val prefixes = listOf("ami", "val", "pro", "sho", "ban")
        prefixes.forEach { prefix ->
            val suggestions = engine.suggestForPrefix(prefix, KeyboardLayoutKind.BANGLA_PHONETIC, limit = 3)
            assertTrue("Expected non-empty suggestions for '$prefix'", suggestions.isNotEmpty())
            suggestions.forEach { cand ->
                val hasBangla = cand.any { it.code in 0x0980..0x09FF }
                assertTrue("Expected Bangla-script suggestion for '$prefix', got '$cand'", hasBangla)
            }
        }
    }

    @Test
    fun allNineLayoutsProvideValidRowsPairedNumbersAndCleanSpacebarLabels() {
        assertEquals(9, KeyboardLayoutKind.entries.size)
        KeyboardLayoutKind.entries.forEach { layout ->
            val rows = KeyboardLayouts.rowsForLayout(layout, isShifted = false, customBanglaCsv = "")
            assertTrue("Layout ${layout.name} should have at least 3 rows", rows.size >= 3)
            assertTrue("Layout ${layout.name} spacebarLabel should not be blank", layout.spacebarLabel.isNotBlank())
            assertFalse("Layout ${layout.name} spacebarLabel must not contain debug ms", layout.spacebarLabel.contains("ms"))
            val paired = KeyboardLayouts.numberRowForLayout(layout)
            assertEquals("Paired number row must have 10 digits for ${layout.name}", 10, paired.size)
            if (KeyboardLayouts.isBanglaLayout(layout)) {
                assertEquals("১", paired.first().first)
                assertEquals("1", paired.first().second)
            } else {
                assertEquals("1", paired.first().first)
                assertEquals("১", paired.first().second)
            }
        }
        assertEquals("English", KeyboardLayoutKind.ENGLISH_QWERTY.spacebarLabel)
        assertEquals("অভ্র", KeyboardLayoutKind.BANGLA_PHONETIC.spacebarLabel)
    }

    @Test
    fun secondaryHintsAdaptWhenNumberRowIsVisible() {
        assertEquals(
            "৳",
            KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.ENGLISH_QWERTY, "q", false, numberRowVisible = true)
        )
        assertEquals(
            "1",
            KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.ENGLISH_QWERTY, "q", false, numberRowVisible = false)
        )
        assertEquals(
            "@",
            KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.ENGLISH_QWERTY, "a", false, numberRowVisible = true)
        )
        assertEquals(
            "?",
            KeyboardLayouts.secondaryHintForKey(KeyboardLayoutKind.ENGLISH_QWERTY, "j", false, numberRowVisible = true)
        )
    }

    @Test
    fun languageDetectorDistinguishesBnMixedAndBanglish() {
        val bnMixed = LanguageDetector.detect("আমি বাংলা ও हिन्दी লিখছি")
        assertTrue(bnMixed.isMixedLanguage)
        assertEquals("bn-mixed", bnMixed.languageCode)

        val banglish = LanguageDetector.detect("swadhinota o projukti khub proyojon")
        assertEquals("bn-Latn", banglish.languageCode)
    }

    @Test
    fun voiceCommandParserHandlesNaturalHyphenatedCompoundAndHindiMixedCommands() {
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("বাংলায় লিখতে চাই"))
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("বাংলা keyboard চালু করো"))
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("কিবোর্ডটা বাংলা করে দাও"))
        assertEquals(VoiceCommand.SwitchBangla, VoiceCommandParser.parse("please বাংলা typing চালু করো"))
        assertEquals(VoiceCommand.SwitchEnglish, VoiceCommandParser.parse("Make the keyboard English"))
        assertEquals(VoiceCommand.SwitchEnglish, VoiceCommandParser.parse("English keyboard চালু করো"))

        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("আমি meeting-এ আছি"))
        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("মিটিংটা চালু কর"))
        assertEquals(
            VoiceCommand.OpenMeetingMode,
            VoiceCommandParser.parse("Meeting mode চালু করে English-এ translate করো")
        )

        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("এই ভিডিওটা বাংলায় করে দাও"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("ভিডিওর কথা বাংলায় বুঝিয়ে দাও"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("এই movie-টা বাংলায় translate করো"))
        assertEquals(VoiceCommand.StopListening, VoiceCommandParser.parse("শোনা বন্ধ কর"))

        assertEquals(VoiceCommand.OpenMeetingMode, VoiceCommandParser.parse("मीटिंग mode चालू करो"))
        assertEquals(VoiceCommand.OpenMovieMode, VoiceCommandParser.parse("movie ट्रांसलेट करो"))
        assertEquals(VoiceCommand.SwitchHindi, VoiceCommandParser.parse("हिंदी keyboard चालू करो"))

        // Narrative speech must NOT trigger accidental commands
        assertNull(VoiceCommandParser.parse("আমি movie translate করার কথা ভাবছিলাম"))
        assertNull(VoiceCommandParser.parse("আজকে মিটিং মোড নিয়ে একটা কথা বলছিলাম"))
    }

    @Test
    fun speechManagerInitializesAudioRouteSafelyAndReleasesCleanly() {
        val ctx = RuntimeEnvironment.getApplication()
        val manager = SpeechAndTtsManager(ctx)
        assertNotNull(manager.audioRouteState.value)
        assertEquals(SpeechAndTtsManager.AudioRouteKind.SPEAKER, manager.audioRouteState.value)
        manager.release()
    }
}
