package com.monostr.app.ui

import com.monostr.app.ui.common.QuoteLoader
import com.monostr.app.ui.common.QuoteUi
import com.monostr.app.ui.common.SourceCheck
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Backlog 137: a highlight's passage waits for its e source; only a source resolved as not muted lets it draw. */
class SourceCheckTest {
    @Test
    fun `nothing known or still loading proves nothing`() {
        assertEquals(SourceCheck.UNKNOWN, SourceCheck.of(null))
        assertEquals(SourceCheck.UNKNOWN, SourceCheck.of(QuoteUi.Loading))
    }

    @Test
    fun `a muted source or zap sender hides the passage`() {
        assertEquals(SourceCheck.MUTED, SourceCheck.of(QuoteUi.Muted))
        assertEquals(SourceCheck.MUTED, SourceCheck.of(QuoteUi.MutedZap(null)))
    }

    @Test
    fun `any other answer draws it`() {
        assertEquals(SourceCheck.CLEAR, SourceCheck.of(QuoteUi.Missing))
        assertEquals(SourceCheck.CLEAR, SourceCheck.of(QuoteUi.WordMuted))
    }

    @Test
    fun `without a loader nothing is hidden`() {
        assertEquals(SourceCheck.CLEAR, SourceCheck.seed(null, "c".repeat(64), null))
    }

    // finding 1 of the final review: a highlight inside a quote card has no source card; its e source is resolved on its own
    private val carol = "c".repeat(64)

    /** A 9802 with an e source and neither author hint nor p tag, decoded as a quote card decodes it. */
    private fun hintless(source: String) = mappedHighlight("their words", listOf(listOf("e", source)), withQuote = false)

    @Test
    fun `a quoted highlight's hintless source by a muted account holds the passage, then hides it for good`() = runTest {
        val source = note('5', carol, content = "their words")
        val quoted = hintless(source.id)
        assertNull(quoted.quotedId)
        assertEquals(source.id, quoted.highlight!!.sourceEvent)
        val loader = QuoteLoader(FakeQuotes(mapOf(source.id to source)), FakeProfiles(), MutableStateFlow(setOf(carol)))
        // the quote card itself is not hidden: nothing in the event names the muted account
        assertEquals(SourceCheck.UNKNOWN, SourceCheck.seedQuoted(loader, source.id))
        assertEquals(SourceCheck.MUTED, SourceCheck.resolveQuoted(loader, source.id, quoted.highlight!!.sourceAuthors))
        // a source the database already holds is judged on the first frame
        val stored = QuoteLoader(FakeQuotes(mapOf(source.id to source), stored = true), FakeProfiles(), MutableStateFlow(setOf(carol)))
        assertEquals(SourceCheck.MUTED, SourceCheck.seedQuoted(stored, source.id))
    }

    @Test
    fun `a quoted highlight's hintless source by anyone else draws the passage once loaded`() = runTest {
        val source = note('5', carol, content = "their words")
        val loader = QuoteLoader(FakeQuotes(mapOf(source.id to source)), FakeProfiles(), MutableStateFlow(emptySet()))
        assertEquals(SourceCheck.UNKNOWN, SourceCheck.seedQuoted(loader, source.id))
        assertEquals(SourceCheck.CLEAR, SourceCheck.resolveQuoted(loader, source.id, emptyList()))
        // a row scrolled back draws at once
        assertEquals(SourceCheck.CLEAR, SourceCheck.seedQuoted(loader, source.id))
    }

    @Test
    fun `a quoted highlight whose source is not found draws the passage once the lookup finished`() = runTest {
        val loader = QuoteLoader(FakeQuotes(), FakeProfiles(), MutableStateFlow(setOf(carol)))
        val missing = "5".repeat(64)
        // the feed card's rule: a finished «not found» hides nothing
        assertEquals(SourceCheck.CLEAR, SourceCheck.resolveQuoted(loader, missing, emptyList()))
    }

    @Test
    fun `a quoted highlight's not found is never concluded on the first frame`() = runTest {
        // a repository that kept a miss from an earlier lookup
        val kept = object : com.monostr.nostr.repo.QuoteRepository {
            override fun cached(id: String, author: String?) = com.monostr.nostr.repo.QuoteResult.Missing
            override suspend fun get(id: String, hints: List<String>, author: String?, guesses: List<String>) = com.monostr.nostr.repo.QuoteResult.Missing
        }
        val loader = QuoteLoader(kept, FakeProfiles(), MutableStateFlow(setOf(carol)))
        val missing = "5".repeat(64)
        assertEquals(QuoteUi.Missing, loader.cached(missing))
        // a kept miss may stand for other inputs: the effect's own finished lookup decides, not the first frame
        assertEquals(SourceCheck.UNKNOWN, SourceCheck.seedQuoted(loader, missing))
        // without a loader no lookup runs, so nothing is concluded
        assertEquals(SourceCheck.UNKNOWN, SourceCheck.seedQuoted(null, missing))
    }
}
