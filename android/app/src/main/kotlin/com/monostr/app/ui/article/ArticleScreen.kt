package com.monostr.app.ui.article

import android.text.format.DateUtils
import com.monostr.app.ui.common.MonostrSnackbarHost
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Image
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.monostr.app.data.ThemeMode
import com.monostr.app.ui.theme.LocalThemeChoice
import com.monostr.app.ui.theme.MonostrTheme
import com.monostr.app.ui.theme.isDark
import kotlinx.coroutines.launch
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.widthIn
import com.monostr.app.ui.theme.MonostrFonts
import com.monostr.app.ui.theme.PlainShapes
import com.monostr.app.ui.theme.Spacing
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil3.compose.SubcomposeAsyncImage
import com.monostr.app.R
import com.monostr.app.session.NostrSession
import com.monostr.app.ui.common.AddressCard
import com.monostr.app.ui.common.Avatar
import com.monostr.app.ui.common.LocalOpenArticle
import com.monostr.app.ui.common.LocalOpenList
import com.monostr.app.ui.common.LocalAllowForeign
import com.monostr.app.ui.common.LocalTorActive
import androidx.compose.runtime.CompositionLocalProvider
import com.monostr.app.ui.common.LoadingScreen
import com.monostr.app.ui.common.MessageSnackbar
import com.monostr.app.ui.common.BookmarkActions
import com.monostr.app.ui.common.NoteActionRow
import com.monostr.app.ui.common.NoteCard
import com.monostr.app.ui.feed.target
import com.monostr.app.ui.common.NoteMenu
import com.monostr.app.ui.common.ShowRepliesRow
import com.monostr.app.ui.common.MutedRow
import com.monostr.app.ui.common.VisibleNotes
import com.monostr.app.ui.common.noteMenu
import com.monostr.app.ui.thread.ThreadRow
import com.monostr.app.ui.thread.visibleRows
import com.monostr.app.ui.common.WordHiddenRow
import com.monostr.app.ui.common.NoteLinks
import com.monostr.app.ui.common.NoteSpan
import com.monostr.app.ui.common.QuoteCard
import com.monostr.app.ui.media.LocalMediaSettings
import com.monostr.app.ui.media.MediaBoxes
import com.monostr.app.ui.media.MediaFailedMark
import com.monostr.app.ui.media.MediaFailure
import com.monostr.app.ui.media.MediaFailures
import com.monostr.app.ui.media.MediaCoverBadge
import com.monostr.app.ui.media.MediaRatios
import com.monostr.app.ui.media.MediaReveals
import com.monostr.app.ui.tips.TipSheetFactory
import com.monostr.app.ui.tips.TipSheetHost
import com.monostr.app.ui.tips.TippersDialog
import com.monostr.nostr.model.AddressLinks
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Article
import com.monostr.nostr.model.NoteAddress
import com.monostr.nostr.model.Note
import dagger.hilt.android.lifecycle.HiltViewModel
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import com.monostr.app.translate.ArticleTranslationUi
import com.monostr.app.translate.ArticleTranslator
import com.monostr.app.translate.LanguageDetector
import com.monostr.app.translate.TranslateRouter
import com.monostr.app.translate.TranslationSettingsStore
import com.monostr.app.translate.TranslationState
import com.monostr.app.ui.common.LocalNoteTranslator
import com.monostr.app.ui.common.TranslateRow
import javax.inject.Inject

