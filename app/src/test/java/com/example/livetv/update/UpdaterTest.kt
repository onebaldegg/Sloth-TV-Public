package com.example.livetv.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdaterTest {
    @Test fun readsTheBuildNumberFromAReleaseTag() {
        assertEquals(5L, Updater.buildOfTag("build-5"))
        assertEquals(120L, Updater.buildOfTag("build-120"))
    }

    @Test fun ignoresOtherTags() {
        for (tag in listOf("v1.0.0", "build-", "build-5-beta", "", "build-99999999999999999999")) assertNull(Updater.buildOfTag(tag))
    }
}
