package com.example.livetv

import com.example.livetv.model.withoutLiveTag
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTagTest {
    @Test fun onlyTheRaisedLiveIsRemoved() {
        assertEquals("Nightline", withoutLiveTag("Nightline \u1D38\u2071\u1D5B\u1D49"))
        assertEquals("Nightline", withoutLiveTag("Nightline \u1D38\u1DA6\u1D5B\u1D49"))
        assertEquals("Jimmy Kimmel Live!", withoutLiveTag("Jimmy Kimmel Live!"))
        assertEquals("Nightline \u1D3A\u1D49\u02B7", withoutLiveTag("Nightline \u1D3A\u1D49\u02B7"))
    }
}