@HiltViewModel
class ArticleViewModel @Inject constructor(
    session: NostrSession,
    handle: SavedStateHandle,
    factory: TipSheetFactory,
    translationSettings: TranslationSettingsStore,
    private val readerTheme: ReaderThemeStore,
    detector: LanguageDetector,
    translateRouter: TranslateRouter,
) : androidx.lifecycle.ViewModel() {
    /** Taken first: the ViewModel is made at the route's first composition, the "article shown" mark counts from here. */
    private val openedAt = System.nanoTime() / 1_000_000
    private val ready = session.requireReady()
    val naddr: String = handle["naddr"] ?: ""
    val allowForeign: Boolean = handle["foreign"] ?: true
    // an undecodable link is kind 0: the controller answers «not found» without asking anyone
    val ref: AddressRef = NoteAddress.decode(naddr) ?: AddressRef(0, "", "")
    val decorations = factory.decorations(viewModelScope)
    val tipSheet = factory.tipSheet(viewModelScope)
    /** Spec 2026-11-03 «Articles»: in this screen's scope, so leaving the reader cancels the requests; each call's timeout follows its length. */
    val translator = ArticleTranslator(translationSettings, detector, translateRouter, viewModelScope)
    val controller = ArticleController(
        ref, ready.addresses, ready.profiles, ready.publish, decorations, ready.counts, viewModelScope,
        mentions = com.monostr.app.ui.common.MentionResolver(ready.profiles, viewModelScope, kotlinx.coroutines.Dispatchers.Default),
        own = ready.ownReactions, muted = ready.muted, allowForeign = allowForeign,
        replies = ready.articleReplies, deletions = ready.deletions, visibility = ready.visibility, afterDelete = ready.afterNoteDelete,
        bookmarks = BookmarkActions(ready.bookmarks, viewModelScope, background = ready.engine.backgroundScope, sendGate = ready.sendGate),
        mute = ready.mute, muteScope = ready.engine.backgroundScope, translator = translator,
        sendGate = ready.sendGate,
    )
    fun setSwatch(swatch: ReaderSwatch) {
        val (dark, sepia) = swatch.stores()
        viewModelScope.launch { readerTheme.setDark(dark); if (sepia != null) readerTheme.setSepia(sepia) }
    }
    fun setReaderTextStep(step: Int) { viewModelScope.launch { readerTheme.setTextStep(step) } }
    val menu = ready.noteMenu(delete = controller::delete, mute = controller::mute, muteThread = controller::muteThread, unmuteThread = controller::unmuteThread)

    init {
        // once per ViewModel (a rotation keeps it); a cached article is shown before the first frame (Main.immediate)
        controller.start(openedAt)
    }
}

/** What the blocks need besides themselves; one per article. */
private class RenderContext(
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
)

