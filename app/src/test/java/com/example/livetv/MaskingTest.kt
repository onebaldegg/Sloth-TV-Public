package com.example.livetv

import com.example.livetv.data.Masking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class MaskingTest {

    private val dots = "\u2022\u2022\u2022\u2022"

    @Test fun queryLoginIsHidden() {
        val shown = Masking.address("http://host.example:8080/get.php?username=sam&password=secret1&type=m3u_plus")
        assertEquals("http://host.example:8080/get.php?username=$dots&password=$dots&type=m3u_plus", shown)
        assertFalse(shown.contains("secret1"))
    }

    @Test fun pathLoginIsHidden() =
        assertEquals("http://host.example/live/$dots/$dots/12.m3u8", Masking.address("http://host.example/live/sam/pw/12.m3u8"))

    @Test fun userInfoIsHidden() =
        assertEquals("http://$dots@host.example/list.m3u", Masking.address("http://sam:pw@host.example/list.m3u"))

    @Test fun addressesWithoutALoginAreUnchanged() =
        assertEquals("https://epg.example/guide.xml.gz", Masking.address("https://epg.example/guide.xml.gz"))

    @Test fun tokenParametersAreHiddenWhateverTheirCase() =
        assertEquals("http://h/x?Token=$dots&a=1", Masking.address("http://h/x?Token=abc123&a=1"))

    @Test fun userNamesShowTwoLetters() {
        assertEquals("sa$dots", Masking.username("samwise"))
        assertEquals(dots, Masking.username("ab"))
    }

    @Test fun moreLoginFormsAreHidden() {
        assertEquals("http://h/$dots/$dots/123.ts", Masking.address("http://h/sam/pw/123.ts"))
        assertEquals("http://h/hls/$dots/$dots/9.m3u8", Masking.address("http://h/hls/sam/pw/9.m3u8"))
        assertEquals("http://h/get?u=$dots&p=$dots&n=3", Masking.address("http://h/get?u=sam&p=pw&n=3"))
        assertEquals("http://h/x?login=$dots&access_token=$dots", Masking.address("http://h/x?login=a&access_token=b"))
    }
}
