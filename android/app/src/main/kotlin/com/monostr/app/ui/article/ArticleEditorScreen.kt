package com.monostr.app.ui.article

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Title
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.monostr.app.R
import com.monostr.app.data.ThemeMode
import com.monostr.app.ui.common.GuardedAlertDialog
import com.monostr.app.ui.common.GuardedModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import com.monostr.app.ui.common.LoadingScreen
import com.monostr.app.ui.common.LocalAddressLoader
import com.monostr.app.ui.common.LocalOpenArticle
import com.monostr.app.ui.common.LocalOpenList
import com.monostr.app.ui.common.LocalQuoteLoader
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import com.monostr.app.ui.common.LocalRootMessages
import com.monostr.app.ui.common.MonostrSnackbarHost
import com.monostr.app.ui.common.resolve
import com.monostr.app.ui.theme.LocalThemeChoice
import com.monostr.app.ui.theme.MonostrTheme
import com.monostr.app.ui.theme.PlainShapes
import com.monostr.app.ui.theme.Spacing
import com.monostr.app.ui.theme.isDark
import com.monostr.nostr.model.AddressRef
import com.monostr.nostr.model.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Identity only: snapshotFlow's equality check on it is a reference compare, never one of the body's characters. */
private class BodyValue(@Suppress("unused") val text: CharSequence)

/** The preview's parsed article: built off the main thread when the author switches to «Preview». */
internal class PreviewDoc(val preview: ArticlePreview, val blocks: List<MdBlock>, val minutes: Int, val pictures: List<String>) {
    companion object {
        // the reader's own fallbacks: whatever the parser throws, the text still shows as one paragraph
        fun of(p: ArticlePreview): PreviewDoc {
            val perfT = System.nanoTime()
            val blocks = runCatching { ArticleMarkdown.parse(p.body) }
                .getOrElse { if (p.body.isBlank()) emptyList() else listOf(MdBlock.Paragraph(MdText(p.body.trim(), emptyList()))) }
            val minutes = runCatching { ArticleMarkdown.readingMinutes(p.body) }.getOrDefault(1)
            if (com.monostr.nostr.PerfTrace.enabled) com.monostr.nostr.PerfTrace.mark("article preview parsed ${(System.nanoTime() - perfT) / 1_000_000}ms ${p.body.length} chars")
            return PreviewDoc(p, blocks, minutes, picturesOf(p.cover, blocks))
        }
    }
}

/**
 * Spec 2026-12-06 «Editor»: cover, title, summary, hashtags and the Markdown body, a format bar above the keyboard and a
 * «Write | Preview» switch; the preview draws with the reader's blocks in the reader's look. Back and ✕ keep the draft.
 * A first publish offers «Share as note» ([onShare], the editor is left by it) or «Done» ([onClose]); a published edit closes.
 */
