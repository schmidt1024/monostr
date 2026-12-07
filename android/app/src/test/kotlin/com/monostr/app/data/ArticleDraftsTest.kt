package com.monostr.app.data

import com.monostr.app.media.UploadedMedia
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ArticleDraftsTest {
    @TempDir lateinit var root: File

    private val alice = "a".repeat(64)
    private val bob = "b".repeat(64)

    private fun store() = FileArticleDraftStore(root, Dispatchers.Unconfined)
    private fun dir(pubkey: String) = File(accountDir(root, pubkey), "article-drafts")
    private fun draft(id: String = "one", body: String = "text", at: Long = 10) = ArticleDraft(identifier = id, title = "T", body = body, updatedAt = at)

    @Test
    fun `save then load gives the draft back`() = runTest {
        val s = store()
        val d = draft().copy(cover = UploadedMedia("https://m", "https://m/c.png", "image/png", "ab", 1, 2, 3, null, true), baseTags = listOf(listOf("d", "one")))
        s.save(alice, d)
        assertEquals(d, s.load(alice, "one"))
    }

    @Test
    fun `list is newest first`() = runTest {
        val s = store()
        s.save(alice, draft("old", at = 1))
        s.save(alice, draft("new", at = 5))
        s.save(alice, draft("mid", at = 3))
        assertEquals(listOf("new", "mid", "old"), s.list(alice).map { it.identifier })
    }

    @Test
    fun `an empty draft removes its file`() = runTest {
        val s = store()
        s.save(alice, draft())
        assertEquals(1, dir(alice).listFiles()!!.size)
        s.save(alice, ArticleDraft(identifier = "one", title = " ", body = "\n", updatedAt = 11))
        assertEquals(0, dir(alice).listFiles()!!.size)
        assertNull(s.load(alice, "one"))
    }

    @Test
    fun `two accounts never see each other's drafts`() = runTest {
        val s = store()
        s.save(alice, draft("one", body = "alice"))
        s.save(bob, draft("one", body = "bob"))
        assertEquals("alice", s.load(alice, "one")!!.body)
        assertEquals(listOf("bob"), s.list(bob).map { it.body })
        s.remove(alice, "one")
        assertEquals("bob", s.load(bob, "one")!!.body)
    }

    @Test
    fun `a half-written temp file does not replace the draft`() = runTest {
        val s = store()
        s.save(alice, draft(body = "good"))
        File(dir(alice), "one.json.tmp").writeText("{\"identifier\":\"one\",\"bo")
        assertEquals("good", s.load(alice, "one")!!.body)
        assertEquals(1, s.list(alice).size)
    }

    @Test
    fun `a write that throws leaves the previous file intact and no temp file`() = runTest {
        val s = store()
        s.save(alice, draft(body = "good"))
        // the temp path is taken by an empty folder: opening it for writing throws, as a full disk would
        File(dir(alice), "one.json.tmp").mkdir()
        assertThrows(java.io.IOException::class.java) { kotlinx.coroutines.runBlocking { s.save(alice, draft(body = "newer")) } }
        assertEquals("good", s.load(alice, "one")!!.body)
        assertEquals(listOf("one.json"), dir(alice).listFiles()!!.map { it.name })
    }

    @Test
    fun `an unreadable file is skipped by list and load returns null`() = runTest {
        val s = store()
        s.save(alice, draft("fine"))
        File(dir(alice), "broken.json").writeText("not json {")
        File(dir(alice), "empty.json").writeText("")
        assertEquals(listOf("fine"), s.list(alice).map { it.identifier })
        assertNull(s.load(alice, "broken"))
        assertNull(s.load(alice, "empty"))
    }

    @Test
    fun `a foreign identifier with a slash or dots cannot leave the folder`() = runTest {
        val s = store()
        s.save(alice, draft("../../x"))
        val files = dir(alice).listFiles()!!
        assertEquals(1, files.size)
        assertEquals(dir(alice).canonicalPath, files[0].parentFile!!.canonicalPath)
        assertFalse(File(root, "x.json").exists())
        assertEquals("../../x", s.load(alice, "../../x")!!.identifier)
        assertEquals(listOf("../../x"), s.list(alice).map { it.identifier })
        s.remove(alice, "../../x")
        assertNull(s.load(alice, "../../x"))
    }

    @Test
    fun `an identifier of 65 characters or an empty one is stored under its hash`() = runTest {
        val s = store()
        val long = "a".repeat(65)
        s.save(alice, draft(long))
        s.save(alice, draft(""))
        assertEquals(2, dir(alice).listFiles()!!.size)
        assertTrue(dir(alice).listFiles()!!.none { it.name == "$long.json" })
        assertEquals(long, s.load(alice, long)!!.identifier)
        assertEquals("", s.load(alice, "")!!.identifier)
    }

    @Test
    fun `removeAll returns the drafts and empties the folder`() = runTest {
        val s = store()
        s.save(alice, draft("a", at = 1))
        s.save(alice, draft("b", at = 2))
        File(dir(alice), "broken.json").writeText("x")
        File(dir(alice), "c.json.tmp").writeText("x")
        s.save(bob, draft("a"))
        assertEquals(setOf("a", "b"), s.removeAll(alice).map { it.identifier }.toSet())
        assertTrue(s.list(alice).isEmpty())
        assertEquals(0, dir(alice).listFiles().orEmpty().size)
        assertEquals(1, s.list(bob).size)
    }

    @Test
    fun `contentHash changes with the body and not with updatedAt`() {
        val a = draft(body = "one")
        assertEquals(a.contentHash(), a.copy(updatedAt = 99).contentHash())
        assertNotEquals(a.contentHash(), a.copy(body = "two").contentHash())
    }
}
