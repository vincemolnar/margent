package app.margent.core.lang

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LanguagesTest {
    @Test
    fun baseAcceptsTagsAndOldBareValues() {
        assertEquals("de", Languages.base("de-AT"))
        assertEquals("hu", Languages.base("hu"))
        assertEquals("zh", Languages.base("zh_CN"))
    }

    @Test
    fun bareLanguagesNormalizeToTheirFirstListedTag() {
        assertEquals("hu-HU", Languages.normalize("hu"))
        assertEquals("en-US", Languages.normalize("en"))
        assertEquals("de-AT", Languages.normalize("de_AT"))
        assertEquals("sv", Languages.normalize("sv"))
        assertEquals(Languages.MAJOR.size, Languages.choices("hu").size)
    }

    @Test
    fun namesInEnglishAndInTheLanguageItself() {
        assertEquals("German (Austria)", Languages.englishName("de-AT"))
        assertEquals("Deutsch (Österreich)", Languages.nativeName("de-AT"))
        assertEquals("Magyar (Magyarország)", Languages.nativeName("hu-HU"))
    }

    @Test
    fun choicesAreSortedAndKeepTheCurrentLanguage() {
        val c = Languages.choices(null)
        assertEquals(c.sortedBy { Languages.englishName(it) }, c)
        assertTrue("sv-SE" in Languages.choices("sv-SE"))
        assertEquals(Languages.MAJOR.size, Languages.choices("de-DE").size)
    }
}