/**
 * Spec 2026-10-29 article reader: cover, title, author row, the Markdown body and the action row. Replies are
 * the next task: [onReply] is the hook. The pictures page in the full-screen viewer through [onOpenMedia].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArticleScreen(
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenThread: (String) -> Unit,
    onOpenArticle: (AddressRef, Boolean) -> Unit,
    onHashtag: (String) -> Unit,
    onOpenMedia: (List<String>, Int) -> Unit,
    /** Comment on the article ([parent] null) or on one of its replies ([parent] = that reply's id). */
    onReply: (AddressRef, String?) -> Unit = { _, _ -> },
    onQuote: (AddressRef) -> Unit = {},
    onQuoteNote: (String) -> Unit = {},
    /** The pictures and videos of a reply, as on the thread screen. */
    onOpenNoteMedia: (String, Int) -> Unit = { _, _ -> },
    onOpenVideo: (String) -> Unit = {},
    vm: ArticleViewModel = hiltViewModel(),
) {
    val app = LocalThemeChoice.current
    val appDark = isDark(app.mode)
    val dark = app.readerDark ?: appDark
    val mode = if (dark) (if (app.mode == ThemeMode.BLACK) ThemeMode.BLACK else ThemeMode.DARK) else ThemeMode.LIGHT
    // the nested theme set the bar icons for the reader; the app theme does not re-run on the way back
    val view = LocalView.current
    DisposableEffect(appDark) {
        onDispose {
            val window = (view.context as? android.app.Activity)?.window
            if (window != null) WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !appDark
                isAppearanceLightNavigationBars = !appDark
            }
        }
    }
    MonostrTheme(mode, app.accent, app.customHue, sepia = app.readerSepia) {
        ArticleScreenContent(
            onBack, onOpenProfile, onOpenThread, onOpenArticle, onHashtag, onOpenMedia, onReply, onQuote, onQuoteNote, onOpenNoteMedia, onOpenVideo,
            dark = dark, app = app, vm = vm,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArticleScreenContent(
    onBack: () -> Unit,
    onOpenProfile: (String) -> Unit,
    onOpenThread: (String) -> Unit,
    onOpenArticle: (AddressRef, Boolean) -> Unit,
    onHashtag: (String) -> Unit,
    onOpenMedia: (List<String>, Int) -> Unit,
    onReply: (AddressRef, String?) -> Unit,
    onQuote: (AddressRef) -> Unit,
    onQuoteNote: (String) -> Unit,
    onOpenNoteMedia: (String, Int) -> Unit,
    onOpenVideo: (String) -> Unit,
    dark: Boolean,
    app: com.monostr.app.ui.theme.ThemeChoice,
    vm: ArticleViewModel,
) {
    val state by vm.controller.state.collectAsStateWithLifecycle()
    val names by vm.controller.names.collectAsStateWithLifecycle()
    val message by vm.controller.message.collectAsStateWithLifecycle()
    val replies by vm.controller.repliesState.collectAsStateWithLifecycle()
    val translation by vm.translator.state.collectAsStateWithLifecycle()
    // a switched app language: the translation follows the new target (the ViewModel outlives the recreated activity)
    val locales = LocalConfiguration.current.locales.toLanguageTags()
    LaunchedEffect(locales) { vm.translator.checkTarget() }
    val snackbar = remember { SnackbarHostState() }
    var tippersFor by remember { mutableStateOf<Note?>(null) }
    var appearanceOpen by rememberSaveable { mutableStateOf(false) }
    val readerAppearance = stringResource(R.string.reader_appearance)
    val uriHandler = LocalUriHandler.current
    MessageSnackbar(message, snackbar, onUnmute = vm.controller::unmute, onShown = vm.controller::clearMessage)
    Scaffold(
        modifier = Modifier.testTag("article-screen"),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.article_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back)) } },
                actions = {
                    IconButton(onClick = { appearanceOpen = true }, modifier = Modifier.testTag("reader-appearance")) {
                        // «Aa» as the icon: the sheet holds colour and text size
                        Text("Aa", style = MaterialTheme.typography.titleMedium, fontFamily = MonostrFonts.serif, modifier = Modifier.semantics { contentDescription = readerAppearance })
                    }
                },
            )
        },
        snackbarHost = { MonostrSnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val s = state) {
                ArticleUi.Loading -> LoadingScreen()
                ArticleUi.Missing -> Column(Modifier.fillMaxSize().padding(Spacing.xl), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text(stringResource(R.string.article_missing), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("article-missing"))
                    // a link that does not decode has nothing to open
                    if (vm.ref.kind == Article.KIND) {
                        Spacer(Modifier.height(Spacing.l))
                        Button(onClick = { runCatching { uriHandler.openUri(AddressLinks.web(vm.ref)) } }, modifier = Modifier.testTag("article-open-browser"), shape = MaterialTheme.shapes.medium) {
                            Text(stringResource(R.string.article_open_browser))
                        }
                    }
                }
                ArticleUi.Muted -> Box(Modifier.fillMaxSize().padding(Spacing.xl), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.mute_quote_placeholder), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("article-muted"))
                }
                ArticleUi.Deleted -> Box(Modifier.fillMaxSize().padding(Spacing.xl), contentAlignment = Alignment.Center) {
                    Text(stringResource(R.string.article_deleted), style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("article-deleted"))
                }
                is ArticleUi.Shown -> Reader(
                    s, translation, vm.translator, names, replies, vm.controller, vm.menu, onOpenProfile, onOpenThread, onOpenArticle, vm.allowForeign, onHashtag, onOpenMedia,
                    onLike = { vm.controller.like(s.note.note) },
                    onReact = { e -> vm.controller.react(s.note.note, e) },
                    onRepost = { vm.controller.repost(s.note.note) },
                    onReply = { onReply(s.article.ref, null) },
                    onReplyTo = { onReply(s.article.ref, it) },
                    onQuoteNote = onQuoteNote,
                    onOpenNoteMedia = onOpenNoteMedia,
                    onOpenVideo = onOpenVideo,
                    onTipNote = { vm.tipSheet.open(it) },
                    onShowTippersFor = { tippersFor = it },
                    onQuote = { onQuote(s.article.ref) },
                    onTip = { vm.tipSheet.open(s.article.asNote()) },
                    onShowTippers = { tippersFor = s.article.asNote() },
                )
            }
        }
    }
    if (appearanceOpen) ReaderAppearanceSheet(
        app = app, dark = dark,
        onSwatch = { vm.setSwatch(it) }, onTextStep = vm::setReaderTextStep, onDismiss = { appearanceOpen = false },
    )
    TipSheetHost(vm.tipSheet)
    tippersFor?.let { TippersDialog(it, load = vm.decorations::tippers, onDismiss = { tippersFor = null }) }
}

