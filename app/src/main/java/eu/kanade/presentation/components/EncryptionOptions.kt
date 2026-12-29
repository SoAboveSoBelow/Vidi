// AM (ENCRYPT_ONE) -->
package eu.kanade.presentation.components

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import eu.kanade.tachiyomi.data.download.EncryptionChoices
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import mihon.app.di.appGraph
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.stringResource

/** What the indicator of a downloaded episode needs to know. */
@Immutable
data class FileEncryption(
    /** Whether it can be encrypted or decrypted, which holding it offers. */
    val canChange: Boolean = false,
    val isChanging: Boolean = false,
    /** In percent, or 0 while it waits its turn. */
    val progress: Int = 0,
    /** Leaves it as it is, while it [isChanging]. */
    val onCancel: () -> Unit = {},
)

@Composable
fun fileEncryptionOf(episodeId: Long): FileEncryption {
    val encryption = LocalContext.current.appGraph.downloadManager.encryption
    val isChanging by remember(episodeId) {
        encryption.chosen.map { episodeId in it }.distinctUntilChanged()
    }.collectAsState(initial = episodeId in encryption.chosen.value)
    val progress by remember(episodeId) {
        encryption.progress
            .map { progress -> progress?.takeIf { it.episodeId == episodeId }?.percent ?: 0 }
            .distinctUntilChanged()
    }.collectAsState(initial = 0)
    return FileEncryption(
        canChange = encryption.isAvailable,
        isChanging = isChanging,
        progress = progress,
        onCancel = remember(episodeId) { { encryption.apply(listOf(episodeId), null) } },
    )
}

/** What there is to choose for [episodeIds], kept up as it is carried out. */
@Composable
fun encryptionOptionsOf(episodeIds: List<Long>): EncryptionChoices.Options? {
    val encryption = LocalContext.current.appGraph.downloadManager.encryption
    val chosen by encryption.chosen.collectAsState()
    val options by produceState<EncryptionChoices.Options?>(null, episodeIds, chosen) {
        value = encryption.optionsOf(episodeIds)
    }
    return options
}

/** One action for either way there is to go, with a menu of both where there are both. */
@Composable
fun encryptionAction(
    options: EncryptionChoices.Options,
    onChosen: (isToEncrypt: Boolean?) -> Unit,
): AppBar.OverflowAction = when {
    options.isEncrypting != null -> AppBar.OverflowAction(
        title = stringResource(
            if (options.isEncrypting) {
                AMMR.strings.am_action_stop_encrypting
            } else {
                AMMR.strings.am_action_stop_decrypting
            },
        ),
        onClick = { onChosen(null) },
    )
    options.canEncrypt && options.canDecrypt -> AppBar.OverflowAction(
        title = stringResource(AMMR.strings.am_action_encrypt_decrypt),
        onClick = {},
        nested = listOf(
            AppBar.OverflowAction(stringResource(AMMR.strings.am_action_encrypt_all), { onChosen(true) }),
            AppBar.OverflowAction(stringResource(AMMR.strings.am_action_decrypt_all), { onChosen(false) }),
        ),
    )
    options.canEncrypt -> AppBar.OverflowAction(stringResource(AMMR.strings.am_action_encrypt), { onChosen(true) })
    else -> AppBar.OverflowAction(stringResource(AMMR.strings.am_action_decrypt), { onChosen(false) })
}

/** For all episodes of the entry [animeId], or null if there is nothing to choose. */
@Composable
fun entryEncryptionAction(animeId: Long): AppBar.OverflowAction? {
    val encryption = LocalContext.current.appGraph.downloadManager.encryption
    val options by remember(animeId) { encryption.optionsFor(flowOf(listOf(animeId))) }.collectAsState(initial = null)
    return options?.let { options ->
        encryptionAction(options) { isToEncrypt -> encryption.applyToEntries(listOf(animeId), isToEncrypt) }
    }
}

/** For where there is no sheet to put it in. */
@Composable
fun EncryptionMenu(episodeId: Long, onDismissRequest: () -> Unit) {
    val encryption = LocalContext.current.appGraph.downloadManager.encryption
    val options = encryptionOptionsOf(remember(episodeId) { listOf(episodeId) }) ?: return
    DropdownMenu(expanded = true, onDismissRequest = onDismissRequest) {
        val action = encryptionAction(options) { encryption.apply(listOf(episodeId), it) }
        DropdownMenuItem(
            text = { Text(action.title) },
            onClick = {
                onDismissRequest()
                action.onClick()
            },
        )
    }
}
// <-- AM (ENCRYPT_ONE)
