package org.readaloud.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LanguageTagsTest {

    @Test
    fun normalisesThreeLetterCodes() {
        assertEquals("de", LanguageTags.normalize("deu")?.tag)
        assertEquals("de", LanguageTags.normalize("ger")?.tag)
        assertEquals("en", LanguageTags.normalize("eng")?.tag)
        assertEquals("fr", LanguageTags.normalize("fra")?.tag)
        assertEquals("fr", LanguageTags.normalize("fre")?.tag)
        assertEquals("ru", LanguageTags.normalize("rus")?.tag)
        assertEquals("pl", LanguageTags.normalize("pol")?.tag)
    }

    @Test
    fun normalisesEnglishDisplayNames() {
        // LibriVox returns language as an English display name, not a code.
        assertEquals("de", LanguageTags.normalize("German")?.tag)
        assertEquals("en", LanguageTags.normalize("English")?.tag)
        assertEquals("fr", LanguageTags.normalize("French")?.tag)
        assertEquals("ru", LanguageTags.normalize("Russian")?.tag)
        assertEquals("ja", LanguageTags.normalize("Japanese")?.tag)
        assertEquals("es", LanguageTags.normalize("Spanish")?.tag)
    }

    @Test
    fun twoLetterCodesPassThrough() {
        assertEquals("de", LanguageTags.normalize("de")?.tag)
        assertEquals("en", LanguageTags.normalize("EN")?.tag)
    }

    @Test
    fun preservesRegionalAndScriptSubtags() {
        assertEquals("en-US", LanguageTags.normalize("en-US")?.tag)
        assertEquals("zh-Hant", LanguageTags.normalize("zh-Hant")?.tag)
    }

    @Test
    fun retainsTheSourceNativeValue() {
        // Server-side filters use the native value, client-side uses the tag.
        assertEquals("German", LanguageTags.normalize("German")?.native)
        assertEquals("deu", LanguageTags.normalize("deu")?.native)
    }

    @Test
    fun unknownAndNonLanguageValuesAreNull() {
        assertNull(LanguageTags.normalize("Klingon"))
        assertNull(LanguageTags.normalize(null))
        assertNull(LanguageTags.normalize(""))
        assertNull(LanguageTags.normalize("   "))
        // "Multilingual" is explicitly not a single language.
        assertNull(LanguageTags.normalize("Multilingual"))
    }

    @Test
    fun displayNameIsResolvedForKnownTags() {
        assertNotNull(LanguageTags.displayName("de"))
        assertNotNull(LanguageTags.displayName("en"))
        assertNull(LanguageTags.displayName(null))
        assertNull(LanguageTags.displayName(""))
    }

    @Test
    fun narrationTypeFromStoredIsLenient() {
        assertEquals(NarrationType.HUMAN, NarrationType.fromStored("HUMAN"))
        assertEquals(NarrationType.SYNTHETIC, NarrationType.fromStored("SYNTHETIC"))
        assertEquals(NarrationType.UNKNOWN, NarrationType.fromStored("UNKNOWN"))
        assertEquals(NarrationType.UNKNOWN, NarrationType.fromStored(null))
        assertEquals(NarrationType.UNKNOWN, NarrationType.fromStored("nonsense"))
    }
}