@Composable
private fun Reader(
    s: ArticleUi.Shown,
    translation: ArticleTranslationUi,
    translator: ArticleTranslator,
    names: Map<String, String>,
    replies: ArticleReplies,
    controller: ArticleController,
    menu: NoteMenu,
    onOpenProfile: (String) -> Unit,
    onOpenThread: (String) -> Unit,
    onOpenArticle: (AddressRef, Boolean) -> Unit,
    allowForeign: Boolean,
    onHashtag: (String) -> Unit,
    onOpenMedia: (List<String>, Int) -> Unit,
    onLike: () -> Unit,
    onReact: (String) -> Unit,
    onRepost: () -> Unit,
    onReply: () -> Unit,
    onReplyTo: (String) -> Unit,
    onQuoteNote: (String) -> Unit,
    onOpenNoteMedia: (String, Int) -> Unit,
    onOpenVideo: (String) -> Unit,
    onTipNote: (Note) -> Unit,
    onShowTippersFor: (Note) -> Unit,
    onQuote: () -> Unit,
    onTip: () -> Unit,
    onShowTippers: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val link = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val noteLabel = stringResource(R.string.note_ref_label)
    val addressLabel = stringResource(R.string.address_ref_label)
    val invoiceLabel = stringResource(R.string.invoice_inline)
    val invoiceCopied = stringResource(R.string.invoice_copied)
    val context = androidx.compose.ui.platform.LocalContext.current
    val article = s.article
    val ctx = remember(s.article.event.id, names, link, codeBg, s.pictures, allowForeign) {
        RenderContext(
            text = ArticleTextStyle(link, noteLabel, addressLabel, names, codeBg, invoiceLabel),
            actions = ArticleLinkActions(
                onUrl = { runCatching { uriHandler.openUri(it) } },
                onUrlAsk = { u -> runCatching { (uriHandler as? com.monostr.app.ui.common.GuardedUriHandler)?.openUriAsking(u) ?: uriHandler.openUri(u) } },
                onHashtag = onHashtag,
                onProfile = onOpenProfile,
                onNote = onOpenThread,
                onAddress = { ref ->
                    val (target, foreign) = embedTarget(ref, allowForeign)
                    if (ref.kind == Article.KIND) onOpenArticle(target, foreign) else runCatching { uriHandler.openUri(AddressLinks.web(target)) }
                },
                onInvoice = { com.monostr.app.ui.common.openInvoice(context, it, invoiceCopied) },
            ),
            articleId = article.event.id,
            sensitive = article.contentWarning != null,
            pictures = s.pictures,
            onOpenPicture = { i -> onOpenMedia(s.pictures, i) },
            onOpenProfile = onOpenProfile,
            onOpenNote = onOpenThread,
            onHashtag = onHashtag,
            allowForeign = allowForeign,
        )
    }
    // Spec 8: cards and links inside a reader opened from a direct message follow the same rule as the reader itself
    val parentOpen = LocalOpenArticle.current
    val parentOpenList = LocalOpenList.current
    val scopedOpen = remember(parentOpen, allowForeign) {
        if (allowForeign || parentOpen == null) parentOpen else { ref: AddressRef, _: Boolean -> val (r, f) = embedTarget(ref, false); parentOpen(r, f) }
    }
    CompositionLocalProvider(LocalOpenArticle provides scopedOpen, LocalOpenList provides parentOpenList.takeIf { allowForeign }, LocalAllowForeign provides allowForeign) {
    val listState = rememberLazyListState()
    // backlog 28: muted strand heads the user tapped open, for this screen only (the account stays muted)
    var shownMuted by rememberSaveable { mutableStateOf(emptySet<String>()) }
    // a strand head only a mute hides stays as a muted row while its child shows (thread screen); a tap shows it here
    // backlog 130: notes a muted word hides group into one row like the thread's; «Show» opens them for this visit.
    // Built once per change, not on every frame of the reader.
    val byId = remember(replies, shownMuted) {
        val base = replies.items.associateBy { it.note.id } + replies.muted.filterKeys { it in shownMuted }
        if (replies.wordHidden.isEmpty()) base else base + replies.wordHidden.filterKeys { it in shownMuted }.mapValues { it.value.note }
    }
    val rows = remember(replies.rows, byId.keys, replies.wordHidden.keys) {
        if (replies.wordHidden.isEmpty()) replies.rows else visibleRows(replies.rows, byId.keys, replies.wordHidden.keys)
    }
    val childIds = remember(replies.rows) { replies.rows.mapNotNullTo(HashSet()) { (it as? ThreadRow.Child)?.id } }
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("article-body")) {
        // the translation keeps the block structure: same count, each block shows its translation once it arrived
        val blocks = translation.blocks?.takeIf { it.size == s.blocks.size && translation.row !is TranslationState.Original } ?: s.blocks
        item(key = "header") { Header(s, ctx, onOpenProfile, translation, translator) }
        items(blocks.size, key = { "b$it" }) { i ->
            ReaderColumn(Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s)) { BlockView(blocks[i], ctx) }
        }
        item(key = "actions") {
            Column(Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s)) {
                HorizontalDivider(Modifier.padding(bottom = Spacing.xs))
                NoteActionRow(
                    note = s.note, shown = s.note.note,
                    onReply = onReply, onRepost = onRepost, onQuote = onQuote,
                    onLike = onLike, onBookmark = controller::bookmarkArticle, onTip = onTip, onShowTippers = onShowTippers,
                    spread = true, onReact = onReact,
                )
                HorizontalDivider()
            }
        }
        // the replies: the thread screen's rows, after the text; a spinner until they loaded, nothing when there are none
        if (!replies.loaded) item(key = "replies-loading") {
            Box(Modifier.fillMaxWidth().padding(Spacing.l).testTag("article-replies-loading"), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
            }
        }
        itemsIndexed(rows, key = { _, row -> row.id }) { i, row ->
            val next = rows.getOrNull(i + 1)
            if (row is ThreadRow.More) {
                ShowRepliesRow(onClick = { onOpenThread(row.open) })
            } else if (row is ThreadRow.WordHidden) {
                WordHiddenRow(row.ids.size, onShow = { shownMuted = shownMuted + row.ids }, lineAbove = row.ids.first() in childIds, lineBelow = next is ThreadRow.Child)
            } else {
                val n = byId[row.id]
                val lineBelow = row is ThreadRow.Reply && row.lineBelow && (next is ThreadRow.Child || (next is ThreadRow.WordHidden && next.ids.first() in childIds))
                if (n == null && row.id in replies.muted) {
                    MutedRow(lineAbove = false, lineBelow = lineBelow, onShow = { shownMuted = shownMuted + row.id })
                } else if (n != null) {
                    NoteCard(
                        note = n,
                        replyContext = false,
                        onOpen = { onOpenThread(n.note.id) },
                        onOpenProfile = onOpenProfile,
                        onReply = { onReplyTo(n.note.id) },
                        onLike = { controller.like(n.target) },
                        onReact = { e -> controller.react(n.target, e) },
                        onRepost = { controller.repost(n.target) },
                        onQuote = { onQuoteNote(n.target.id) },
                        onTip = { onTipNote(n.target) },
                        onShowTippers = { onShowTippersFor(n.target) },
                        onHashtag = onHashtag,
                        onOpenNote = onOpenThread,
                        onBookmark = { controller.bookmark(n.target) },
                        onOpenMedia = onOpenNoteMedia,
                        onOpenVideo = onOpenVideo,
                        names = names,
                        menu = menu,
                        collapsed = true,
                        lineAbove = row is ThreadRow.Child,
                        lineBelow = lineBelow,
                        mutedWord = replies.wordHidden[row.id]?.word,
                        // the reader's route answers every comment it lists under its own article, the second level too
                        canReply = true,
                    )
                }
            }
            if (next == null || next is ThreadRow.Reply || (next is ThreadRow.WordHidden && next.ids.first() !in childIds)) HorizontalDivider()
        }
    }
    VisibleNotes(listState, controller::visible)
    }
}

