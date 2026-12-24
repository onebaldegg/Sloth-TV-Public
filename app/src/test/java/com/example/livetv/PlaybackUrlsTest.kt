package com.example.livetv

import com.example.livetv.playback.PlaybackUrls
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackUrlsTest {
    @Test fun webAndStreamAddressesPass() {
        for (u in listOf("http://h/x.m3u8", "HTTPS://h/x", " https://h/x", "rtsp://h/x", "udp://@239.1.1.1:1234"))
            assertTrue(u, PlaybackUrls.allowed(u, recording = false))
    }

    @Test fun filesAndOtherAppsAreRefused() {
        for (u in listOf("file:///sdcard/x.ts", "FILE:///x", "content://media/x", "android.resource://a/1", "asset:///x", "data:text/plain,x",
            "rawresource:///1", "/sdcard/x.ts", "sdcard/x.ts", "", "foo/bar:file:///x", "ftp://h/x"))
            assertFalse(u, PlaybackUrls.allowed(u, recording = false))
    }

    @Test fun onlyARecordingMayBeAFile() {
        assertTrue(PlaybackUrls.allowed("file:///storage/x.ts", recording = true))
        assertFalse(PlaybackUrls.allowed("content://x", recording = true))
        assertFalse(PlaybackUrls.allowed("/sdcard/x.ts", recording = true))
    }
}
