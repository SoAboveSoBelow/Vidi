package eu.kanade.presentation.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.BaseSourceItem
import eu.kanade.presentation.components.AlertDialog
import eu.kanade.presentation.components.AnimatedFloatingSearchBox
import eu.kanade.presentation.components.SOURCE_SEARCH_BOX_HEIGHT
import eu.kanade.presentation.components.rememberSourceSearchState
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.ui.browse.source.SourcesViewModel
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.Scroller.STICKY_HEADER_KEY_PREFIX
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.header
import tachiyomi.source.local.isLocal

// AM (KOMIKKU_BROWSE): Komikku's sources tab. The tab row's toolbar now carries the actions this
// screen used to put in its own app bar, and the extensions panel is a tab rather than a FAB.
@Composable
fun SourcesScreen(
    state: SourcesViewModel.State,
    contentPadding: PaddingValues,
    onClickItem: (Source, Listing) -> Unit,
    onClickPin: (Source) -> Unit,
    onLongClickItem: (Source) -> Unit,
    onChangeSearchQuery: (String) -> Unit,
) {
    val lazyListState = rememberLazyListState()
    val searchState = rememberSourceSearchState(
        initialQuery = state.searchQuery,
        onQueryChange = onChangeSearchQuery,
    )

    BackHandler(enabled = searchState.text.isNotEmpty()) {
        searchState.clearText()
    }

    when {
        state.isLoading -> LoadingScreen(Modifier.padding(contentPadding))
        state.searchQuery == null && state.isEmpty -> EmptyScreen(
            stringRes = MR.strings.source_empty_screen,
            modifier = Modifier.padding(contentPadding),
        )
        else -> Box(
            modifier = Modifier.padding(contentPadding),
        ) {
            val density = LocalDensity.current
            var searchBoxHeight by remember { mutableStateOf(SOURCE_SEARCH_BOX_HEIGHT) }

            FastScrollLazyColumn(
                state = lazyListState,
                contentPadding = PaddingValues(top = searchBoxHeight),
            ) {
                state.items.forEach { model ->
                    when (model) {
                        is SourceUiModel.Header -> {
                            stickyHeader(
                                key = "$STICKY_HEADER_KEY_PREFIX-header-${model.hashCode()}",
                                contentType = "header",
                            ) {
                                SourceHeader(
                                    modifier = Modifier
                                        .animateItem(fadeInSpec = null, fadeOutSpec = null)
                                        .background(MaterialTheme.colorScheme.background)
                                        .fillMaxWidth(),
                                    language = model.language,
                                    isCategory = model.isCategory,
                                )
                            }
                        }
                        is SourceUiModel.Item -> {
                            item(
                                key = "source-${model.source.key()}",
                                contentType = "item",
                            ) {
                                SourceItem(
                                    modifier = Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null),
                                    source = model.source,
                                    extension = model.extension,
                                    // The source feed already has a Latest row.
                                    showLatest = !state.useNewSourceNavigation,
                                    onClickItem = onClickItem,
                                    onLongClickItem = onLongClickItem,
                                    onClickPin = onClickPin,
                                )
                            }
                        }
                    }
                }
            }

            AnimatedFloatingSearchBox(
                listState = lazyListState,
                state = searchState,
                placeholderText = stringResource(AMMR.strings.am_action_search_for_source),
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.background)
                    .padding(
                        horizontal = MaterialTheme.padding.medium,
                        vertical = MaterialTheme.padding.small,
                    )
                    .align(Alignment.TopCenter),
                onGloballyPositioned = { layoutCoordinates ->
                    searchBoxHeight = with(density) { layoutCoordinates.size.height.toDp() } +
                        MaterialTheme.padding.small * 2
                },
            )
        }
    }
}

@Composable
private fun SourceHeader(
    language: String,
    // AM (KOMIKKU_BROWSE)
    isCategory: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Text(
        // AM (KOMIKKU_BROWSE): a category header is the user's own name for it.
        text = if (isCategory) language else LocaleHelper.getSourceDisplayName(language, context),
        modifier = modifier
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        style = MaterialTheme.typography.header,
    )
}