@Composable
fun ArticleEditorScreen(
    onClose: () -> Unit,
    onShare: (AddressRef) -> Unit,
    vm: ArticleEditorViewModel = hiltViewModel(),
    /** The mode of a first composition; a screen restored after process death comes back in its saved mode (tests start there). */
    initialPreview: Boolean = false,
) {
    var preview by rememberSaveable { mutableStateOf(initialPreview) }
    val app = LocalThemeChoice.current
    val appDark = isDark(app.mode)
    // the preview takes the reader's paper, as ArticleScreen does; writing keeps the app theme
    val readerDark = app.readerDark ?: appDark
    val readerMode = if (readerDark) (if (app.mode == ThemeMode.BLACK) ThemeMode.BLACK else ThemeMode.DARK) else ThemeMode.LIGHT
    val view = LocalView.current
    DisposableEffect(appDark) {
        onDispose {
            // the nested theme may have set the bar icons for the reader's paper; the app theme does not re-run on the way back
            val window = (view.context as? android.app.Activity)?.window
            if (window != null) WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !appDark
                isAppearanceLightNavigationBars = !appDark
            }
        }
    }
    MonostrTheme(if (preview) readerMode else app.mode, app.accent, app.customHue, sepia = preview && app.readerSepia) {
        EditorContent(vm, preview, onPreview = { preview = it }, onClose, onShare)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorContent(vm: ArticleEditorViewModel, preview: Boolean, onPreview: (Boolean) -> Unit, onClose: () -> Unit, onShare: (AddressRef) -> Unit) {
    val controller = vm.controller
    val ui by controller.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val root = LocalRootMessages.current
    val savedText = stringResource(R.string.article_editor_saved)
    // the screen's own fields; the controller holds the values, so a rotation fills them again from it
    val title = remember { TextFieldState() }
    val summary = remember { TextFieldState() }
    val hashtags = remember { TextFieldState() }
    var leaving by remember { mutableStateOf(false) }
    // a save failed on the way out: the screen stayed and said so, a second back leaves without waiting for another try
    var saveFailed by remember { mutableStateOf(false) }
    val locked = ui.sending || ui.loading

    // a send in flight is not cut off: leaving would cancel it
    val leave: () -> Unit = {
        if (!leaving && !ui.sending) {
            leaving = true
            if (saveFailed) onClose() else scope.launch {
                val outcome = controller.leave()
                // the save may resume on its own thread (an unconfined effect context); navigation needs the main one
                withContext(Dispatchers.Main.immediate) {
                    if (outcome == LeaveOutcome.FAILED) {
                        saveFailed = true
                        leaving = false
                    } else {
                        if (outcome == LeaveOutcome.SAVED) root?.show(savedText)
                        onClose()
                    }
                }
            }
        }
    }
    BackHandler(onBack = leave)
    // leaving the app saves at once, not two seconds later; a failure there shows as the autosave's does
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { scope.launch { controller.leave(quiet = true) } }
    // a published edit closes the screen, a first publish offers the share sheet first; a draft kept for text typed during
    // the send is no «Saved as draft»
    LaunchedEffect(ui.published) {
        val p = ui.published
        if (p != null && !p.firstPublish && !leaving) {
            leaving = true
            onClose()
        }
    }
    LaunchedEffect(ui.message, ui.missing) {
        val m = ui.message ?: return@LaunchedEffect
        // a missing article is the screen's content, not a passing note
        if (ui.missing) return@LaunchedEffect
        snackbar.showSnackbar(m.resolve(context))
        controller.messageShown()
    }
    LaunchedEffect(ui.loading) {
        if (ui.loading) return@LaunchedEffect
        val start = controller.ui.value
        title.setTextAndPlaceCursorAtEnd(start.title)
        summary.setTextAndPlaceCursorAtEnd(start.summary)
        hashtags.setTextAndPlaceCursorAtEnd(start.hashtags)
        // only the author's changes reach the controller, so opening a draft does not rewrite it
        launch { snapshotFlow { title.text.toString() }.collect { if (it != controller.ui.value.title) controller.setTitle(it) } }
        launch { snapshotFlow { summary.text.toString() }.collect { if (it != controller.ui.value.summary) controller.setSummary(it) } }
        launch { snapshotFlow { hashtags.text.toString() }.collect { if (it != controller.ui.value.hashtags) controller.setHashtags(it) } }
        // constant work per change, a cursor move included: a fresh token per new value, so no compare of the text; whether
        // anything changed is decided once per debounced save, against what the file holds
        launch { snapshotFlow { BodyValue(controller.body.text) }.drop(1).collect { controller.bodyChanged() } }
    }
    var doc by remember { mutableStateOf<PreviewDoc?>(null) }
    // keyed on loading too: a screen restored in «Preview» parses the draft once it is read, not the empty one before
    LaunchedEffect(preview, ui.loading) {
        doc = null
        if (!preview || ui.loading) return@LaunchedEffect
        val p = controller.preview()
        doc = withContext(Dispatchers.Default) { PreviewDoc.of(p) }
    }
    val images = remember { PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly) }
    val pickPicture = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { controller.addPicture(it.toString()) } }
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { controller.setCover(it.toString()) } }

    Scaffold(
        modifier = Modifier.testTag("article-editor"),
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = leave, modifier = Modifier.testTag("editor-close")) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.action_close)) } },
                title = { if (!ui.missing) ModeSwitch(preview, enabled = !ui.loading, onPreview = onPreview) },
                actions = {
                    if (!ui.missing) Button(
                        onClick = { controller.publish() },
                        enabled = ui.canPublish && !ui.sending,
                        modifier = Modifier.padding(end = Spacing.m).testTag("editor-publish"),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        if (ui.sending) {
                            CircularProgressIndicator(Modifier.size(16.dp).testTag("editor-sending"), strokeWidth = 2.dp)
                            Spacer(Modifier.width(Spacing.s))
                        }
                        Text(stringResource(R.string.article_editor_publish), style = MaterialTheme.typography.labelLarge)
                    }
                },
            )
        },
        snackbarHost = { MonostrSnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            when {
                ui.loading -> LoadingScreen()
                ui.missing -> ArticleMissing {
                    Button(onClick = leave, modifier = Modifier.testTag("editor-missing-back"), shape = MaterialTheme.shapes.medium) { Text(stringResource(R.string.action_back)) }
                }
                preview -> Box(Modifier.weight(1f)) { Preview(doc, vm, controller.identifier) }
                else -> {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.l, vertical = Spacing.s)) {
                        CoverTile(ui.cover, enabled = !locked, onPick = { pickCover.launch(images) }, onRemove = controller::removeCover)
                        Spacer(Modifier.size(Spacing.m))
                        Field(title, R.string.article_editor_title, MaterialTheme.typography.titleLarge, locked, "editor-title", singleLine = true)
                        Field(summary, R.string.article_editor_summary, MaterialTheme.typography.bodyMedium, locked, "editor-summary")
                        Field(hashtags, R.string.article_editor_hashtags, MaterialTheme.typography.bodyMedium, locked, "editor-tags", singleLine = true)
                        HorizontalDivider(Modifier.padding(vertical = Spacing.s))
                        Field(controller.body, R.string.article_editor_body, MaterialTheme.typography.bodyLarge, locked, "editor-body", minHeight = 200)
                    }
                    // an upload's progress above the bar; the text field stays usable meanwhile
                    ui.uploading?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().testTag("editor-uploading")) }
                    HorizontalDivider()
                    FormatBar(enabled = !locked, onEdit = controller::format, onPicture = { pickPicture.launch(images) })
                }
            }
        }
    }
    if (ui.sizeWarning) GuardedAlertDialog(
        onDismissRequest = controller::sizeWarningDismissed,
        text = { Text(stringResource(R.string.article_editor_large)) },
        confirmButton = { TextButton(onClick = { controller.publish(confirmedSize = true) }, modifier = Modifier.testTag("editor-size-publish")) { Text(stringResource(R.string.article_editor_publish_anyway)) } },
        dismissButton = { TextButton(onClick = controller::sizeWarningDismissed, modifier = Modifier.testTag("editor-size-cancel")) { Text(stringResource(R.string.action_cancel)) } },
        modifier = Modifier.testTag("editor-size-warning"),
    )
    // the state lives in the view model, so the sheet comes back after a rotation; once a button is tapped it is gone for good
    val published = ui.published
    if (published != null && published.firstPublish && !leaving) {
        val done = { leaving = true; onClose() }
        ShareSheet(onShare = { leaving = true; onShare(published.ref) }, onDone = done)
    }
}

