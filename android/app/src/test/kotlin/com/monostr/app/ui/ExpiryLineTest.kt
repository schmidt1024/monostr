package com.monostr.app.ui

import com.monostr.app.R
import com.monostr.app.ui.common.UiText
import com.monostr.app.ui.common.expiryLine
import com.monostr.app.ui.common.uiText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ExpiryLineTest {
    private val now = 1_800_000_000L

    @Test fun `a note without expiration has no line`() = assertNull(expiryLine(null, now))

    @Test fun `a note whose time has come says expired`() {
        assertEquals(uiText(R.string.note_expired), expiryLine(now, now))
        assertEquals(uiText(R.string.note_expired), expiryLine(now - 5, now))
    }

    @Test fun `under an hour counts minutes, at least one`() {
        assertEquals(uiText(R.string.note_expires_minutes, 1), expiryLine(now + 30, now))
        assertEquals(uiText(R.string.note_expires_minutes, 59), expiryLine(now + 3599, now))
    }

    @Test fun `under a day counts hours`() {
        assertEquals(uiText(R.string.note_expires_hours, 1), expiryLine(now + 3600, now))
        assertEquals(uiText(R.string.note_expires_hours, 23), expiryLine(now + 86_399, now))
    }

    @Test fun `from a day on counts days`() {
        assertEquals(uiText(R.string.note_expires_days, 1), expiryLine(now + 86_400, now))
    }

    @Test fun `a value in milliseconds gives a huge number of days and no crash`() {
        val line = expiryLine(now * 1000, now) as UiText.Res
        assertEquals(R.string.note_expires_days, line.id)
        assertEquals(listOf<Any>(((now * 1000 - now) / 86_400).toInt()), line.args)
        val max = expiryLine(Long.MAX_VALUE, now) as UiText.Res
        assertEquals(listOf<Any>(Int.MAX_VALUE), max.args)
    }
}