@Composable
private fun SourceItem(
    source: Source,
    // AM (KOMIKKU_BROWSE)
    extension: Extension.Installed?,
    showLatest: Boolean,
    onClickItem: (Source, Listing) -> Unit,
    onLongClickItem: (Source) -> Unit,
    onClickPin: (Source) -> Unit,
    modifier: Modifier = Modifier,
) {
    BaseSourceItem(
        modifier = modifier,
        source = source,
        extension = extension,
        onClickItem = { onClickItem(source, Listing.Popular) },
        onLongClickItem = { onLongClickItem(source) },
        action = {
            if (source.supportsLatest && showLatest) {
                TextButton(onClick = { onClickItem(source, Listing.Latest) }) {
                    Text(
                        text = stringResource(MR.strings.latest),
                        style = LocalTextStyle.current.copy(
                            color = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }
            SourcePinButton(
                isPinned = Pin.Pinned in source.pin,
                onClick = { onClickPin(source) },
            )
        },
    )
}

@Composable
private fun SourcePinButton(
    isPinned: Boolean,
    onClick: () -> Unit,
) {
    val icon = if (isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin
    val tint = if (isPinned) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onBackground.copy(
            alpha = SECONDARY_ALPHA,
        )
    }
    val description = if (isPinned) MR.strings.action_unpin else MR.strings.action_pin
    IconButton(onClick = onClick) {
        Icon(
            imageVector = icon,
            tint = tint,
            contentDescription = stringResource(description),
        )
    }
}

@Composable
fun SourceOptionsDialog(
    source: Source,
    onClickPin: () -> Unit,
    onClickDisable: () -> Unit,
    // AM (KOMIKKU_BROWSE) -->
    onClickSetCategories: (() -> Unit)?,
    onClickExtensionInfo: (() -> Unit)?,
    // <-- AM (KOMIKKU_BROWSE)
    // AM (ADULT_NOTIFICATIONS)
    onClickAdultContent: (() -> Unit)?,
    // AM (BROWSE) -->
    onClickUninstall: (() -> Unit)?,
    // <-- AM (BROWSE)
    onDismiss: () -> Unit,
) {
    AlertDialog(
        title = {
            Text(text = source.visualName)
        },
        text = {
            Column {
                val textId = if (Pin.Pinned in source.pin) MR.strings.action_unpin else MR.strings.action_pin
                SourceOptionsDialogItem(stringResource(textId), onClickPin)
                if (!source.isLocal()) {
                    SourceOptionsDialogItem(stringResource(MR.strings.action_disable), onClickDisable)
                }
                // AM (KOMIKKU_BROWSE) -->
                if (onClickSetCategories != null) {
                    SourceOptionsDialogItem(stringResource(MR.strings.categories), onClickSetCategories)
                }
                if (onClickExtensionInfo != null) {
                    SourceOptionsDialogItem(stringResource(MR.strings.label_extension_info), onClickExtensionInfo)
                }
                // <-- AM (KOMIKKU_BROWSE)
                // AM (ADULT_NOTIFICATIONS) -->
                if (onClickAdultContent != null) {
                    SourceOptionsDialogItem(stringResource(AMMR.strings.am_action_adult_content), onClickAdultContent)
                }
                // <-- AM (ADULT_NOTIFICATIONS)
                // AM (BROWSE) -->
                if (onClickUninstall != null) {
                    SourceOptionsDialogItem(stringResource(MR.strings.ext_uninstall), onClickUninstall)
                }
                // <-- AM (BROWSE)
            }
        },
        onDismissRequest = onDismiss,
        confirmButton = {},
    )
}

@Composable
private fun SourceOptionsDialogItem(text: String, onClick: () -> Unit) {
    Text(
        text = text,
        modifier = Modifier
            .clickable(onClick = onClick)
            .fillMaxWidth()
            .padding(vertical = 16.dp),
    )
}

// AM (KOMIKKU_BROWSE) -->
@Composable
fun SourceCategoriesDialog(
    source: Source,
    categories: List<String>,
    onClickCategories: (List<String>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val newCategories = remember(source) {
        mutableStateListOf<String>().also { it += source.categories }
    }
    AlertDialog(
        title = {
            Text(text = source.visualName)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                categories.forEach { category ->
                    LabeledCheckbox(
                        label = category,
                        checked = category in newCategories,
                        onCheckedChange = {
                            if (it) {
                                newCategories += category
                            } else {
                                newCategories -= category
                            }
                        },
                    )
                }
            }
        },
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(onClick = { onClickCategories(newCategories.toList()) }) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}
// <-- AM (KOMIKKU_BROWSE)

sealed interface SourceUiModel {
    data class Item(
        val source: Source,
        // AM (BROWSE) -->
        val extension: Extension.Installed?,
        // <-- AM (BROWSE)
    ) : SourceUiModel
    data class Header(
        val language: String,
        // AM (KOMIKKU_BROWSE)
        val isCategory: Boolean,
    ) : SourceUiModel
}
