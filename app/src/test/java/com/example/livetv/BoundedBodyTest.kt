package com.example.livetv

import com.example.livetv.auth.Account
import com.example.livetv.auth.AccountType
import com.example.livetv.playback.BoundedBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class BoundedBodyTest {

    private fun body(bytes: ByteArray) = bytes.toResponseBody("video/mp2t".toMediaType())

    @Test fun aReplyWithinTheLimitIsRead() =
        assertEquals(1000, BoundedBody.bytes(body(ByteArray(1000)), 2000).size)

    @Test fun aReplyOverTheLimitIsRefused() {
        try { BoundedBody.bytes(body(ByteArray(5000)), 2000); fail("should refuse") } catch (e: IOException) { assertTrue(true) }
    }

    @Test fun aReplyThatDoesNotSayHowLongItIsIsStillStopped() {
        // a stream with no declared length: the reader must stop at the limit by itself
        val endless = object : okhttp3.ResponseBody() {
            override fun contentType() = null
            override fun contentLength() = -1L
            override fun source(): okio.BufferedSource = Buffer().apply { write(ByteArray(10_000)) }
        }
        try { BoundedBody.bytes(endless, 4000); fail("should refuse") } catch (e: IOException) { assertTrue(true) }
    }

    @Test fun anM3uKeyDoesNotContainTheAddress() {
        val url = "http://host.example/get.php?username=sam&password=secret1"
        val key = Account(AccountType.M3U, playlistUrl = url).key
        assertFalse(key.contains("secret1"))
        assertFalse(key.contains("host.example"))
        assertEquals(key, Account(AccountType.M3U, playlistUrl = url).key)     // stable between runs
    }

    @Test fun aCappedStreamStopsAtItsLimit() {
        val input = java.io.ByteArrayInputStream(ByteArray(10_000))
        val capped = BoundedBody.capped(input, 4000)
        try { capped.readBytes(); fail("should refuse") } catch (e: IOException) { assertTrue(true) }
        assertEquals(3000, BoundedBody.capped(java.io.ByteArrayInputStream(ByteArray(3000)), 4000).readBytes().size)
    }
}
