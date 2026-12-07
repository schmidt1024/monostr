package com.monostr.nostr.model

import rust.nostr.sdk.Tag

/**
 * Every `#hashtag` of a note's text becomes one `t` tag (lowercase, deduplicated, text order), so relays find the note by `#t`.
 * A hashtag in a quoted line (one that starts with `>`, after optional spaces) is someone else's word: it tags nothing, so a
 * quoted `#nsfw` does not mark the note either. The text itself is left as it is.
 */
object HashtagTags {
    /**
     * A URL; scanned first so that a `#` inside a URL is never a tag. It ends at a zero-width or direction control
     * character: inside a link those only serve to make it read as another address.
     */
    const val URL = "https?://[^\\s<>\"'\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]+" // regex
    /** A hashtag not glued to a word, with a letter somewhere; group 1 is the name. */
    const val HASHTAG = "(?<![\\p{L}\\p{N}_])#((?=[\\p{N}_]*\\p{L})[\\p{L}\\p{N}_]+)" // regex

    private val TOKEN = Regex("$URL|$HASHTAG")
    private val QUOTED_LINE = Regex("^[ \\t]*>.*$", RegexOption.MULTILINE) // regex

    fun names(text: String): List<String> =
        TOKEN.findAll(text.replace(QUOTED_LINE, "")).mapNotNull { m -> m.groups[1]?.value?.lowercase() }.distinct().toList()

    fun from(text: String): List<Tag> = names(text).map { Tag.parse(listOf("t", it)) }
}
