package com.monostr.app

import androidx.compose.ui.geometry.Offset
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.monostr.app.nav.Routes
import com.monostr.app.translate.TranslationState
import com.monostr.app.ui.article.ArticleMenuKeys
import com.monostr.app.ui.article.ArticleScreen
import com.monostr.app.ui.article.ArticleViewModel
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.monostr.app.data.PrefsRelayStore
import com.monostr.app.session.NostrSessionEntryPoint
import com.monostr.nostr.model.AddressRef
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.test.assertTextContains
import androidx.core.os.LocaleListCompat
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import com.monostr.app.translate.Languages
import com.monostr.app.translate.TranslationMode
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.Contact
import rust.nostr.sdk.EventBuilder
import rust.nostr.sdk.Keys
import rust.nostr.sdk.Kind
import rust.nostr.sdk.Metadata
import rust.nostr.sdk.Tag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction

/**
 * Spec 2026-10-29 article reader: a tap on an article card in the feed opens the reader (title and a heading of
 * the Markdown body), and the like publishes a kind 7 with the article's `a` tag to the loopback relay. The article
 * sits in the local database; nothing leaves the device.
 */
@RunWith(AndroidJUnit4::class)
class ArticleScreenTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val secret = "0000000000000000000000000000000000000000000000000000000000000001"
    private val me = Keys.parse(secret)
    /** The test account's own settings file: the fixed key logs into the file it left on earlier runs. */
    private val myPrefs get() = entry.accountPrefs().storeFor(me.publicKey().toHex())
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val entry get() = EntryPointAccessors.fromApplication(ctx, NostrSessionEntryPoint::class.java)
    private fun nodes(tag: String) = rule.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes()

    @After fun restore() {
        runBlocking {
            runCatching { entry.session().applyRelays(PrefsRelayStore.DEFAULT_RELAYS) }
            runCatching { entry.session().logout() }
        }
    }

    private fun reachFeed() {
        rule.waitUntil(30_000) { nodes("login-secret").isNotEmpty() || nodes("fab-compose").isNotEmpty() || nodes("setup-skip").isNotEmpty() }
        if (nodes("login-secret").isNotEmpty()) {
            rule.onNodeWithTag("login-secret").performTextInput(secret)
            rule.onNodeWithTag("login-secret-button").performSemanticsAction(SemanticsActions.OnClick)
            rule.waitUntil(30_000) { nodes("fab-compose").isNotEmpty() || nodes("setup-skip").isNotEmpty() }
        }
        if (nodes("setup-skip").isNotEmpty()) {
            rule.onNodeWithTag("setup-skip").performClick()
            rule.waitUntil(15_000) { nodes("fab-compose").isNotEmpty() }
        }
    }

    private fun showInFeed(text: String) {
        var attempts = 0
        while (rule.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() && attempts < 4) {
            rule.onNodeWithTag("feed-refresh").performTouchInput { swipeDown() }
            attempts++
            runCatching { rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() } }
        }
    }

    @Test
    fun cardOpensReaderAndLikePublishesWithCoordinate() {
        runBlocking { runCatching { entry.session().logout() } }
        reachFeed()
        val ready = entry.session().requireReady()
        val alice = Keys.generate()
        val bob = Keys.generate()
        val ts = System.currentTimeMillis()
        val d = "reader-$ts"
        val article = EventBuilder(Kind(30023u), "# Heading $ts\n\nSome **bold** body text.")
            .tags(listOf(Tag.parse(listOf("d", d)), Tag.parse(listOf("title", "Reader article $ts"))))
            .signWithKeys(bob)
        val ref = AddressRef(30023, bob.publicKey().toHex(), d)
        val note = EventBuilder.textNote("read this $ts\n\nnostr:${ref.toBech32()}").signWithKeys(alice)
        LoopbackRelay().use { relay ->
            runBlocking {
                entry.session().applyRelays(listOf(relay.url))
                ready.engine.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me))
                ready.engine.save(EventBuilder.metadata(Metadata.fromJson("""{"name":"alice-art-$ts"}""")).signWithKeys(alice))
                ready.engine.save(article)
                ready.engine.save(note)
            }
            showInFeed("read this $ts")
            val card = "address-card-${d.take(8)}"
            rule.onNodeWithTag("feed-list").performScrollToNode(hasTestTag(card))
            rule.waitUntil(15_000) { nodes("address-card-generic").isNotEmpty() }
            // the card frame (not the person row) opens the reader: tapped at its top edge, since the person row sits
            // right above the bottom edge and took a tap 4 dp above it (2026-10-30: the test opened bob's profile)
            rule.onNodeWithTag(card).performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
            rule.waitUntil(15_000) { nodes("article-screen").isNotEmpty() && nodes("article-title").isNotEmpty() }
            assertTrue(rule.onAllNodesWithText("Reader article $ts").fetchSemanticsNodes().isNotEmpty())
            rule.waitUntil(15_000) { rule.onAllNodesWithText("Heading $ts").fetchSemanticsNodes().isNotEmpty() }

            val like = "note-like-${article.id().toHex().take(8)}"
            rule.onNodeWithTag("article-body").performScrollToNode(hasTestTag(like))
            rule.onNodeWithTag(like).performClick()
            rule.waitUntil(15_000) { relay.events.any { it.contains("\"kind\":7") && it.contains(ref.coordinate) } }
            assertTrue("the like names the author", relay.events.any { it.contains("\"kind\":7") && it.contains(bob.publicKey().toHex()) })
        }
    }

    /**
     * A comment on a comment names the article only as its root: the thread route cannot answer it, but the reader knows
     * its article, so every comment it lists offers Reply, the second level too.
     */
    @Test
    fun secondLevelCommentInReaderOffersReply() {
        runBlocking { runCatching { entry.session().logout() } }
        reachFeed()
        val ready = entry.session().requireReady()
        val alice = Keys.generate()
        val bob = Keys.generate()
        val carol = Keys.generate()
        val ts = System.currentTimeMillis()
        val d = "nested-$ts"
        val article = EventBuilder(Kind(30023u), "# Nested $ts\n\nBody.")
            .tags(listOf(Tag.parse(listOf("d", d)), Tag.parse(listOf("title", "Nested article $ts"))))
            .signWithKeys(bob)
        val ref = AddressRef(30023, bob.publicKey().toHex(), d)
        val bobHex = bob.publicKey().toHex()
        val top = EventBuilder(Kind(1111u), "first level $ts").tags(listOf(
            listOf("A", ref.coordinate), listOf("E", article.id().toHex()), listOf("K", "30023"), listOf("P", bobHex),
            listOf("a", ref.coordinate), listOf("e", article.id().toHex()), listOf("k", "30023"), listOf("p", bobHex),
        ).map { Tag.parse(it) }).signWithKeys(alice)
        val nested = EventBuilder(Kind(1111u), "second level $ts").tags(listOf(
            listOf("A", ref.coordinate), listOf("E", article.id().toHex()), listOf("K", "30023"), listOf("P", bobHex),
            listOf("e", top.id().toHex()), listOf("k", "1111"), listOf("p", alice.publicKey().toHex()),
        ).map { Tag.parse(it) }).signWithKeys(carol)
        val note = EventBuilder.textNote("nested here $ts\n\nnostr:${ref.toBech32()}").signWithKeys(alice)
        LoopbackRelay().use { relay ->
            runBlocking {
                entry.session().applyRelays(listOf(relay.url))
                ready.engine.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me))
                ready.engine.save(article)
                ready.engine.save(top)
                ready.engine.save(nested)
                ready.engine.save(note)
            }
            showInFeed("nested here $ts")
            val card = "address-card-${d.take(8)}"
            rule.onNodeWithTag("feed-list").performScrollToNode(hasTestTag(card))
            rule.onNodeWithTag(card).performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
            rule.waitUntil(15_000) { nodes("article-screen").isNotEmpty() && nodes("article-title").isNotEmpty() }
            val nestedRow = "note-row-${nested.id().toHex().take(8)}"
            rule.waitUntil(15_000) {
                runCatching { rule.onNodeWithTag("article-body").performScrollToNode(hasTestTag(nestedRow)) }.isSuccess
            }
            assertTrue("the first level offers Reply", nodes("note-reply-${top.id().toHex().take(8)}").isNotEmpty())
            val reply = "note-reply-${nested.id().toHex().take(8)}"
            assertTrue("the second level offers Reply", nodes(reply).isNotEmpty())
            rule.onNodeWithTag(reply).performClick()
            rule.waitUntil(15_000) { nodes("compose-text").isNotEmpty() }
            rule.onNodeWithTag("compose-text").performTextInput("answer $ts")
            rule.onNodeWithTag("compose-send").performClick()
            // the article route's comment: the article is the root, the second level the parent
            rule.waitUntil(15_000) { relay.events.any { it.contains("answer $ts") } }
            val sent = JSONArray(relay.events.first { it.contains("answer $ts") }).getJSONObject(1)
            assertEquals(1111, sent.getInt("kind"))
            val tags = sent.getJSONArray("tags").let { a -> (0 until a.length()).map { i -> a.getJSONArray(i).let { t -> (0 until t.length()).map(t::getString) } } }
            assertTrue("$tags", tags.containsAll(listOf(
                listOf("A", ref.coordinate), listOf("K", "30023"), listOf("P", bobHex),
                listOf("e", nested.id().toHex()), listOf("k", "1111"), listOf("p", carol.publicKey().toHex()),
            )))
        }
    }

    /**
     * Backlog 51: the sun/moon icon in the reader's top bar switches the reader's theme (the icon and its description
     * flip), stores the choice once for all articles, and the app behind keeps its own theme.
     */
    @Test
    fun appearanceSheet_switchesReaderOnly_andPersistsAcrossArticles() {
        val key = booleanPreferencesKey("reader_dark")
        runBlocking { myPrefs.edit { it.remove(key) } }
        runBlocking { runCatching { entry.session().logout() } }
        reachFeed()
        val ready = entry.session().requireReady()
        val alice = Keys.generate()
        val bob = Keys.generate()
        val ts = System.currentTimeMillis()
        val refs = (1..2).map { AddressRef(30023, bob.publicKey().toHex(), "rt$it-$ts") }
        val articles = refs.mapIndexed { i, r ->
            EventBuilder(Kind(30023u), "# Heading${i + 1} $ts\n\nBody text.")
                .tags(listOf(Tag.parse(listOf("d", r.identifier)), Tag.parse(listOf("title", "Theme article ${i + 1} $ts"))))
                .signWithKeys(bob)
        }
        val notes = refs.mapIndexed { i, r -> EventBuilder.textNote("themed${i + 1} $ts\n\nnostr:${r.toBech32()}").signWithKeys(alice) }
        try {
            LoopbackRelay().use { relay ->
                runBlocking {
                    entry.session().applyRelays(listOf(relay.url))
                    ready.engine.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me))
                    ready.engine.save(EventBuilder.metadata(Metadata.fromJson("""{"name":"alice-rt-$ts"}""")).signWithKeys(alice))
                    articles.forEach { ready.engine.save(it) }
                    notes.forEach { ready.engine.save(it) }
                }
                fun open(i: Int) {
                    showInFeed("themed$i $ts")
                    val card = "address-card-${refs[i - 1].identifier.take(8)}"
                    rule.onNodeWithTag("feed-list").performScrollToNode(hasTestTag(card))
                    rule.waitUntil(15_000) { nodes("address-card-generic").isNotEmpty() }
                    rule.onNodeWithTag(card).performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
                    rule.waitUntil(15_000) { nodes("article-title").isNotEmpty() }
                    rule.waitUntil(15_000) { nodes("reader-appearance").isNotEmpty() }
                }
                open(1)
                // nothing stored yet: the reader follows the app (the emulator runs light)
                assertEquals(null, runBlocking { entry.readerTheme().dark.first() })
                assertEquals(1, runBlocking { entry.readerTheme().textStep.first() })
                // the Aa sheet is composed only once opened
                assertTrue(nodes("reader-swatch-sepia").isEmpty())
                rule.onNodeWithTag("reader-appearance").performClick()
                rule.waitUntil(10_000) { nodes("reader-swatch-sepia").isNotEmpty() }
                rule.onNodeWithTag("reader-swatch-sepia").performClick()
                rule.waitUntil(10_000) { runBlocking { entry.readerTheme().sepia.first() } }
                assertEquals(false, runBlocking { entry.readerTheme().dark.first() })
                rule.onNodeWithTag("reader-text-larger").performClick()
                rule.waitUntil(10_000) { runBlocking { entry.readerTheme().textStep.first() } == 2 }
                rule.onNodeWithTag("reader-swatch-dark").performClick()
                rule.waitUntil(10_000) { runBlocking { entry.readerTheme().dark.first() } == true }
                androidx.test.espresso.Espresso.pressBack()
                androidx.test.espresso.Espresso.pressBack()
                rule.waitUntil(15_000) { nodes("feed-list").isNotEmpty() }
                // the second article opens with the stored choice, not the app's
                open(2)
                assertEquals(true, runBlocking { entry.readerTheme().dark.first() })
            }
        } finally {
            runBlocking { myPrefs.edit { it.remove(key); it.remove(booleanPreferencesKey("reader_sepia")); it.remove(androidx.datastore.preferences.core.intPreferencesKey("reader_text_step")) } }
        }
    }

    /**
     * Backlog 102: the sepia choice of Settings › Appearance (the swatch buttons `reader-swatch-*`, the same as in the reader's sheet) lives in the
     * [com.monostr.app.ui.article.ReaderThemeStore]; with it on, the reader still opens. The colours themselves are pinned
     * by the unit tests (`ReaderSepiaTest`: contrast, and `monostrColorScheme` paints the paper in light only).
     */
    @Test
    fun sepia_persistsAndReaderStillOpens() {
        val key = booleanPreferencesKey("reader_sepia")
        runBlocking { myPrefs.edit { it.remove(key) } }
        runBlocking { runCatching { entry.session().logout() } }
        reachFeed()
        val ready = entry.session().requireReady()
        val alice = Keys.generate()
        val bob = Keys.generate()
        val ts = System.currentTimeMillis()
        val ref = AddressRef(30023, bob.publicKey().toHex(), "sepia-$ts")
        val article = EventBuilder(Kind(30023u), "# Sepia heading $ts\n\nBody text.")
            .tags(listOf(Tag.parse(listOf("d", ref.identifier)), Tag.parse(listOf("title", "Sepia article $ts"))))
            .signWithKeys(bob)
        val note = EventBuilder.textNote("sepia note $ts\n\nnostr:${ref.toBech32()}").signWithKeys(alice)
        try {
            assertFalse(runBlocking { entry.readerTheme().sepia.first() })
            runBlocking { entry.readerTheme().setSepia(true) }
            assertTrue(runBlocking { entry.readerTheme().sepia.first() })
            LoopbackRelay().use { relay ->
                runBlocking {
                    entry.session().applyRelays(listOf(relay.url))
                    ready.engine.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me))
                    ready.engine.save(EventBuilder.metadata(Metadata.fromJson("""{"name":"alice-sepia-$ts"}""")).signWithKeys(alice))
                    ready.engine.save(article)
                    ready.engine.save(note)
                }
                showInFeed("sepia note $ts")
                val card = "address-card-${ref.identifier.take(8)}"
                rule.onNodeWithTag("feed-list").performScrollToNode(hasTestTag(card))
                rule.waitUntil(15_000) { nodes("address-card-generic").isNotEmpty() }
                rule.onNodeWithTag(card).performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
                rule.waitUntil(15_000) { nodes("article-title").isNotEmpty() }
                assertTrue(runBlocking { entry.readerTheme().sepia.first() })
            }
        } finally {
            runBlocking { myPrefs.edit { it.remove(key) } }
        }
    }

    /**
     * Spec 2026-11-03 «Articles»: a French article offers «Translate» under the author row; after the consent sheet the
     * title and the first paragraph show the translation (a MockWebServer as the own server), the Markdown link inside it
     * still opens alice's profile, and its URL never went to the server.
     */
    @Test
    fun frenchArticleTranslatesWithWorkingLink() {
        val l = LocaleListCompat.getAdjustedDefault()
        val target = Languages.target((0 until l.size()).mapNotNull { l[it] })
        assumeTrue("the reader's language is French", target != "fr")
        val words = mapOf(
            "Le marché du matin" to "Der Markt am Morgen",
            "Bonjour à tous" to "Hallo zusammen",
            "aujourd'hui il fait très beau et nous allons tous ensemble au marché ce matin" to "heute ist das Wetter schön",
            "Le pain est encore chaud et les fromages sentent très bon dans toute la rue" to "das Brot ist noch warm",
        )
        val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                bodies += body
                val q = JSONObject(body).getJSONArray("q")
                val out = JSONArray()
                for (i in 0 until q.length()) out.put(words.entries.fold(q.getString(i)) { t, (fr, de) -> t.replace(fr, de) })
                return MockResponse().setHeader("Content-Type", "application/json").setBody(JSONObject().put("translatedText", out).toString())
            }
        }
        server.start()
        runBlocking { runCatching { entry.session().logout() } }
        // logged out the stores write the global file, which an account that already has a file never adopts
        entry.accountPrefs().activate(me.publicKey().toHex())
        try {
            runBlocking {
                myPrefs.edit { it.remove(booleanPreferencesKey("translate.consent")) }
                entry.translationSettings().setCustomUrl("http://127.0.0.1:${server.port}")
                entry.translationSettings().setMode(TranslationMode.CUSTOM)
            }
            reachFeed()
            val ready = entry.session().requireReady()
            val alice = Keys.generate()
            val bob = Keys.generate()
            val ts = System.currentTimeMillis()
            val d = "fr-$ts"
            val npub = alice.publicKey().toBech32()
            val content = "[Bonjour à tous](nostr:$npub) aujourd'hui il fait très beau et nous allons tous ensemble au marché ce matin.\n\n" +
                "Le pain est encore chaud et les fromages sentent très bon dans toute la rue.\n\n```\nval code = 1\n```"
            val article = EventBuilder(Kind(30023u), content)
                .tags(listOf(Tag.parse(listOf("d", d)), Tag.parse(listOf("title", "Le marché du matin"))))
                .signWithKeys(bob)
            val id8 = article.id().toHex().take(8)
            val ref = AddressRef(30023, bob.publicKey().toHex(), d)
            val note = EventBuilder.textNote("lisez $ts\n\nnostr:${ref.toBech32()}").signWithKeys(alice)
            LoopbackRelay().use { relay ->
                runBlocking {
                    entry.session().applyRelays(listOf(relay.url))
                    ready.engine.save(EventBuilder.contactList(listOf(Contact(alice.publicKey(), null, null))).signWithKeys(me))
                    ready.engine.save(EventBuilder.metadata(Metadata.fromJson("""{"name":"alice-fr-$ts"}""")).signWithKeys(alice))
                    ready.engine.save(article)
                    ready.engine.save(note)
                }
                showInFeed("lisez $ts")
                val card = "address-card-${d.take(8)}"
                rule.onNodeWithTag("feed-list").performScrollToNode(hasTestTag(card))
                rule.waitUntil(15_000) { nodes("address-card-generic").isNotEmpty() }
                rule.onNodeWithTag(card).performTouchInput { click(Offset(centerX, 4.dp.toPx())) }
                rule.waitUntil(15_000) { nodes("article-title").isNotEmpty() }

                // detected on the device; the first tap asks for consent and sends nothing
                rule.waitUntil(15_000) { nodes("translate-$id8").isNotEmpty() }
                rule.onNodeWithTag("translate-$id8", useUnmergedTree = true).performClick()
                rule.waitUntil(5_000) { nodes("translate-consent").isNotEmpty() }
                val articleBody = ctx.getString(R.string.translate_consent_body_article, "127.0.0.1")
                assertTrue("the sheet speaks of the article", rule.onAllNodesWithText(articleBody).fetchSemanticsNodes().isNotEmpty())
                assertEquals(0, server.requestCount)
                rule.onNodeWithTag("translate-consent-translate").performClick()

                rule.waitUntil(15_000) { nodes("translated-by-$id8").isNotEmpty() }
                rule.onNodeWithTag("article-title").assertTextContains("Der Markt am Morgen")
                rule.waitUntil(5_000) { rule.onAllNodesWithText("Hallo zusammen", substring = true).fetchSemanticsNodes().isNotEmpty() }
                assertTrue(rule.onAllNodesWithText("das Brot ist noch warm", substring = true).fetchSemanticsNodes().isNotEmpty())
                assertTrue("partial note only when something failed", nodes("translate-partial-$id8").isEmpty())
                assertFalse("the link's URL never leaves the phone", bodies.any { npub in it })
                assertFalse("code blocks are not sent", bodies.any { "val code" in it })
                assertTrue(bodies.any { "<a data-i=" in it })

                // the link inside the translated paragraph still opens the profile
                rule.onNode(androidx.compose.ui.test.hasText("Hallo zusammen", substring = true)).performTouchInput { click(Offset(8.dp.toPx(), 10.dp.toPx())) }
                rule.waitUntil(15_000) { nodes("profile-menu").isNotEmpty() }
            }
        } finally {
            runBlocking {
                entry.translationSettings().setMode(TranslationMode.MONOSTR)
                entry.translationSettings().setCustomUrl("")
                myPrefs.edit { it.remove(booleanPreferencesKey("translate.consent")) }
            }
            server.shutdown()
        }
    }

    /**
     * Final review 7a: the real reader on its real route, opened by an naddr with a relay hint, with [foreign] as the route
     * says; «Quote» of a selected passage hands this ref to the composer. Only the reader's own relay permission decides
     * whether the hint travels: from a message (foreign = false) it must not.
     */
    private fun quotedRefOpenedWith(foreign: Boolean): AddressRef {
        runBlocking { runCatching { entry.session().logout() } }
        entry.accountPrefs().activate(me.publicKey().toHex())
        reachFeed()
        val ready = entry.session().requireReady()
        val bob = Keys.generate()
        val d = "quote-hint-${System.currentTimeMillis()}"
        val text = "The harbour lights came on one by one while the ferry waited for the last passengers to board."
        val article = EventBuilder(Kind(30023u), text)
            .tags(listOf(Tag.parse(listOf("d", d)), Tag.parse(listOf("title", "Harbour evening"))))
            .signWithKeys(bob)
        val opened = AddressRef(30023, bob.publicKey().toHex(), d, listOf("wss://relay.example.com"))
        val menu = RecordingMenu()
        var quoted: AddressRef? = null
        LoopbackRelay().use { relay ->
            runBlocking {
                entry.session().applyRelays(listOf(relay.url))
                ready.engine.save(article)
            }
            rule.runOnUiThread {
                rule.activity.setContent {
                    CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) {
                        MaterialTheme {
                            val nav = rememberNavController()
                            NavHost(nav, startDestination = "home") {
                                composable("home") { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.testTag("home")) }
                                composable(
                                    "article/{naddr}?foreign={foreign}",
                                    arguments = listOf(navArgument("naddr") { type = NavType.StringType }, navArgument("foreign") { type = NavType.BoolType; defaultValue = true }),
                                ) {
                                    ArticleScreen(
                                        onBack = {}, onOpenProfile = {}, onOpenThread = {}, onOpenArticle = { _, _ -> }, onHashtag = {}, onOpenMedia = { _, _ -> },
                                        onQuotePassage = { ref, _ -> quoted = ref },
                                    )
                                }
                            }
                            androidx.compose.runtime.LaunchedEffect(Unit) { nav.navigate(Routes.article(opened.toBech32(), foreign)) }
                        }
                    }
                }
            }
            rule.waitUntil(15_000) { nodes("article-screen").isNotEmpty() && nodes("article-body").isNotEmpty() }
            val words = "ferry waited"
            rule.waitUntil(10_000) { rule.onAllNodesWithText(words, substring = true).fetchSemanticsNodes().isNotEmpty() }
            rule.onAllNodes(hasText(words, substring = true))[0].performTouchInput { longClick(Offset(20.dp.toPx(), centerY)) }
            rule.waitUntil(5_000) { menu.components?.any { (it as? TextContextMenuItem)?.key == ArticleMenuKeys.QUOTE } == true }
            rule.runOnIdle { menu.click(ArticleMenuKeys.QUOTE) }
            rule.waitUntil(5_000) { quoted != null }
        }
        return quoted!!
    }

    @Test
    fun aQuoteFromAReaderOpenedInAMessageNamesNoRelayHint() {
        val ref = quotedRefOpenedWith(foreign = false)
        assertEquals(emptyList<String>(), ref.relays)
    }

    @Test
    fun aQuoteFromAReaderOpenedElsewhereKeepsThePublicRelayHint() {
        // the other side of the same call site: a reader that may name foreign hints passes them on
        val ref = quotedRefOpenedWith(foreign = true)
        assertEquals(listOf("wss://relay.example.com"), ref.relays)
    }

    /**
     * Backlog 137: a translated text is not the article's words, so the real reader offers no «Quote» while the translation shows
     * (only «Copy») and offers it again on the original. The reader runs on its real route with a recording menu in place of the
     * system toolbar; the translation comes from a MockWebServer as the own server.
     */
    @Test
    fun theReaderOffersNoQuoteWhileATranslationShows() {
        val l = LocaleListCompat.getAdjustedDefault()
        val target = Languages.target((0 until l.size()).mapNotNull { l[it] })
        assumeTrue("the reader's language is French", target != "fr")
        val words = mapOf(
            "Le marché du matin" to "Der Markt am Morgen",
            "aujourd'hui il fait très beau et nous allons tous ensemble au marché ce matin" to "heute ist das Wetter schön",
            "Le pain est encore chaud et les fromages sentent très bon dans toute la rue" to "das Brot ist noch warm",
        )
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val q = JSONObject(request.body.readUtf8()).getJSONArray("q")
                val out = JSONArray()
                for (i in 0 until q.length()) out.put(words.entries.fold(q.getString(i)) { t, (fr, de) -> t.replace(fr, de) })
                return MockResponse().setHeader("Content-Type", "application/json").setBody(JSONObject().put("translatedText", out).toString())
            }
        }
        server.start()
        runBlocking { runCatching { entry.session().logout() } }
        entry.accountPrefs().activate(me.publicKey().toHex())
        try {
            runBlocking {
                entry.translationSettings().setCustomUrl("http://127.0.0.1:${server.port}")
                entry.translationSettings().setMode(TranslationMode.CUSTOM)
            }
            reachFeed()
            val ready = entry.session().requireReady()
            val bob = Keys.generate()
            val ts = System.currentTimeMillis()
            val d = "frq-$ts"
            val content = "aujourd'hui il fait très beau et nous allons tous ensemble au marché ce matin.\n\n" +
                "Le pain est encore chaud et les fromages sentent très bon dans toute la rue."
            val article = EventBuilder(Kind(30023u), content)
                .tags(listOf(Tag.parse(listOf("d", d)), Tag.parse(listOf("title", "Le marché du matin"))))
                .signWithKeys(bob)
            val ref = AddressRef(30023, bob.publicKey().toHex(), d)
            val menu = RecordingMenu()
            var vm: ArticleViewModel? = null
            LoopbackRelay().use { relay ->
                runBlocking {
                    entry.session().applyRelays(listOf(relay.url))
                    ready.engine.save(article)
                }
                rule.runOnUiThread {
                    rule.activity.setContent {
                        CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides menu) {
                            MaterialTheme {
                                val nav = rememberNavController()
                                NavHost(nav, startDestination = "home") {
                                    composable("home") { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.testTag("home")) }
                                    composable(
                                        "article/{naddr}?foreign={foreign}",
                                        arguments = listOf(navArgument("naddr") { type = NavType.StringType }, navArgument("foreign") { type = NavType.BoolType; defaultValue = true }),
                                    ) {
                                        val model: ArticleViewModel = hiltViewModel()
                                        vm = model
                                        ArticleScreen(
                                            onBack = {}, onOpenProfile = {}, onOpenThread = {}, onOpenArticle = { _, _ -> }, onHashtag = {}, onOpenMedia = { _, _ -> }, vm = model,
                                        )
                                    }
                                }
                                androidx.compose.runtime.LaunchedEffect(Unit) { nav.navigate(Routes.article(ref.toBech32())) }
                            }
                        }
                    }
                }
                rule.waitUntil(15_000) { nodes("article-screen").isNotEmpty() && nodes("article-body").isNotEmpty() }
                // detection runs in the background: start the translation once it offers one, on the UI thread; the wait only observes
                val model = vm!!
                rule.waitUntil(30_000) { model.translator.state.value.row is TranslationState.Offer }
                rule.runOnUiThread { model.translator.translate() }
                rule.waitUntil(30_000) { model.translator.state.value.row is TranslationState.Shown }
                val translated = "das Brot ist noch warm"
                rule.waitUntil(10_000) { rule.onAllNodesWithText(translated, substring = true).fetchSemanticsNodes().isNotEmpty() }
                fun keysAfterLongPress(text: String): List<Any> {
                    // the first match is the paragraph: the title sits in the header with other words
                    rule.onAllNodes(hasText(text, substring = true))[0].performTouchInput { longClick(Offset(20.dp.toPx(), centerY)) }
                    rule.waitUntil(5_000) { menu.components != null }
                    return menu.components!!.filterIsInstance<TextContextMenuItem>().map { it.key }
                }
                assertEquals("a translation is copied, not quoted", listOf<Any>(ArticleMenuKeys.COPY), keysAfterLongPress(translated))
                // the menu goes with the selection; back to the original text
                rule.runOnIdle { menu.click(ArticleMenuKeys.COPY) }
                rule.waitUntil(5_000) { menu.components == null }
                rule.runOnUiThread { model.translator.showOriginal() }
                val original = "Le pain est encore chaud"
                rule.waitUntil(10_000) { rule.onAllNodesWithText(original, substring = true).fetchSemanticsNodes().isNotEmpty() }
                assertEquals(listOf<Any>(ArticleMenuKeys.COPY, ArticleMenuKeys.QUOTE), keysAfterLongPress(original))
            }
        } finally {
            runBlocking {
                entry.translationSettings().setMode(TranslationMode.MONOSTR)
                entry.translationSettings().setCustomUrl("")
                // this test sets mode and custom url only and never answers the consent sheet; the key is cleared anyway, as the French test does
                myPrefs.edit { it.remove(booleanPreferencesKey("translate.consent")) }
            }
            // «Copy» put the paragraph on the system clipboard
            rule.runOnUiThread { ctx.getSystemService(android.content.ClipboardManager::class.java).clearPrimaryClip() }
            server.shutdown()
        }
    }
}
