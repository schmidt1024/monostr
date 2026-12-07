package com.monostr.app.ui.article

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.SubcomposeAsyncImage
import com.monostr.app.R
import com.monostr.app.ui.common.AddressCard
import com.monostr.app.ui.common.Avatar
import com.monostr.app.ui.common.LocalTorActive
import com.monostr.app.ui.common.NoteLinks
import com.monostr.app.ui.common.NoteSpan
import com.monostr.app.ui.common.QuoteCard
import com.monostr.app.ui.media.LocalMediaSettings
import com.monostr.app.ui.media.MediaBoxes
import com.monostr.app.ui.media.MediaCoverBadge
import com.monostr.app.ui.media.MediaFailedMark
import com.monostr.app.ui.media.MediaFailure
import com.monostr.app.ui.media.MediaFailures
import com.monostr.app.ui.media.MediaRatios
import com.monostr.app.ui.media.MediaReveals
import com.monostr.app.ui.theme.LocalThemeChoice
import com.monostr.app.ui.theme.MonostrFonts
import com.monostr.app.ui.theme.PlainShapes
import com.monostr.app.ui.theme.Spacing

// The reader's article views, shared with the editor's preview so both draw an article the same way.

/**
 * Cover, title and author row of an article; [below] goes under the author row (the reader's translate rows).
 * [onOpenAuthor] opens the author's profile.
 */
@Composable
internal fun ArticleHeader(
    cover: String?,
    title: String,
    authorName: String,
    authorPicture: String?,
    publishedAt: Long,
    minutes: Int,
    ctx: RenderContext,
    onOpenAuthor: () -> Unit,
    below: @Composable () -> Unit = {},
) {
    Column {
        cover?.let { ArticlePicture(it, ctx, 0, Modifier.fillMaxWidth().testTag("article-cover"), cover = true) }
        ReaderColumn(Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m)) {
          Column {
            Text(title, style = ReaderType.title(), modifier = Modifier.testTag("article-title"))
            Row(Modifier.padding(top = Spacing.m).clickable(onClick = onOpenAuthor).testTag("article-author"), verticalAlignment = Alignment.CenterVertically) {
                Avatar(authorPicture, size = 40.dp)
                Spacer(Modifier.width(Spacing.m))
                Column {
                    // the byline in spaced capitals, like a newspaper (2026-10-30)
                    Text(authorName.uppercase(), style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.08.em), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val date = DateUtils.formatDateTime(LocalContext.current, publishedAt * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH)
                    Text(
                        date + " · " + pluralStringResource(R.plurals.article_read_time, minutes, minutes),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            below()
          }
        }
    }
}

/** What the blocks need besides themselves; one per article. */
internal class RenderContext(
    val text: ArticleTextStyle,
    val actions: ArticleLinkActions,
    val articleId: String,
    val sensitive: Boolean,
    val pictures: List<String>,
    val onOpenPicture: (Int) -> Unit,
    val onOpenProfile: (String) -> Unit,
    val onOpenNote: (String) -> Unit,
    val onHashtag: (String) -> Unit,
    val allowForeign: Boolean,
    /** The editor's preview: a card paragraph stays an inert placeholder, so nothing the draft names is fetched or opened. */
    val inertCards: Boolean = false,
)

/**
 * The reader's book typography (2026-10-30, «Feuilleton»): Newsreader for title, headings and text; code, tables, cards
 * and the replies below keep the app's faces.
 */
internal object ReaderType {
    /** Backlog 102: the chosen text step scales title, headings and body together (not the code, tables, cards and replies). */
    private val scale @Composable get() = ReaderText.scale(LocalThemeChoice.current.readerTextStep)
    private fun TextStyle.scaled(f: Float) = if (f == 1f) this else copy(fontSize = fontSize * f, lineHeight = lineHeight * f)
    @Composable fun title() = MaterialTheme.typography.headlineMedium.let { it.copy(fontFamily = MonostrFonts.serif, fontWeight = FontWeight.Normal, lineHeight = it.fontSize * 1.25, letterSpacing = (-0.005).em) }.scaled(scale)
    @Composable fun body() = MaterialTheme.typography.bodyLarge.copy(fontFamily = MonostrFonts.serif, fontSize = 18.sp, lineHeight = (18 * 1.55).sp).scaled(scale)
    @Composable fun quote() = body().copy(fontStyle = FontStyle.Italic)
    @Composable fun heading(level: Int) = when (level) {
        1 -> MaterialTheme.typography.headlineSmall
        2 -> MaterialTheme.typography.titleLarge
        else -> MaterialTheme.typography.titleMedium
    }.copy(fontFamily = MonostrFonts.serif, fontWeight = FontWeight.Medium).scaled(scale)
}

/** Keeps the text at a readable measure on tablets and in landscape: at most 640 dp wide, centred. */
@Composable
internal fun ReaderColumn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().then(modifier)) { content() }
    }
}

