package com.linuxkiller9000.yank

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * His gallery showed a filename that was still HTML-escaped and full of right-to-left
 * marks. A title becomes a filename here, and it has to be readable.
 */
class FileNameTest {

    @Test
    fun hisActualBrokenNameBecomesSomethingReadable() {
        val broken = "&amp;#x200e;&amp;#x645;&amp;#x62d;&amp;#x645;&amp;#x62f; &amp;quot;heart&amp;quot;&amp;#x2764;&amp;#xfe0f;&amp;#x200d;"
        val name = Native.safeName(broken)
        println("NAME [$name]")
        assertFalse("entities must be decoded", name.contains("&amp;"))
        assertFalse("numeric entities must be decoded", name.contains("&#"))
        assertFalse("no right-to-left mark may survive", name.contains('\u200e'))
        assertFalse("no zero-width joiner may survive", name.contains('\u200d'))
        assertFalse("no variation selector may survive", name.contains('\ufe0f'))
        assertTrue("something readable must be left", name.length >= 2)
        // The letters are Arabic and must survive: the marks around them are what goes.
        assertTrue("the Arabic title must survive decoding: [$name]", name.contains("\u0645\u062d\u0645\u062f"))
        assertFalse("our own code must not introduce question marks: [$name]", name.contains("?"))
    }

    @Test
    fun aNormalTitleIsLeftAlone() {
        assertEquals("Slow Rivers - Night Drive", Native.safeName("Slow Rivers - Night Drive"))
    }

    @Test
    fun illegalPathCharactersAreReplaced() {
        assertEquals("a b c d", Native.safeName("a/b:c*d"))
    }

    @Test
    fun aTitleOfNothingButMarksFallsBack() {
        assertEquals("Yank download", Native.safeName("\u200e\u200e\u200d\ufe0f"))
    }

    @Test
    fun aVeryLongTitleIsCapped() {
        val name = Native.safeName("word ".repeat(60))
        assertTrue("the name must be capped: ${name.length}", name.length <= 90)
    }

    @Test
    fun aPlainAmpersandSurvivesAsOne() {
        assertEquals("Rock & Roll", Native.safeName("Rock &amp; Roll"))
    }
}