/** Spec 2026-12-06 «Share as note»: after a first publish; dismissing it is «Done». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareSheet(onShare: () -> Unit, onDone: () -> Unit) {
    GuardedModalBottomSheet(onDismissRequest = onDone, modifier = Modifier.testTag("share-article-sheet"), sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.l).padding(bottom = Spacing.l), verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
            Text(stringResource(R.string.article_editor_published), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = Spacing.s))
            Button(onClick = onShare, modifier = Modifier.fillMaxWidth().testTag("share-article-note"), shape = MaterialTheme.shapes.medium) {
                Text(stringResource(R.string.article_editor_share_note))
            }
            TextButton(onClick = onDone, modifier = Modifier.fillMaxWidth().testTag("share-article-done"), shape = MaterialTheme.shapes.medium) {
                Text(stringResource(R.string.action_done))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModeSwitch(preview: Boolean, enabled: Boolean, onPreview: (Boolean) -> Unit) {
    SingleChoiceSegmentedButtonRow {
        listOf(false to R.string.article_editor_write, true to R.string.article_editor_preview).forEachIndexed { i, (isPreview, label) ->
            SegmentedButton(
                selected = preview == isPreview, onClick = { onPreview(isPreview) }, enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index = i, count = 2, baseShape = MaterialTheme.shapes.medium),
                modifier = Modifier.testTag(if (isPreview) "editor-mode-preview" else "editor-mode-write"),
                // no check mark: the filled segment shows the choice and the bar has little room
                icon = {},
            ) { Text(stringResource(label), maxLines = 1) }
        }
    }
}

/** A frameless field like the note composer's: the text looks as it will, the label shows while it is empty. */
@Composable
private fun Field(state: TextFieldState, @StringRes placeholder: Int, style: TextStyle, readOnly: Boolean, tag: String, singleLine: Boolean = false, minHeight: Int = 0) {
    val textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface)
    BasicTextField(
        state = state,
        readOnly = readOnly,
        textStyle = textStyle,
        lineLimits = if (singleLine) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = Modifier.fillMaxWidth().heightIn(min = minHeight.dp).padding(vertical = Spacing.s).testTag(tag),
        decorator = { inner ->
            Box {
                if (state.text.isEmpty()) Text(stringResource(placeholder), style = textStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                inner()
            }
        },
    )
}