@Composable
internal fun BlockView(block: MdBlock, ctx: RenderContext, quote: Boolean = false) {
    when (block) {
        is MdBlock.Heading -> Text(richText(block.text, ctx), style = ReaderType.heading(block.level), modifier = Modifier.padding(top = Spacing.s))
        is MdBlock.Paragraph -> ParagraphView(block, ctx, quote)
        is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
            Column(Modifier.padding(start = Spacing.m), verticalArrangement = Arrangement.spacedBy(Spacing.s)) { block.blocks.forEach { BlockView(it, ctx, quote = true) } }
        }
        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            block.items.forEachIndexed { i, item ->
                Row {
                    // the marker is no part of the text: a selection and its quote carry the item's words only
                    DisableSelection {
                        Text(if (block.ordered) "${block.start + i}." else "•", style = if (quote) ReaderType.quote() else ReaderType.body(), modifier = Modifier.widthIn(min = 28.dp * ReaderText.scale(LocalThemeChoice.current.readerTextStep)))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) { item.forEach { BlockView(it, ctx, quote) } }
                }
            }
        }
        // code is the article's text too (owner, backlog 137): it selects, «Copy» and «Quote» carry it. A plain swipe still
        // scrolls it sideways; a long press starts a selection, whose drag then moves the selection, not the scroll.
        // The block draws no language label; any decoration added here belongs in DisableSelection.
        is MdBlock.Code -> Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant).horizontalScroll(rememberScrollState()).padding(Spacing.m)) {
            Text(block.text, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, softWrap = false)
        }
        is MdBlock.Picture -> {
            val index = ctx.pictures.indexOf(block.url).coerceAtLeast(0)
            ArticlePicture(block.url, ctx, index, Modifier.fillMaxWidth(), alt = block.alt)
        }
        is MdBlock.Table -> TableView(block, ctx)
        MdBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = Spacing.s))
    }
}

/** The paragraph's lone `nostr:note`/`naddr` token that the reader draws as a card; null for any other paragraph. */
internal fun cardReference(block: MdBlock.Paragraph): NoteSpan? {
    val own = if (block.text.spans.isEmpty()) NoteLinks.annotate(block.text.text.trim()).singleOrNull() else null
    return own?.takeIf { (it is NoteSpan.AddressRef || it is NoteSpan.NoteRef) && it.text.startsWith("nostr:", ignoreCase = true) }
}

/** A paragraph that is one `nostr:note`/`naddr` token on its own is the same card a note shows; anything else is text. */
@Composable
internal fun ParagraphView(block: MdBlock.Paragraph, ctx: RenderContext, quote: Boolean = false) {
    val own = cardReference(block)
    // a card is someone else's note or article: its text is not the article's, so it stays out of the reader's selection (backlog 137)
    when {
        own != null && ctx.inertCards -> DisableSelection { InertCard(own.text) }
        own is NoteSpan.AddressRef -> DisableSelection {
            val (ref, foreign) = embedTarget(own.ref, ctx.allowForeign)
            AddressCard(ref, ctx.text.names, onOpenProfile = ctx.onOpenProfile, sensitive = ctx.sensitive, allowForeign = foreign)
        }
        own is NoteSpan.NoteRef -> DisableSelection {
            QuoteCard(own.noteId, emptyList(), ctx.text.names, onOpenNote = ctx.onOpenNote, onOpenProfile = ctx.onOpenProfile, onHashtag = ctx.onHashtag)
        }
        else -> Text(richText(block.text, ctx), style = if (quote) ReaderType.quote() else ReaderType.body())
    }
}

