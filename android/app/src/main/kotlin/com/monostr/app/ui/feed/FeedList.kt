package com.monostr.app.ui.feed

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.monostr.app.R
import com.monostr.app.ui.common.Avatar
import com.monostr.app.ui.common.HideOnScrollState
import com.monostr.app.ui.common.KeepAtTop
import com.monostr.app.ui.common.MessageSnackbar
import com.monostr.app.ui.common.NoteCard
import com.monostr.app.ui.common.NoteMenu
import com.monostr.app.ui.common.MutedRow
import com.monostr.app.ui.common.WordHiddenRow
import com.monostr.app.ui.common.PendingRow
import com.monostr.app.ui.common.ShowBarsWhenStuck
import com.monostr.app.ui.common.ShowRepliesRow
import com.monostr.app.ui.common.UnavailableRow
import com.monostr.app.ui.common.ChainCardRow
import com.monostr.app.ui.common.AddressCard
import com.monostr.app.ui.common.VisibleNotes
import com.monostr.app.ui.theme.Spacing
import com.monostr.nostr.model.Note
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where taps in a note list lead: the same on the home feed, its list tabs and the list screen. */
class NoteNav(
    val onOpenThread: (String) -> Unit,
    val onOpenProfile: (String) -> Unit,
    val onReply: (String) -> Unit,
    val onQuote: (String) -> Unit,
    val onHashtag: (String) -> Unit,
    val onOpenMedia: (String, Int) -> Unit,
    val onOpenVideo: (String) -> Unit,
    val onTip: (Note) -> Unit,
    val onShowTippers: (Note) -> Unit,
)

/**
 * One feed's notes with pull-to-refresh, conversation blocks (spec 2026-10-16 §3), paging and the feed's
 * snackbar messages; the home feed's tabs and the list screen each pass their own [feed] and [listState].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeedList(
    feed: FeedController,
    listState: LazyListState,
    menu: NoteMenu,
    nav: NoteNav,
    emptyText: String,
    snackbar: SnackbarHostState,
    hide: HideOnScrollState,
    header: LazyListScope.() -> Unit = {},
    /** Spec 2026-10-27 §5: with no notes the [header] stands alone instead of [emptyText] (the discover block). */
    headerWhenEmpty: Boolean = false,
    /** The key of the header's first row when it has one: a header that appears above the notes keeps the list at its top. */
    headerTopKey: Any? = null,
    /** Non-null: the "No new notes" pill also offers "Discover people" (home feed, fewer than 20 follows, suggestions hidden). */
    onDiscover: (() -> Unit)? = null,
) {
    val state by feed.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val names by feed.names.collectAsStateWithLifecycle()
    MessageSnackbar(state.message, snackbar, onUnmute = feed::unmute, onShown = feed::clearMessage)
    ShowBarsWhenStuck(hide, listState, hasList = !state.loading && state.entries.isNotEmpty())
    // the first load already shows the large spinner; the refresh it starts must not add the small one on top
    PullToRefreshBox(isRefreshing = state.refreshing && !state.loading, onRefresh = feed::refresh, modifier = Modifier.fillMaxSize().testTag("feed-refresh")) {
        if (state.loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else if (state.entries.isEmpty() && headerWhenEmpty) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("feed-list")) { header() }
        } else if (state.entries.isEmpty()) {
            // scrollable so pull-to-refresh works on the empty state too
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.xxl), contentAlignment = Alignment.Center) { Text(emptyText, textAlign = TextAlign.Center) }
        } else {
            // backlog 28: muted ancestors the user tapped open, for this screen only (the account stays muted)
            var shownMuted by rememberSaveable { mutableStateOf(emptySet<String>()) }
            // like the notifications (bug 25): new notes arriving above (live, a refresh, "to the top") show when the list stands at its top
            KeepAtTop(listState, headerTopKey ?: state.entries.first().note.id)
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("feed-list")) {
                header()
                items(state.entries, key = { it.note.id }) { n ->
                    // spec 2026-10-16 §3: a reply stands under the notes above it, joined by the thread line (X's conversation block)
                    val chain = state.chains[n.note.id]
                    Column(Modifier.testTag(if (chain != null) "conversation-${n.note.id.take(8)}" else "entry-${n.note.id.take(8)}")) {
                        chain?.ancestors?.forEachIndexed { i, id ->
                            val above = i > 0
                            val a = state.ancestors[id] ?: state.mutedAncestors[id]?.takeIf { id in shownMuted }
                                ?: state.wordAncestors[id]?.note?.takeIf { id in shownMuted }
                            val article = state.articles[id]
                            if (article != null) ChainCardRow(lineBelow = true) { AddressCard(article, names, onOpenProfile = nav.onOpenProfile, modifier = Modifier.testTag("feed-article-root")) }
                            else if (a == null && id in state.pending) PendingRow(lineAbove = above, lineBelow = true)
                            else if (a == null && id in state.mutedAncestors) MutedRow(lineAbove = above, lineBelow = true, onShow = { shownMuted = shownMuted + id })
                            else if (a == null && id in state.wordAncestors) WordHiddenRow(1, onShow = { shownMuted = shownMuted + id }, lineAbove = above, lineBelow = true)
                            else if (a == null) UnavailableRow(lineAbove = above, lineBelow = true)
                            else NoteCard(
                                note = a,
                                onOpen = { nav.onOpenThread(a.target.id) },
                                onOpenProfile = nav.onOpenProfile,
                                onReply = { nav.onReply(a.target.id) },
                                onLike = { feed.like(a) },
                                onReact = { e -> feed.react(a.target, e) },
                                onRepost = { feed.repost(a) },
                                onQuote = { nav.onQuote(a.target.id) },
                                onTip = { nav.onTip(a.target) },
                                onShowTippers = { nav.onShowTippers(a.target) },
                                onBookmark = { feed.bookmark(a) },
                                onHashtag = nav.onHashtag,
                                onOpenNote = nav.onOpenThread,
                                onOpenMedia = nav.onOpenMedia,
                                onOpenVideo = nav.onOpenVideo,
                                names = names,
                                menu = menu,
                                replyContext = false,
                                lineAbove = above,
                                lineBelow = true,
                                // shown on tap: the line says which word hid it
                                mutedWord = state.wordAncestors[id]?.word,
                            )
                            if (i == 0 && chain.cut) ShowRepliesRow(onClick = { nav.onOpenThread(n.target.id) })
                        }
                        NoteCard(
                            note = n,
                            onOpen = { nav.onOpenThread(n.target.id) },
                            onOpenProfile = nav.onOpenProfile,
                            onReply = { nav.onReply(n.target.id) },
                            onLike = { feed.like(n) },
                            onReact = { e -> feed.react(n.target, e) },
                            onRepost = { feed.repost(n) },
                            onQuote = { nav.onQuote(n.target.id) },
                            onTip = { nav.onTip(n.target) },
                            onShowTippers = { nav.onShowTippers(n.target) },
                            onBookmark = { feed.bookmark(n) },
                            onHashtag = nav.onHashtag,
                            onOpenNote = nav.onOpenThread,
                            onOpenMedia = nav.onOpenMedia,
                            onOpenVideo = nav.onOpenVideo,
                            names = names,
                            menu = menu,
                            replyContext = chain == null,
                            lineAbove = chain != null,
                        )
                    }
                    HorizontalDivider()
                }
                item { LaunchedEffect(state.notes.size) { feed.loadMore() } }
            }
            // X's "new posts": live notes above wait here; a tap shows them on top and takes the list there
            if (state.newAbove.isNotEmpty()) {
                NewNotesPill(
                    state.newAbove,
                    onClick = {
                        feed.showNew()
                        scope.launch { if (listState.firstVisibleItemIndex > 30) listState.scrollToItem(0) else listState.animateScrollToItem(0) }
                    },
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = Spacing.s),
                )
            }
            // BCG wish 2026-11-17: a pull that brought nothing says so for a moment instead of only stopping the spinner
            if (state.nothingNew && state.newAbove.isEmpty()) {
                LaunchedEffect(Unit) {
                    delay(NOTHING_NEW_MS)
                    feed.clearNothingNew()
                }
                NothingNewPill(
                    onDiscover = onDiscover?.let { open ->
                        {
                            feed.clearNothingNew()
                            open()
                            scope.launch { listState.animateScrollToItem(0) }
                        }
                    },
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = Spacing.s),
                )
            }
            VisibleNotes(listState, feed::visible)
        }
    }
}


