package com.example.livetv

import com.example.livetv.data.PinGuard
import com.example.livetv.data.PinHash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PinTest {

    @Test fun aNewPinIsSaltedAndVerifies() {
        val a = PinHash.make("1234"); val b = PinHash.make("1234")
        assertNotEquals(a, b)                       // a different salt each time
        assertTrue(PinHash.verify("1234", a)); assertTrue(PinHash.verify("1234", b))
        assertFalse(PinHash.verify("1235", a))
        assertFalse(a.contains("1234"))
    }

    @Test fun aPinSavedByAnEarlierVersionStillWorksAndIsRecognisedAsOld() {
        val old = PinHash.legacy("4321")
        assertTrue(PinHash.isLegacy(old)); assertTrue(PinHash.verify("4321", old)); assertFalse(PinHash.verify("0000", old))
        assertFalse(PinHash.isLegacy(PinHash.make("4321")))
    }

    @Test fun garbageNeverVerifies() {
        assertFalse(PinHash.verify("1234", "")); assertFalse(PinHash.verify("1234", "v2:zz:zz")); assertFalse(PinHash.verify("1234", "v2:abcd"))
    }

    @Test fun waitsGrowAfterFiveWrongTriesAndStopAtFifteenMinutes() {
        for (n in 0..4) assertEquals(0L, PinGuard.waitAfter(n))
        assertEquals(30_000L, PinGuard.waitAfter(5)); assertEquals(60_000L, PinGuard.waitAfter(6))
        assertEquals(120_000L, PinGuard.waitAfter(7)); assertEquals(240_000L, PinGuard.waitAfter(8))
        assertEquals(PinGuard.MAX_WAIT_MS, PinGuard.waitAfter(40))
    }

    @Test fun aWaitRunsOnTheDevicesRunningTimeAndSurvivesARestart() {
        assertEquals(20_000L, PinGuard.left(30_000L, 100_000L, 4, 110_000L, 4))
        assertEquals(0L, PinGuard.left(30_000L, 100_000L, 4, 130_000L, 4))
        assertEquals(25_000L, PinGuard.left(30_000L, 100_000L, 4, 5_000L, 5))       // restarted: counted from the restart
        assertEquals(0L, PinGuard.left(30_000L, 100_000L, 4, 40_000L, 5))
        assertEquals(30_000L, PinGuard.left(30_000L, 100_000L, 4, 1_000L, 4))       // never more than the wait itself
    }

    @Test fun waitsAreDescribedInPlainWords() {
        assertEquals("30 s", PinGuard.describe(30_000L)); assertEquals("2 min", PinGuard.describe(120_000L))
        assertEquals("1 min", PinGuard.describe(59_999L + 1L))
    }
}