@Composable
private fun CoverTile(cover: String?, enabled: Boolean, onPick: () -> Unit, onRemove: () -> Unit) {
    val label = stringResource(R.string.article_editor_cover)
    Box(
        Modifier.fillMaxWidth().aspectRatio(2f).clip(PlainShapes.medium).background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(enabled = enabled && cover == null, onClick = onPick).testTag("editor-cover"),
        contentAlignment = Alignment.Center,
    ) {
        if (cover == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            AsyncImage(model = cover, contentDescription = label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            IconButton(
                onClick = onRemove, enabled = enabled,
                modifier = Modifier.align(Alignment.TopEnd).padding(Spacing.xs).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), PlainShapes.large).testTag("editor-cover-remove"),
            ) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.article_editor_cover_remove)) }
        }
    }
}

@Composable
private fun FormatBar(enabled: Boolean, onEdit: ((String, Int, Int) -> Edit) -> Unit, onPicture: () -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.s)) {
        BarButton(Icons.Filled.Title, R.string.article_editor_heading, "heading", enabled) { onEdit(MarkdownEdits::heading) }
        BarButton(Icons.Filled.FormatBold, R.string.article_editor_bold, "bold", enabled) { onEdit(MarkdownEdits::bold) }
        BarButton(Icons.Filled.FormatItalic, R.string.article_editor_italic, "italic", enabled) { onEdit(MarkdownEdits::italic) }
        BarButton(Icons.Filled.FormatQuote, R.string.article_editor_quote, "quote", enabled) { onEdit(MarkdownEdits::quote) }
        BarButton(Icons.AutoMirrored.Filled.FormatListBulleted, R.string.article_editor_list, "list", enabled) { onEdit(MarkdownEdits::list) }
        BarButton(Icons.Filled.Link, R.string.article_editor_link, "link", enabled) { onEdit(MarkdownEdits::link) }
        BarButton(Icons.Outlined.Image, R.string.article_editor_picture, "picture", enabled, onPicture)
    }
}

@Composable
private fun BarButton(icon: ImageVector, @StringRes label: Int, name: String, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag("editor-bar-$name")) {
        Icon(icon, contentDescription = stringResource(label))
    }
}

/** The article as the reader will show it; links and pictures do nothing here, the author is writing, not reading. */
@Composable
private fun Preview(doc: PreviewDoc?, vm: ArticleEditorViewModel, id: String) {
    if (doc == null) {
        // a long body may take longer than a frame to parse
        LinearProgressIndicator(Modifier.fillMaxWidth().testTag("editor-preview-parsing"))
        return
    }
    val self by vm.self.collectAsStateWithLifecycle()
    val link = MaterialTheme.colorScheme.primary
    val codeBg = MaterialTheme.colorScheme.surfaceVariant
    val noteLabel = stringResource(R.string.note_ref_label)
    val addressLabel = stringResource(R.string.address_ref_label)
    val invoiceLabel = stringResource(R.string.invoice_inline)
    val ctx = remember(doc, link, codeBg) {
        RenderContext(
            text = ArticleTextStyle(link, noteLabel, addressLabel, emptyMap(), codeBg, invoiceLabel),
            actions = ArticleLinkActions(onUrl = {}, onHashtag = {}, onProfile = {}, onNote = {}, onAddress = {}),
            articleId = id,
            sensitive = false,
            pictures = doc.pictures,
            onOpenPicture = {},
            onOpenProfile = {},
            onOpenNote = {},
            onHashtag = {},
            allowForeign = false,
            // nothing the draft names reaches a relay before Publish: cards stay placeholders
            inertCards = true,
        )
    }
    val p = doc.preview
    // and should a card or link still come up, it finds no loader, no navigation and no browser
    CompositionLocalProvider(
        LocalAddressLoader provides null, LocalQuoteLoader provides null,
        LocalOpenArticle provides null, LocalOpenList provides null, LocalUriHandler provides NoUris,
    ) {
        LazyColumn(Modifier.fillMaxSize().testTag("editor-preview")) {
            item(key = "header") { ArticleHeader(p.cover, p.title, self.shownName, self.picture, p.publishedAt, doc.minutes, ctx, onOpenAuthor = {}) }
            items(doc.blocks.size, key = { "b$it" }) { i ->
                ReaderColumn(Modifier.padding(horizontal = Spacing.l, vertical = Spacing.s)) { BlockView(doc.blocks[i], ctx) }
            }
        }
    }
}

/** A browser that opens nothing: for cards shown while writing (the preview, the note composer's article card). */
internal object NoUris : UriHandler {
    override fun openUri(uri: String) = Unit
}
