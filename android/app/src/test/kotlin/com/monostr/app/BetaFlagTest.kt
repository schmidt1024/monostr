package com.monostr.app

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BetaFlagTest {
    /** The badge is not a hand-set switch: it follows the version name and ends with 1.0. */
    @Test
    fun theBadgeFollowsTheVersionName() {
        assertEquals(BuildConfig.VERSION_NAME.startsWith("0."), BuildConfig.BETA)
    }
}
