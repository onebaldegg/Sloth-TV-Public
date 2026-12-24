package com.example.livetv.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuideRedirectTest {
    private val plain = "http://example.com/xmltv.php".toHttpUrl()
    private val secure = "https://example.com/xmltv.php".toHttpUrl()

    @Test fun followsTheStepUpToHttps() {
        assertEquals("https://example.com/guide.xml", PlaylistRepository.secureRedirect(302, plain, "https://example.com/guide.xml")?.toString())
    }

    @Test fun refusesTheStepDownAndOtherReplies() {
        assertNull(PlaylistRepository.secureRedirect(302, secure, "http://example.com/guide.xml"))
        assertNull(PlaylistRepository.secureRedirect(200, plain, "https://example.com/guide.xml"))
        assertNull(PlaylistRepository.secureRedirect(302, plain, null))
        assertNull(PlaylistRepository.secureRedirect(302, plain, "/guide.xml"))
    }
}
