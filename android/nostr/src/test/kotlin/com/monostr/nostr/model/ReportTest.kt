package com.monostr.nostr.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Nip19
import rust.nostr.sdk.Nip19Enum

class ReportTest {
    private val account = Keys.generate().publicKey().toHex()
    private val project = Keys.generate().publicKey().toHex()
    private val note = "ab".repeat(32)

    @Test
    fun `an account report has p report and reported tags`() {
        val r = Report(account, null, ReportReason.SPAM)
        assertEquals(listOf(listOf("p", project), listOf("report", "spam"), listOf("reported", account)), r.tags(project))
    }

    @Test
    fun `a note report adds reported-note and no p or e for the reported`() {
        val tags = Report(account, note, ReportReason.ILLEGAL).tags(project)
        assertEquals(listOf("reported-note", note), tags.last())
        assertEquals(1, tags.count { it[0] == "p" })
        assertEquals(project, tags.first { it[0] == "p" }[1])
        assertFalse(tags.any { it[0] == "e" })
    }

    @Test
    fun `reasons are spelled as on the wire`() {
        assertEquals(listOf("spam", "illegal", "harassment", "other"), ReportReason.entries.map { it.tag })
    }

    @Test
    fun `content of a note report with a comment has four lines that decode back`() {
        val lines = Report(account, note, ReportReason.HARASSMENT, "  see replies ").content().split("\n")
        assertEquals(4, lines.size)
        assertEquals("Report: harassment", lines[0])
        assertTrue(lines[1].startsWith("Account: nostr:npub1"))
        assertTrue(lines[2].startsWith("Note: nostr:nevent1"))
        assertEquals("see replies", lines[3])
        val a = Nip19.fromBech32(lines[1].removePrefix("Account: nostr:")).asEnum() as Nip19Enum.Pubkey
        assertEquals(account, a.npub.toHex())
        val n = Nip19.fromBech32(lines[2].removePrefix("Note: nostr:")).asEnum() as Nip19Enum.Event
        assertEquals(note, n.event.eventId().toHex())
    }

    @Test
    fun `content without a comment has three lines for a note and two for an account`() {
        assertEquals(3, Report(account, note, ReportReason.OTHER).content().split("\n").size)
        val c = Report(account, null, ReportReason.OTHER, "   ").content()
        assertEquals(2, c.split("\n").size)
        assertFalse(c.endsWith("\n"))
    }

    @Test
    fun `comment is trimmed at the ends and cut to 280 code points`() {
        assertEquals("a\n b", Report.comment("  a\n b  "))
        val cut = Report.comment("😀".repeat(300))
        assertEquals(280, cut.codePointCount(0, cut.length))
    }

    @Test
    fun `key is the account or account and note`() {
        assertEquals(account, Report(account, null, ReportReason.SPAM).key)
        assertEquals("$account:$note", Report(account, note, ReportReason.SPAM).key)
    }

    @Test
    fun `ids that are not 64 lowercase hex are refused`() {
        assertThrows(IllegalArgumentException::class.java) { Report("abc", null, ReportReason.SPAM) }
        assertThrows(IllegalArgumentException::class.java) { Report(account.uppercase(), null, ReportReason.SPAM) }
        assertThrows(IllegalArgumentException::class.java) { Report(account, "xyz", ReportReason.SPAM) }
    }

    /**
     * Golden fixture of the seam between the app and the operator's intake tool. The same literals are asserted in
     * relay/ops/intake/lib.test.mjs («golden fixture»): change one side and that test, or this one, must fail.
     */
    @Test
    fun `golden fixture shared with the intake tool`() {
        val account = "060c56c47495da594e3714760ebd5a17596606eed231054ea2380df332c18452"
        val note = "5c04292b1080052d593c561c62a92f1cfda739cc14e9e8c26765165ee3a29b7d"
        val project = "1601fcacdf227ddda10e33e71917930b49be436b43bdd030b799948a9f274ed3"
        val r = Report(account, note, ReportReason.ILLEGAL, "Same picture in three replies.\nSee the thread.")
        assertEquals(
            listOf(
                listOf("p", "1601fcacdf227ddda10e33e71917930b49be436b43bdd030b799948a9f274ed3"),
                listOf("report", "illegal"),
                listOf("reported", "060c56c47495da594e3714760ebd5a17596606eed231054ea2380df332c18452"),
                listOf("reported-note", "5c04292b1080052d593c561c62a92f1cfda739cc14e9e8c26765165ee3a29b7d"),
            ),
            r.tags(project),
        )
        assertEquals(
            "Report: illegal\n" +
                "Account: nostr:npub1qcx9d3r5jhd9jn3hz3mqa026zavkvphw6gcs2n4z8qxlxvkps3fqaxpaq2\n" +
                "Note: nostr:nevent1qqs9cppf9vggqpfdty79v8rz4yh3eld888xpf60gcfnk29j7uw3fklgwhrh57\n" +
                "Same picture in three replies.\n" +
                "See the thread.",
            r.content(),
        )
    }
}
