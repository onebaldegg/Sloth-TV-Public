package com.example.livetv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewOrderTest {

    private fun arrange(saved: String, items: String) =
        ViewOrder.arrange(saved.split(' '), items.split(' ')) { it }.joinToString(" ")

    @Test fun newChannelsAreSortedInNotPutAtTheBottom() {
        // ESPN was moved to the top; A&E and DISNEY are added later.
        assertEquals("ESPN A&E ABC CBS DISNEY FOX", arrange("ESPN ABC CBS FOX", "A&E ABC CBS DISNEY ESPN FOX"))
        // One that sorts after everything goes after the last unmoved channel.
        assertEquals("ESPN ABC CBS ZEE", arrange("ESPN ABC CBS", "ABC CBS ESPN ZEE"))
        // A channel moved to the bottom stays there.
        assertEquals("b c d e a", arrange("b c e a", "a b c d e"))
    }

    @Test fun movedOrderIsKeptAndGoneChannelsAreIgnored() {
        assertEquals("c a b", arrange("c a b gone", "a b c"))
        assertEquals("a b c", arrange("gone", "a b c"))
        assertEquals("a b c", arrange("a b c", "a b c"))
    }
}
