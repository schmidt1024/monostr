package com.monostr.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monostr.app.share.ShareReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [ShareReader.raw] takes only what the share's extras name in the expected shape; anything else gives nothing, never an
 * exception. A device test, not a JVM one: `android.net.Uri` is a stub on the JVM and this project has no Robolectric.
 */
@RunWith(AndroidJUnit4::class)
class ShareReaderDeviceTest {
    private val a = Uri.parse("content://other.files/a.png")

    @Test
    fun sendWithAUriStreamGivesOneUri() {
        assertEquals(listOf(a), ShareReader.raw(Intent.ACTION_SEND, null, a, null, 20).uris)
    }

    @Test
    fun sendWithAnythingElseAsStreamGivesNone() {
        assertTrue(ShareReader.raw(Intent.ACTION_SEND, null, "content://other.files/a.png", null, 20).uris.isEmpty())
        assertTrue(ShareReader.raw(Intent.ACTION_SEND, null, 7, null, 20).uris.isEmpty())
        assertTrue(ShareReader.raw(Intent.ACTION_SEND, null, Bundle(), null, 20).uris.isEmpty())
        assertTrue(ShareReader.raw(Intent.ACTION_SEND, null, null, listOf(a), 20).uris.isEmpty())
    }

    @Test
    fun sendMultipleTakesOnlyTheUrisOfTheList() {
        assertEquals(listOf(a), ShareReader.raw(Intent.ACTION_SEND_MULTIPLE, null, null, listOf(a, null, "content://other.files/b.png"), 20).uris)
        assertTrue(ShareReader.raw(Intent.ACTION_SEND_MULTIPLE, null, a, null, 20).uris.isEmpty())
    }

    @Test
    fun oneUriNamedTwiceIsOne() {
        val b = Uri.parse("content://other.files/b.png")
        assertEquals(listOf(a, b), ShareReader.raw(Intent.ACTION_SEND_MULTIPLE, null, null, listOf(a, Uri.parse(a.toString()), b, a), 20).uris)
        // the cut counts distinct URIs
        assertEquals(listOf(a, b), ShareReader.raw(Intent.ACTION_SEND_MULTIPLE, null, null, listOf(a, a, b), 2).uris)
    }

    @Test
    fun aLongListIsCutAtMax() {
        val many = (0 until 500).map { Uri.parse("content://other.files/$it.png") }
        val raw = ShareReader.raw(Intent.ACTION_SEND_MULTIPLE, null, null, many, 20)
        assertEquals(many.take(20), raw.uris)
    }

    @Test
    fun anUnknownActionGivesNothing() {
        val raw = ShareReader.raw(Intent.ACTION_VIEW, "hello", a, listOf(a), 20)
        assertTrue(raw.uris.isEmpty())
        assertNull(raw.text)
        assertNull(ShareReader.raw(null, "hello", a, null, 20).text)
    }

    @Test
    fun textPassesThroughUnchanged() {
        val text = "  a link https://example.org/x \n"
        assertEquals(text, ShareReader.raw(Intent.ACTION_SEND, text, null, null, 20).text)
        assertEquals(text, ShareReader.raw(Intent.ACTION_SEND_MULTIPLE, text, null, listOf(a), 20).text)
    }
}
