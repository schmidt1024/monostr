package com.monostr.app.ui.article

import com.monostr.app.ui.common.MonostrSnackbarHost
import androidx.compose.material.icons.filled.MoreVert
import androidx.lifecycle.repeatOnLifecycle
import com.monostr.app.ui.common.LocalRootMessages
import com.monostr.app.ui.common.resolve
import com.monostr.app.ui.profile.OwnArticleActions
import com.monostr.app.ui.profile.OwnArticleConfirm
import com.monostr.app.ui.profile.OwnArticleMenu
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.monostr.app.ui.theme.MonostrFonts
import com.monostr.app.ui.theme.Spacing
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.monostr.app.R
import com.monostr.app.session.NostrSession
import com.monostr.app.ui.common.LocalOpenArticle
import com.monostr.app.ui.common.LocalOpenList
import com.monostr.app.ui.common.LocalAllowForeign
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
    articleDrafts: com.monostr.app.data.ArticleDraftStore,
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
    /** The active account: only its own articles get the ⋮ with «Edit» and «Delete». */
    val selfPubkey: String = ready.pubkey
    private val own = OwnArticleActions(
        ready.pubkey, ready.publish, articleDrafts, ready.media, background = ready.engine.backgroundScope,
        afterDelete = ready.afterArticleDelete, stored = { ready.addresses.stored(it) }, sendGate = ready.sendGate,
    )
    private val _deleted = kotlinx.coroutines.flow.MutableStateFlow<List<com.monostr.app.ui.common.UiText>?>(null)
    /** Set once a delete went through: the screen says it at the root and closes. */
    val deleted: kotlinx.coroutines.flow.StateFlow<List<com.monostr.app.ui.common.UiText>?> = _deleted
    private var deleting = false

    fun deleteArticle(article: Article) {
        if (article.event.pubkey != selfPubkey || deleting) return
        deleting = true
        viewModelScope.launch {
            try {
                val result = own.delete(article)
                if (result.deleted) _deleted.value = result.messages else controller.say(result.messages.last())
            } finally {
                deleting = false
            }
        }
    }

    init {
        // once per ViewModel (a rotation keeps it); a cached article is shown before the first frame (Main.immediate)
        controller.start(openedAt)
    }
}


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
    /** «Edit» of an own article: the editor on its address. */
    onEditArticle: (AddressRef) -> Unit = {},
    /** Backlog 137: «Quote» of a selected passage; the ref carries the relay hints the quote may name. */
    onQuotePassage: (AddressRef, String) -> Unit = { _, _ -> },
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
            onEditArticle, onQuotePassage, dark = dark, app = app, vm = vm,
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
    onEditArticle: (AddressRef) -> Unit,
    onQuotePassage: (AddressRef, String) -> Unit,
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
    // back from the editor: a published edit replaces the shown version; only an own article, another account's stays as read
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        if (vm.ref.pubkey != vm.selfPubkey) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { vm.controller.resumed() }
    }
    // a delete that went through: said on the screen returned to, the reader closes
    val deleted by vm.deleted.collectAsStateWithLifecycle()
    val root = LocalRootMessages.current
    val context = LocalContext.current
    LaunchedEffect(deleted) {
        val texts = deleted ?: return@LaunchedEffect
        texts.forEach { root?.show(it.resolve(context)) }
        onBack()
    }
    var ownMenu by remember { mutableStateOf(false) }
    var ownAsk by remember { mutableStateOf<Int?>(null) }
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
                    val own = (state as? ArticleUi.Shown)?.article?.takeIf { it.event.pubkey == vm.selfPubkey }
                    if (own != null) {
                        Box {
                            IconButton(onClick = { ownMenu = true }, modifier = Modifier.testTag("reader-own-menu")) {
                                Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.note_menu))
                            }
                            OwnArticleMenu(ownMenu, edited = false, onDismiss = { ownMenu = false }, onEdit = { onEditArticle(own.ref) }, onAsk = { ownAsk = it })
                        }
                        OwnArticleConfirm(ownAsk, onDismiss = { ownAsk = null }, onDelete = { vm.deleteArticle(own) }, onDiscardChanges = {})
                    }
                },
            )
        },
        snackbarHost = { MonostrSnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            when (val s = state) {
                ArticleUi.Loading -> LoadingScreen()
                // a link that does not decode has nothing to open
                ArticleUi.Missing -> ArticleMissing(if (vm.ref.kind != Article.KIND) null else ({
                    Button(onClick = { runCatching { uriHandler.openUri(AddressLinks.web(vm.ref)) } }, modifier = Modifier.testTag("article-open-browser"), shape = MaterialTheme.shapes.medium) {
                        Text(stringResource(R.string.article_open_browser))
                    }
                }))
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
                    onQuotePassage = { onQuotePassage(ArticleQuote.ref(s.article.ref, vm.ref, vm.allowForeign), it) },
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
    onQuotePassage: (String) -> Unit,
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
    // backlog 137 trial: the article's text selects across blocks; header, actions and replies stay out of it
    ArticleSelection(quoteOffered = quoteOffered(translation, s.blocks.size), onQuote = onQuotePassage, modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("article-body")) {
            // the translation keeps the block structure: same count, each block shows its translation once it arrived
            val blocks = translation.blocks?.takeIf { it.size == s.blocks.size && translation.row !is TranslationState.Original } ?: s.blocks
            item(key = "header") { DisableSelection { Header(s, ctx, onOpenProfile, translation, translator) } }
            items(blocks.size, key = { "b$it" }) { i ->
                ReaderColumn(Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s)) { BlockView(blocks[i], ctx) }
            }
            item(key = "actions") { DisableSelection {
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
            } }
            // the replies: the thread screen's rows, after the text; a spinner until they loaded, nothing when there are none
            if (!replies.loaded) item(key = "replies-loading") {
                Box(Modifier.fillMaxWidth().padding(Spacing.l).testTag("article-replies-loading"), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                }
            }
            itemsIndexed(rows, key = { _, row -> row.id }) { i, row -> DisableSelection {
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
            } }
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
    ArticleHeader(
        article.image, title, author.shownName, author.picture, article.publishedAt, s.minutes, ctx,
        onOpenAuthor = { onOpenProfile(article.event.pubkey) },
    ) { ArticleTranslateRows(translation, translator, article.event.id.take(8)) }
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
