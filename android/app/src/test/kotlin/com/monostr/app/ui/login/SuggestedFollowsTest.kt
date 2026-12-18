package com.monostr.app.ui.login

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SuggestedFollowsTest {
    // Monostr, Schmidt, then the first twelve members of the Monero list in its order
    // (kind 30000 d=monero of the project account, as republished 2026-12-17, event 7fae804b)
    private val expected = listOf(
        "1601fcacdf227ddda10e33e71917930b49be436b43bdd030b799948a9f274ed3",
        "0d7ceca9e000e711e263bc14a2216ab74968a9e903eba214a714300adede5a20",
        "dbe791bf6b9221eaf517e43c030cdff6c0c7e9b561c6228773e194d08eb8ddf7",
        "e394cb0804bac2c4a67cf1ccab84473e9fc22cdec7c9bb3f861eff979e43561c",
        "d13301e499f9289b188cec2a662951779bd4c45b06062a35da262d68f44c1da2",
        "93c842ebf23e099f3b8526322e36734475126d68e3b0f597c6631c737e105525",
        "2786c134148537aa3142222cccc1b6fcf4863643ca78a9625d91aa9748d0e478",
        "5e60b49b811061e2b2479e22075d6360e45c20884f04b85e27f4040b9a37ce5f",
        "58ed4545f9d6ce855c25f288436861db3f71a310273bf520003e84abef24cf5b",
        "39cc53c9e3f7d4980b21bea5ebc8a5b9cdf7fa6539430b5a826e8ad527168656",
        "5f17d7be02ab98c11360c241556017377fa0f00127cd0a912f128e288c8c4dca",
        "a6038971d542950c13c4da295bcaa37c7985195b12b0fa95f6886fe608050bb9",
        "fe293c5b993b1a61bb2a9f2f357bb056302c0174ba3e5bd3fb5d1debb655b406",
        "465eb13404d7219cd91c2b4a8a7e308ad4e09bc1298dc08c5eec852e9bf5da09",
    )

    @Test
    fun `the list is the 14 approved accounts in order`() {
        assertEquals(14, SuggestedFollows.all.size)
        assertEquals(expected, SuggestedFollows.all.map { it.pubkey })
        assertEquals("Monostr", SuggestedFollows.all[0].name)
        assertEquals("Schmidt", SuggestedFollows.all[1].name)
    }

    @Test
    fun `every key is 64 lowercase hex and unique`() {
        val hex = Regex("[0-9a-f]{64}")
        assertTrue(SuggestedFollows.all.all { hex.matches(it.pubkey) })
        assertEquals(14, SuggestedFollows.all.map { it.pubkey }.toSet().size)
    }
}