@Composable
private fun Header(s: ArticleUi.Shown, ctx: RenderContext, onOpenProfile: (String) -> Unit, translation: ArticleTranslationUi, translator: ArticleTranslator) {
    val article = s.article
    val author = s.note.author
    val title = translation.title?.takeIf { translation.row !is TranslationState.Original } ?: article.title
    Column {
        article.image?.let { ArticlePicture(it, ctx, 0, Modifier.fillMaxWidth().testTag("article-cover"), cover = true) }
        ReaderColumn(Modifier.padding(horizontal = Spacing.l, vertical = Spacing.m)) {
          Column {
            Text(title, style = ReaderType.title(), modifier = Modifier.testTag("article-title"))
            Row(Modifier.padding(top = Spacing.m).clickable { onOpenProfile(article.event.pubkey) }.testTag("article-author"), verticalAlignment = Alignment.CenterVertically) {
                Avatar(author.picture, size = 40.dp)
                Spacer(Modifier.width(Spacing.m))
                Column {
                    // the byline in spaced capitals, like a newspaper (2026-10-30)
                    Text(author.shownName.uppercase(), style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.08.em), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val date = DateUtils.formatDateTime(LocalContext.current, article.publishedAt * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH)
                    Text(
                        date + " · " + pluralStringResource(R.plurals.article_read_time, s.minutes, s.minutes),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            ArticleTranslateRows(translation, translator, article.event.id.take(8))
          }
        }
    }
}

/**
 * The reader's book typography (2026-10-30, «Feuilleton»): Newsreader for title, headings and text; code, tables, cards
 * and the replies below keep the app's faces.
 */
private object ReaderType {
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
private fun ReaderColumn(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().then(modifier)) { content() }
    }
}

@Composable
private fun BlockView(block: MdBlock, ctx: RenderContext, quote: Boolean = false) {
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
                    Text(if (block.ordered) "${block.start + i}." else "•", style = if (quote) ReaderType.quote() else ReaderType.body(), modifier = Modifier.widthIn(min = 28.dp * ReaderText.scale(LocalThemeChoice.current.readerTextStep)))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Spacing.xs)) { item.forEach { BlockView(it, ctx, quote) } }
                }
            }
        }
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

