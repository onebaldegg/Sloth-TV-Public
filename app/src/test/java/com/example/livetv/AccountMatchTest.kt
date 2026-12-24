package com.example.livetv

import com.example.livetv.auth.Account
import com.example.livetv.auth.AccountType
import com.example.livetv.data.AccountMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountMatchTest {

    private val one = Account(AccountType.XTREAM, host = "http://one.example:80", username = "sam", password = "pw")
    private val two = Account(AccountType.XTREAM, host = "http://two.example:8080", username = "sam", password = "pw")

    @Test fun theServerDecidesWhenTwoLoginsAreTheSame() {
        assertEquals(two, AccountMatch.of("http://two.example:8080/live/sam/pw/7.m3u8", listOf(one, two)))
        assertEquals(one, AccountMatch.of("http://one.example:80/live/sam/pw/7.m3u8", listOf(two, one)))
    }

    @Test fun anotherServerNameFallsBackToTheLogin() =
        assertEquals(one, AccountMatch.of("http://cdn.example/live/sam/pw/7.m3u8", listOf(one)))

    @Test fun filesAndStrangersMatchNothing() {
        assertNull(AccountMatch.of("/storage/a.ts", listOf(one)))
        assertNull(AccountMatch.of("http://one.example:80/live/x/y/7.m3u8", listOf(one)))
    }
}
