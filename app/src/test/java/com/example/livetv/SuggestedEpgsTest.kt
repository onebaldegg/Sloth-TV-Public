package com.example.livetv

import com.example.livetv.data.SuggestedEpgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuggestedEpgsTest {

    @Test fun suggestedSourcesNeedNoLoginAndAreSecure() {
        for (s in SuggestedEpgs.all) {
            assertTrue(s.url, s.url.startsWith("https://"))
            assertTrue(s.url, !s.url.contains('?') && !s.url.contains('@'))     // no login can be in a built-in address
            assertTrue(s.url, s.url.endsWith(".xml") || s.url.endsWith(".xml.gz"))
        }
    }

    @Test fun onlyMissingOnesAreOffered() {
        val first = SuggestedEpgs.all.first().url
        assertEquals(SuggestedEpgs.all.size - 1, SuggestedEpgs.missingFor(listOf(first, "https://other.example/x.xml")).size)
        assertTrue(SuggestedEpgs.missingFor(SuggestedEpgs.all.map { it.url }).isEmpty())
    }
}
