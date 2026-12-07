package com.monostr.app

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.monostr.app.nav.Routes
import com.monostr.app.ui.article.ArticleQuote
import com.monostr.app.ui.compose.articlePrefillRef
import com.monostr.nostr.model.AddressRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import rust.nostr.sdk.Keys

/**
 * Backlog 137: the reader's «Quote» reaches the composer through a route argument. The route is the app's own pattern
 * ([Routes.COMPOSE]) in a bare NavHost: reserved characters of the passage (percent, ampersand, hash, question mark, equals sign,
 * emoji, right-to-left text) must come out as they went in.
 */
@RunWith(AndroidJUnit4::class)
class ArticleQuoteRouteTest {
    @get:Rule val rule = createComposeRule()
    private lateinit var nav: NavHostController
    @Volatile private var text: String? = null

    @Test
    fun aPassageWithReservedCharactersReachesTheComposerUnchanged() {
        val ref = AddressRef(30023, Keys.generate().publicKey().toHex(), "quote-route")
        val passage = "100% & #tag ?x=1 😀 שלום"
        rule.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = "home") {
                composable("home") { Box(Modifier.testTag("home")) }
                composable(Routes.COMPOSE, arguments = Routes.composeArguments) {
                    text = it.arguments?.getString("text")
                    Box(Modifier.testTag("composer"))
                }
            }
        }
        val route = Routes.articleQuote(ref, passage)
        assertNotNull(route)
        rule.runOnUiThread { nav.navigate(route!!) }
        rule.waitUntil(5_000) { text != null }
        assertEquals(ArticleQuote.prefill(passage, ref.toBech32()), text)
        assertEquals(ref, articlePrefillRef(text)?.copy(relays = emptyList()))
    }
}
