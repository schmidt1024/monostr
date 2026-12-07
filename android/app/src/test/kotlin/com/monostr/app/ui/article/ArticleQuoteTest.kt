package com.monostr.app.ui.article

import com.monostr.app.ui.compose.articlePrefillRef
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.MentionTags
import com.monostr.nostr.model.NoteAddress
import com.monostr.nostr.model.NoteQuote
import rust.nostr.sdk.EventId
import rust.nostr.sdk.Nip19Event
import rust.nostr.sdk.Nip19Profile
import rust.nostr.sdk.PublicKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ArticleQuoteTest {
    private val pubkey = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798"
    private val article = AddressRef(30023, pubkey, "my-article")
    private val naddr = article.toBech32()

    @Test fun eachLineGetsAQuotePrefixAndTheNaddrFollowsAnEmptyLine() {
        assertEquals("\n\n> one\n> two\n\nnostr:naddr1x", ArticleQuote.prefill("one\n\ntwo", "naddr1x"))
    }

    @Test fun aPassageOf1000CodePointsStaysWhole() {
        val p = "a".repeat(1000)
        assertEquals("\n\n> $p\n\nnostr:n", ArticleQuote.prefill(p, "n"))
        val emoji = "a".repeat(998) + "😀"
        assertEquals("\n\n> $emoji\n\nnostr:n", ArticleQuote.prefill(emoji, "n"))
    }

    @Test fun aLongerOneIsCutAt1000CodePointsWithAnEllipsis() {
        val p = "a".repeat(999) + "😀" + "b"
        val out = ArticleQuote.prefill(p, "n")
        assertEquals("\n\n> " + "a".repeat(999) + "😀…\n\nnostr:n", out)
        val cutAtEmoji = "a".repeat(998) + "😀😀"
        assertEquals("\n\n> " + "a".repeat(998) + "😀😀…\n\nnostr:n", ArticleQuote.prefill(cutAtEmoji + "x", "n"))
    }

    @Test fun theEllipsisSitsOnTheLastKeptLine() {
        val p = "first\n" + "b".repeat(1000) + "\nthird"
        val out = ArticleQuote.prefill(p, "n")
        assertEquals("\n\n> first\n> " + "b".repeat(994) + "…\n\nnostr:n", out)
    }

    @Test fun aBlankPassageGivesNoEmptyQuote() {
        assertEquals("\n\nnostr:n", ArticleQuote.prefill(" \n\t\n ", "n"))
        assertEquals("\n\nnostr:n", ArticleQuote.prefill("", "n"))
    }

    @Test fun aQuotedLineIsQuotedAgainAndNothingIsEscaped() {
        assertEquals("\n\n> > nested\n> *x*\n\nnostr:n", ArticleQuote.prefill("> nested\n*x*", "n"))
    }

    @Test fun thePrefillGivesTheComposersArticleCard() {
        assertEquals(article, articlePrefillRef(ArticleQuote.prefill("one\ntwo", naddr)))
    }

    private val npub = PublicKey.parse(pubkey).toBech32()
    private val nprofile = Nip19Profile(PublicKey.parse(pubkey), emptyList()).toBech32()
    private val note = EventId.parse("1".repeat(64)).toBech32()
    private val nevent = Nip19Event(EventId.parse("2".repeat(64)), null, null, emptyList()).toBech32()
    private val other = AddressRef(30023, pubkey, "other").toBech32()

    @Test fun aQuotedProfileReferenceTagsNobody() {
        val out = ArticleQuote.prefill("hi nostr:$npub and nostr:$nprofile and NOSTR:${npub.uppercase()}", naddr)
        assertTrue(MentionTags.pubkeys(out).isEmpty())
        assertTrue(out.contains(npub) && out.contains(nprofile)) // still readable
    }

    @Test fun aQuotedEventReferenceFindsNoQuote() {
        val out = ArticleQuote.prefill("a nostr:$note b nostr:$nevent c $note d NOSTR:${nevent.uppercase()}", naddr)
        assertNull(NoteQuote.find(out, emptyList()))
    }

    @Test fun aPassageWithAnNaddrOfItsOwnStillGivesTheArticleCard() {
        val out = ArticleQuote.prefill("see nostr:$other and $other", naddr)
        assertEquals(article, articlePrefillRef(out))
        assertEquals(article.coordinate, NoteAddress.find(out)?.coordinate)
    }

    @Test fun urlsAndTextAroundAReferenceStay() {
        assertEquals("\n\n> https://x.com/a?b=1 see ~$npub\n\nnostr:n", ArticleQuote.prefill("https://x.com/a?b=1 see nostr:$npub", "n"))
    }

    @Test fun theCutCountsThePassageAsSelectedBeforeAReferenceIsChanged() {
        val p = "a".repeat(986) + " nostr:" + npub
        val out = ArticleQuote.prefill(p, "n")
        // 1000 code points of the selection end inside the token; the prefixes added after do not move the cut
        assertEquals("\n\n> " + "a".repeat(986) + " ~" + npub.take(7) + "…\n\nnostr:n", out)
    }

    @Test fun aReaderOpenedFromAMessageQuotesWithoutAHint() {
        val opened = article.copy(relays = listOf("wss://a.example.com"))
        assertTrue(ArticleQuote.ref(article, opened, allowForeign = false).relays.isEmpty())
    }

    @Test fun theOpenedLinksHintsAreKept() {
        val opened = article.copy(relays = listOf("wss://a.example.com/", "wss://b.example.com", "wss://c.example.com"))
        assertEquals(listOf("wss://a.example.com", "wss://b.example.com"), ArticleQuote.ref(article, opened, true).relays)
    }

    @Test fun hintsOfAnotherCoordinateAreDropped() {
        val hints = listOf("wss://a.example.com")
        assertTrue(ArticleQuote.ref(article, article.copy(identifier = "x", relays = hints), true).relays.isEmpty())
        assertTrue(ArticleQuote.ref(article, article.copy(pubkey = "1".repeat(64), relays = hints), true).relays.isEmpty())
        assertTrue(ArticleQuote.ref(article, article.copy(kind = 30024, relays = hints), true).relays.isEmpty())
    }
}