/** The card's frame with the reference in short form: nothing loads, nothing to tap. */
@Composable
private fun InertCard(reference: String) {
    val shown = if (reference.length > 28) reference.take(18) + "…" + reference.takeLast(6) else reference
    Box(
        Modifier.fillMaxWidth().clip(PlainShapes.large).border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.large)
            .padding(Spacing.m).testTag("article-card-inert"),
    ) {
        Text(shown, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
internal fun richText(text: MdText, ctx: RenderContext) = remember(text, ctx) { articleText(text, ctx.text, ctx.actions) }

@Composable
internal fun TableView(block: MdBlock.Table, ctx: RenderContext) {
    val border = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.horizontalScroll(rememberScrollState()).border(1.dp, border)) {
        (listOf(block.header) + block.rows).forEachIndexed { r, row ->
            Row(Modifier.height(IntrinsicSize.Min)) {
                row.forEach { cell ->
                    Text(
                        richText(cell, ctx), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (r == 0) FontWeight.Bold else FontWeight.Normal),
                        modifier = Modifier.width(150.dp).fillMaxHeight().border(0.5.dp, border).padding(Spacing.s),
                    )
                }
            }
        }
    }
}

/**
 * A cover or body picture: same rules as the pictures of a note. A sensitive article ([RenderContext.sensitive]) covers all its
 * pictures until a tap, "media on tap" waits for one; neither is fetched before. A tap opens the viewer at [index].
 */
@Composable
internal fun ArticlePicture(url: String, ctx: RenderContext, index: Int, modifier: Modifier, alt: String = "", cover: Boolean = false) {
    val settings = LocalMediaSettings.current
    val revealed by MediaReveals.revealed.collectAsStateWithLifecycle()
    val covered = settings.blurSensitive && ctx.sensitive && ctx.articleId !in revealed
    val waiting = !covered && settings.mediaOnTap && ctx.articleId !in revealed
    var learned by remember(url) { mutableStateOf(MediaRatios[url]) }
    var failure by remember(url) { mutableStateOf<MediaFailure?>(null) }
    val torActive = LocalTorActive.current
    // a picture has no text; outside the selection its tap opens the viewer as before (backlog 137)
    DisableSelection { BoxWithConstraints(modifier) {
        val box = MediaBoxes.single(learned, widthDp = maxWidth.value)
        val ratio = if (cover) box.ratio.coerceIn(1f, 2f) else box.ratio
        Box(
            Modifier.fillMaxWidth().aspectRatio(ratio).then(if (cover) Modifier else Modifier.clip(PlainShapes.medium))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable {
                    when {
                        covered || waiting -> MediaReveals.reveal(ctx.articleId)
                        else -> ctx.onOpenPicture(index)
                    }
                }
                .testTag("article-picture-$index"),
            contentAlignment = Alignment.Center,
        ) {
            when {
                covered || waiting -> MediaCoverBadge(
                    if (covered) Icons.Filled.VisibilityOff else Icons.Outlined.Image,
                    title = stringResource(if (covered) R.string.media_sensitive else R.string.media_tap_to_load),
                )
                failure != null -> MediaFailedMark(failure!!)
                else -> SubcomposeAsyncImage(
                    model = url, contentDescription = alt.ifBlank { null },
                    contentScale = if (cover) ContentScale.Crop else ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                    onSuccess = { r -> MediaRatios.put(url, r.result.image.width, r.result.image.height); learned = MediaRatios[url] },
                    onError = { e -> failure = MediaFailures.of(e.result.throwable, torActive) },
                )
            }
        }
    } }
}

/** An article that could not be found; [action] is the one way on below the text, if any. */
@Composable
internal fun ArticleMissing(action: (@Composable () -> Unit)?) {
    Column(Modifier.fillMaxSize().padding(Spacing.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(stringResource(R.string.article_missing), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("article-missing"))
        if (action != null) {
            Spacer(Modifier.height(Spacing.l))
            action()
        }
    }
}
