package com.example.livetv.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NewGroupsTest {
    @Test fun firstLoadHasNothingNew() {
        val c = NewGroups.compare(null, setOf("News", "Sports"))
        assertEquals(emptySet<String>(), c.added)
        assertEquals(setOf("News", "Sports"), c.known)
    }

    @Test fun laterGroupIsNewOnce() {
        val first = NewGroups.compare(setOf("News"), setOf("News", "PPV"))
        assertEquals(setOf("PPV"), first.added)
        assertEquals(emptySet<String>(), NewGroups.compare(first.known, setOf("News", "PPV")).added)
    }

    @Test fun groupThatLeavesAndReturnsIsNotNew() {
        val gone = NewGroups.compare(setOf("News", "PPV"), setOf("News"))
        assertEquals(emptySet<String>(), NewGroups.compare(gone.known, setOf("News", "PPV")).added)
    }
}
