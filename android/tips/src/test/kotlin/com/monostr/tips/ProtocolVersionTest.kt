package com.monostr.tips

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProtocolVersionTest {
    @Test
    fun `supportsHiddenAmounts table`() {
        for (v in listOf("0.5", "0.6", "1.0", "0.5.1")) assertEquals(true, ProtocolVersion.supportsHiddenAmounts(v), v)
        for (v in listOf(null, "", "0.4", "x", "0")) assertEquals(false, ProtocolVersion.supportsHiddenAmounts(v), v.toString())
    }

    @Test
    fun `supportsHiddenAmounts for protocol 1 x and malformed versions`() {
        for (v in listOf("1.0", "1.1", "2.0", "1.0.0")) assertEquals(true, ProtocolVersion.supportsHiddenAmounts(v), v)
        for (v in listOf("1", "v1.0", "", null, "0.4")) assertEquals(false, ProtocolVersion.supportsHiddenAmounts(v), v.toString())
    }
}
