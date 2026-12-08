package com.monostr.nostr.model

import kotlinx.serialization.Serializable

/** One picture or video attached to a note, from the text or a NIP-92 `imeta` tag (spec 3.1). */
@Serializable
data class NoteMedia(
    val url: String,
    val kind: Kind,
    val poster: String? = null,
    val blurhash: String? = null,
    val alt: String? = null,
    /** width x height from `imeta dim`, when given. */
    val dim: Pair<Int, Int>? = null,
    /** The `imeta` `m` type, when given. */
    val mime: String? = null,
    /** A video's length from `imeta duration` (NIP-92/94), whole seconds; null when missing or not believable. */
    val durationSeconds: Int? = null,
) {
    enum class Kind { IMAGE, VIDEO }

    /** Media in display order, the note text with those URLs (and a freestanding quote link) removed, and the quote or, without one, the addressable event it points at. */
    data class Parsed(val media: List<NoteMedia>, val displayContent: String, val quote: QuoteRef? = null, val address: AddressRef? = null, val invoice: LightningInvoice? = null)

    companion object {
        /** Backlog 93: the parser's cut; the gallery row shows them all, the viewer holds them all. */
        const val MAX = 20
        /** Pictures a note written in monostr can carry (the composer's limit, the same as the gallery row's cut [MAX]; uploads run three at a time, spec backlog 93). */
        const val MAX_ATTACH = 20
        /** A longer `imeta duration` is not believed (a day). */
        const val MAX_DURATION_SECONDS = 86_400.0
        /**
         * Hashtags that mark adult content (spec 3.1: `#nsfw`; owner 2026-11-17: pictures under `#nudestr` `#boobstr`
         * `#buttstr` came through unblurred in `#monero`). Deliberately short and unambiguous: no `#model`, `#gym`, `#lovestr`.
         */
        val ADULT_TAGS = setOf("nsfw", "nudestr", "boobstr", "buttstr", "nude", "nudes", "porn", "pornstr", "onlyfans", "xxx", "hentai")
        /** Spec 3.1: a NIP-36 content warning, an adult hashtag (lowercase [hashtags]) or one in the [content]; the rule behind [Note.isSensitive] and the mention notifications. */
        fun isSensitive(contentWarning: String?, hashtags: Collection<String>, content: String): Boolean =
            contentWarning != null || hashtags.any { it in ADULT_TAGS } || NSFW.containsMatchIn(content)
        /** One of [ADULT_TAGS] as a whole hashtag, anywhere in the content. */
        val NSFW = Regex("(?<![\\p{L}\\p{N}_])#(?:${ADULT_TAGS.joinToString("|")})(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE) // regex
        private val URL = Regex("https?://[^\\s<>\"']+") // regex
        private val HTTP = Regex("^https?://", RegexOption.IGNORE_CASE) // regex
        private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "gif", "webp")
        private val VIDEO_EXT = setOf("mp4", "webm", "mov", "m4v")

        /** [withQuote] false: no quote detection (inside a quote card, spec 3: depth 1). */
        fun parse(content: String, tags: List<List<String>>, withQuote: Boolean = true): Parsed {
            val quote = if (withQuote) NoteQuote.find(content, tags) else null
            // a quote wins over an naddr: one card per note (spec 2026-10-29 naddr)
            val address = if (withQuote && quote == null) NoteAddress.find(content) else null
            // spec 2026-11-01: a Lightning invoice is the card only when there is no quote and no naddr
            val invoice = if (withQuote && quote == null && address == null) Bolt11.find(content) else null
            val text = when {
                quote != null -> NoteQuote.strip(content, quote.id)
                address != null -> NoteAddress.strip(content, address)
                invoice != null -> Bolt11.strip(content, invoice)
                else -> content
            }
            return parseMedia(text, tags).copy(quote = quote, address = address, invoice = invoice)
        }

        private fun parseMedia(content: String, tags: List<List<String>>): Parsed {
            val meta = imeta(tags)
            val ordered = LinkedHashMap<String, NoteMedia>()
            for (m in URL.findAll(content)) {
                val url = trimUrl(m.value)
                if (url in ordered) continue
                val attrs = meta[url]
                val kind = kindOf(url, attrs?.get("m")) ?: continue
                ordered[url] = build(url, kind, attrs)
            }
            for ((url, attrs) in meta) {
                if (url in ordered) continue
                val kind = kindOf(url, attrs["m"]) ?: continue
                ordered[url] = build(url, kind, attrs)
            }
            val media = ordered.values.take(MAX)
            if (media.isEmpty()) return Parsed(emptyList(), tidy(content))
            // A URL is removed only where no further URL character follows, so `.../a.png` leaves `.../a.png.html` intact.
            val remove = media.map { it.url }.distinct().map { Regex(Regex.escape(it) + "(?=[.,;:!?)]*(?:[\\s<>\"']|$))") } // regex
            val lines = content.split('\n').mapNotNull { line ->
                var out = line
                var touched = false
                for (pattern in remove) {
                    val replaced = pattern.replace(out, "")
                    if (replaced != out) { out = replaced; touched = true }
                }
                if (touched && out.isBlank()) null else out.trimEnd()
            }
            return Parsed(media, tidy(lines.joinToString("\n")))
        }

        private val INVISIBLE = charArrayOf('\u200B', '\u200C', '\u200D', '\u2060', '\uFEFF')
        private val BLANK_LINES = Regex("""\n[ \t\u00A0\u200B\u200C\u200D\u2060\uFEFF]*(?:\n[ \t\u00A0\u200B\u200C\u200D\u2060\uFEFF]*)+\n""") // regex

        /**
         * The text as shown (2026-10-30): no blank lines or invisible characters before or after it, which left a gap
         * under some notes, and at most one blank line between paragraphs.
         */
        fun tidy(text: String): String =
            text.trim { it.isWhitespace() || it in INVISIBLE }.replace(BLANK_LINES, "\n\n")

        /** IMAGE/VIDEO from the MIME type when given, else from the extension before `?`/`#`; null for anything else. */
        fun kindOf(url: String, mime: String?): Kind? {
            when {
                mime?.startsWith("image/") == true -> return Kind.IMAGE
                mime?.startsWith("video/") == true -> return Kind.VIDEO
            }
            val path = url.substringBefore('?').substringBefore('#')
            val ext = path.substringAfterLast('.', "").lowercase()
            return when (ext) {
                in IMAGE_EXT -> Kind.IMAGE
                in VIDEO_EXT -> Kind.VIDEO
                else -> null
            }
        }

        private fun build(url: String, kind: Kind, attrs: Map<String, String>?): NoteMedia {
            val dim = attrs?.get("dim")?.let { d ->
                val w = d.substringBefore('x').toIntOrNull(); val h = d.substringAfter('x', "").toIntOrNull()
                if (w != null && h != null && w > 0 && h > 0) w to h else null
            }
            // `image` (NIP-92/94), else `thumb`, which some clients write instead (spec 2026-10-27 video §5)
            val poster = attrs?.get("image")?.takeIf { HTTP.containsMatchIn(it) } ?: attrs?.get("thumb")?.takeIf { HTTP.containsMatchIn(it) }
            // owner 2026-11-19: the length shows on the video; relay input, so only a sane positive number up to a day
            val duration = if (kind != Kind.VIDEO) null else attrs?.get("duration")?.toDoubleOrNull()
                ?.takeIf { it.isFinite() && it >= 0.5 && it <= MAX_DURATION_SECONDS }?.let { Math.round(it).toInt() }
            return NoteMedia(url, kind, poster = poster, blurhash = attrs?.get("blurhash"), alt = attrs?.get("alt"), dim = dim, mime = attrs?.get("m"), durationSeconds = duration)
        }

        /** `imeta` tags as url → attributes (`m`, `image`, `blurhash`, `alt`, `dim`); entries without an http(s) `url` are skipped. */
        private fun imeta(tags: List<List<String>>): Map<String, Map<String, String>> {
            val out = LinkedHashMap<String, Map<String, String>>()
            for (t in tags) {
                if (t.isEmpty() || t[0] != "imeta") continue
                val attrs = t.drop(1).mapNotNull { e ->
                    val i = e.indexOf(' ')
                    if (i <= 0) null else e.substring(0, i) to e.substring(i + 1).trim()
                }.toMap()
                val url = attrs["url"]?.let(::trimUrl)?.takeIf { HTTP.containsMatchIn(it) } ?: continue
                out[url] = attrs
            }
            return out
        }

        /** Same rule as NoteLinks.trimUrl: sentence punctuation and an unmatched `)` belong to the prose. */
        private fun trimUrl(raw: String): String {
            var end = raw.length
            while (end > 0 && raw[end - 1] in ".,;:!?") end--
            if (end > 0 && raw[end - 1] == ')' && '(' !in raw.substring(0, end)) end--
            return raw.substring(0, end)
        }
    }
}
