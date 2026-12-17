package eu.kanade.tachiyomi.ui.browse

import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.TabbedScreen
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.connection.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.connection.discord.DiscordScreen
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsViewModel
import eu.kanade.tachiyomi.ui.browse.extension.extensionsTab
import eu.kanade.tachiyomi.ui.browse.feed.feedTab
import eu.kanade.tachiyomi.ui.browse.migration.sources.migrateSourceTab
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.sourcesTab
import eu.kanade.tachiyomi.ui.main.MainActivity
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import tachiyomi.core.common.util.lang.launchIO
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

data object BrowseTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_browse_enter)
            return TabOptions(
                // AM (BROWSE)  -->
                index = 2u,
                // <-- AM (BROWSE)
                title = stringResource(MR.strings.browse),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        navigator.push(GlobalSearchScreen())
    }

    // AM (TAB_HOLD) -->
    // AM (KOMIKKU_BROWSE): Migrate is a tab of Browse now, so holding Browse turns to it rather
    // than pushing a second copy of it over the tab row.
    override suspend fun onReselectHold(navigator: Navigator) {
        switchToTabChannel.trySend(BrowsePage.Migrate)
    }
    // <-- AM (TAB_HOLD)

    // AM (KOMIKKU_BROWSE) -->
    /** The tabs of Browse. Which are shown, and in what order, is [pagesFor]'s. */
    private enum class BrowsePage { Feed, Sources, Extensions, Migrate }

    /** Komikku's order: Feed second, or first when moved to the front, or not at all when hidden. */
    private fun pagesFor(hideFeed: Boolean, feedInFront: Boolean): List<BrowsePage> = when {
        hideFeed -> listOf(BrowsePage.Sources, BrowsePage.Extensions, BrowsePage.Migrate)
        feedInFront -> listOf(BrowsePage.Feed, BrowsePage.Sources, BrowsePage.Extensions, BrowsePage.Migrate)
        else -> listOf(BrowsePage.Sources, BrowsePage.Feed, BrowsePage.Extensions, BrowsePage.Migrate)
    }

    private val switchToTabChannel = Channel<BrowsePage>(1, BufferOverflow.DROP_OLDEST)

    fun showExtension() {
        switchToTabChannel.trySend(BrowsePage.Extensions)
    }
    // <-- AM (KOMIKKU_BROWSE)

    @Composable
    override fun Content() {
        val context = LocalContext.current

        // AM (KOMIKKU_BROWSE) -->
        // Hoisted for the Extensions tab's search, which lives in the tab row's toolbar.
        val extensionsViewModel = metroViewModel<ExtensionsViewModel>()
        val extensionsState by extensionsViewModel.state.collectAsStateWithLifecycle()

        val uiPreferences = remember { context.appGraph.uiPreferences }
        val hideFeed by uiPreferences.hideFeedTab.collectAsState()
        val feedInFront by uiPreferences.feedTabInFront.collectAsState()
        val pages = pagesFor(hideFeed, feedInFront)
        val currentPages by rememberUpdatedState(pages)

        // Built from the page list, so a page's position in the row and the index the channel
        // below scrolls to come from the same list. Keyed by page, since the list changes with
        // the Feed settings and each tab holds state of its own.
        val tabs = pages.map { page ->
            key(page) {
                when (page) {
                    BrowsePage.Feed -> feedTab()
                    BrowsePage.Sources -> sourcesTab()
                    BrowsePage.Extensions -> extensionsTab(extensionsViewModel)
                    BrowsePage.Migrate -> migrateSourceTab()
                }
            }
        }
        val state = rememberPagerState { tabs.size }

        TabbedScreen(
            titleRes = MR.strings.browse,
            tabs = tabs,
            state = state,
            searchQuery = extensionsState.searchQuery,
            onChangeSearchQuery = extensionsViewModel::search,
        )

        LaunchedEffect(Unit) {
            switchToTabChannel.receiveAsFlow()
                .collectLatest { page ->
                    currentPages.indexOf(page).takeIf { it >= 0 }?.let { state.scrollToPage(it) }
                }
        }
        // <-- AM (KOMIKKU_BROWSE)

        LaunchedEffect(Unit) {
            // AM (DISCORD_RPC) -->
            with(DiscordRPCService) {
                discordScope.launchIO { setScreen(context.applicationContext, DiscordScreen.BROWSE) }
            }
            // <-- AM (DISCORD_RPC)
            (context as? MainActivity)?.ready = true
        }
    }
}