/** A paragraph that is one `nostr:note`/`naddr` token on its own is the same card a note shows; anything else is text. */
@Composable
private fun ParagraphView(block: MdBlock.Paragraph, ctx: RenderContext, quote: Boolean = false) {
    val own = if (block.text.spans.isEmpty()) NoteLinks.annotate(block.text.text.trim()).singleOrNull() else null
    when {
        own is NoteSpan.AddressRef && own.text.startsWith("nostr:", ignoreCase = true) -> {
            val (ref, foreign) = embedTarget(own.ref, ctx.allowForeign)
            AddressCard(ref, ctx.text.names, onOpenProfile = ctx.onOpenProfile, sensitive = ctx.sensitive, allowForeign = foreign)
        }
        own is NoteSpan.NoteRef && own.text.startsWith("nostr:", ignoreCase = true) ->
            QuoteCard(own.noteId, emptyList(), ctx.text.names, onOpenNote = ctx.onOpenNote, onOpenProfile = ctx.onOpenProfile, onHashtag = ctx.onHashtag)
        else -> Text(richText(block.text, ctx), style = if (quote) ReaderType.quote() else ReaderType.body())
    }
}

@Composable
private fun richText(text: MdText, ctx: RenderContext) = remember(text, ctx) { articleText(text, ctx.text, ctx.actions) }

