package com.monostr.app.share

import com.monostr.app.ui.compose.ReceivedImages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/** [source] is a `file://` copy or, for a video, the other app's `content://` URI. */
data class SharedItem(val source: String, val video: Boolean)

/**
 * What another app shared; [dropped] is set when something of it was not taken, [unreadable] when a picture or video of it
 * could not be read (no grant, a failing provider, a failed copy, the read's time bound): that is said instead of the limit.
 */
data class PendingShare(val text: String?, val items: List<SharedItem>, val dropped: Boolean, val unreadable: Boolean = false)

/**
 * The rules for what monostr takes from another app's share, and the hand-over of it from the
 * receiving activity to the composer. Nothing here touches the network: a share is only looked at
 * until the user taps «Upload».
 */
object SharedIntake {
    const val MAX_TEXT = 20_000

    enum class Kind { PICTURE, VIDEO }

    /** The share waiting for the composer; one at a time, a newer share replaces the older. */
    val pending = MutableStateFlow<PendingShare?>(null)

    /** True from a share that met no usable account until the login screen showed its line. */
    val loginHint = MutableStateFlow(false)

    /**
     * The rule for received pictures ([ReceivedImages.foreignContent]): only another app's `content://` item (a `file://` URI
     * or one of monostr's own authorities could point at monostr's private files), and the type must come from the resolver.
     */
    fun kind(scheme: String?, authority: String?, type: String?, ownPackage: String): Kind? {
        if (!ReceivedImages.foreignContent(scheme, authority, ownPackage)) return null
        return when {
            type?.startsWith("image/") == true -> Kind.PICTURE
            type?.startsWith("video/") == true -> Kind.VIDEO
            else -> null
        }
    }

    /** Plain trimmed text, at most [MAX_TEXT] characters; null when nothing is left. */
    fun text(raw: CharSequence?): String? =
        raw?.toString()?.trim()?.take(MAX_TEXT)?.ifEmpty { null }

    /** The pictures (up to [max]) and no video; or of videos only, the first. Second value: something was left out. */
    fun select(kinds: List<Kind>, max: Int): Pair<List<Int>, Boolean> {
        val pictures = kinds.indices.filter { kinds[it] == Kind.PICTURE }
        if (pictures.isNotEmpty()) {
            return pictures.take(max) to (pictures.size > max || pictures.size < kinds.size)
        }
        return kinds.indices.take(1) to (kinds.size > 1)
    }

    /** The shared text below what is already written. */
    fun join(existing: String, shared: String): String =
        if (existing.isEmpty()) shared else existing.trimEnd('\n') + "\n" + shared

    /** Makes [share] the pending one; the copies of a share it replaces are released. */
    fun offer(share: PendingShare, release: (String) -> Unit) {
        pending.getAndUpdate { share }?.let { releaseAll(it, release) }
    }

    /** Each source on its own: one that fails to go does not keep the others. */
    fun releaseAll(share: PendingShare, release: (String) -> Unit) {
        share.items.forEach { runCatching { release(it.source) } }
    }

    /** The pending share, once. */
    fun take(): PendingShare? = pending.getAndUpdate { null }

    /** A share that met no usable account is dropped; the login screen shows a line about it. */
    fun dropForLogin(release: (String) -> Unit) {
        take()?.let { releaseAll(it, release) }
        loginHint.value = true
    }
}