private const val NOTHING_NEW_MS = 2_500L

/** "No new notes" after a pull that brought nothing; neutral, unlike the accent "New notes"; with [onDiscover] a tap opens the suggestions. */
@Composable
private fun NothingNewPill(onDiscover: (() -> Unit)?, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.feed_nothing_new)
    val action = stringResource(R.string.feed_nothing_new_discover)
    val content: @Composable () -> Unit = {
        Row(Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            if (onDiscover != null) {
                Text(" · ", style = MaterialTheme.typography.labelLarge)
                Text(action, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
    val a11y = Modifier.semantics {
        contentDescription = if (onDiscover != null) "$label. $action" else label
        liveRegion = LiveRegionMode.Polite
    }.testTag("feed-nothing-new")
    if (onDiscover != null) {
        Surface(
            onClick = onDiscover, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 4.dp, modifier = modifier.then(a11y), content = content,
        )
    } else {
        Surface(
            shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 4.dp, modifier = modifier.then(a11y), content = content,
        )
    }
}

/** X's "new posts" pill: up to three faces of the waiting notes and "New notes"; a tap shows them. */
@Composable
private fun NewNotesPill(waiting: List<NoteUi>, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.feed_new_notes)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shadowElevation = 4.dp,
        modifier = modifier.semantics { contentDescription = label }.testTag("feed-new-notes"),
    ) {
        Row(Modifier.padding(start = Spacing.m, end = Spacing.l, top = Spacing.s, bottom = Spacing.s), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.ArrowUpward, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Spacing.s))
            // the faces overlap a little, like X
            Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
                waiting.map { it.author }.distinctBy { it.pubkey }.take(3).forEach { p ->
                    Avatar(p.picture, size = 24.dp, modifier = Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape))
                }
            }
            Spacer(Modifier.width(Spacing.s))
            Text(label, style = MaterialTheme.typography.labelLarge)
        }
    }
}