@Composable
private fun TableView(block: MdBlock.Table, ctx: RenderContext) {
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
private fun ArticlePicture(url: String, ctx: RenderContext, index: Int, modifier: Modifier, alt: String = "", cover: Boolean = false) {
    val settings = LocalMediaSettings.current
    val revealed by MediaReveals.revealed.collectAsStateWithLifecycle()
    val covered = settings.blurSensitive && ctx.sensitive && ctx.articleId !in revealed
    val waiting = !covered && settings.mediaOnTap && ctx.articleId !in revealed
    var learned by remember(url) { mutableStateOf(MediaRatios[url]) }
    var failure by remember(url) { mutableStateOf<MediaFailure?>(null) }
    val torActive = LocalTorActive.current
    BoxWithConstraints(modifier) {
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
    }
}

/**
 * Spec 2026-11-03 «Articles»: under the author row, so it shows without scrolling: the notes' «Translate» / progress /
 * «Translation failed · Retry», then «Translated by host · Show original», and once «Some parts could not be translated»
 * (with «Retry» when a request failed mid-way). The tap goes through the notes' consent sheet; nothing without
 * [LocalNoteTranslator] (isolated UI tests).
 */
@Composable
private fun ArticleTranslateRows(translation: ArticleTranslationUi, translator: ArticleTranslator, id8: String) {
    val consent = LocalNoteTranslator.current ?: return
    if (translation.row == TranslationState.None) return
    val onTranslate = { consent.withConsent(translator::translateWhenApplied) }
    Column(Modifier.padding(top = Spacing.s)) {
        TranslateRow(translation.row, id8, onTranslate = onTranslate, onOriginal = translator::showOriginal, onTranslation = translator::showTranslation)
        TranslateRow(translation.row, id8, onTranslate = onTranslate, onOriginal = translator::showOriginal, onTranslation = translator::showTranslation, belowText = true)
        if (translation.partial && translation.row is TranslationState.Shown) {
            Row(Modifier.padding(top = Spacing.xs).testTag("translate-partial-$id8"), verticalAlignment = Alignment.CenterVertically) {
                val style = MaterialTheme.typography.labelMedium
                Text(stringResource(R.string.translate_partial), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false))
                if (translation.canRetry) {
                    Text(" · ", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        stringResource(R.string.translate_retry), style = style, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(role = Role.Button, onClick = onTranslate).testTag("translate-partial-retry-$id8"),
                    )
                }
            }
        }
    }
}
