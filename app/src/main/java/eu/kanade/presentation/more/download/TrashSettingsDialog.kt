// AM (TRASH) -->
package eu.kanade.presentation.more.download

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import animiru.domain.trash.service.TrashRetention
import animiru.domain.trash.service.TrashScope
import eu.kanade.presentation.components.TabbedDialog
import eu.kanade.presentation.components.TabbedDialogPaddings
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.SelectItem
import tachiyomi.presentation.core.i18n.stringResource

/**
 * The trash's two settings.
 *
 * Built like the history filters next to it - a sheet of dropdowns rather than
 * a settings screen - for the same reason: there are two values here, each one
 * answer out of a short list, and a page of its own in the settings tree would
 * be a page the user has to go and find for something that belongs to this
 * screen. Both are dropdowns because both are "one of these", which is the
 * shape the app already uses for that everywhere else.
 */
@Composable
fun TrashSettingsDialog(
    scope: TrashScope,
    retention: TrashRetention,
    onScopeChange: (TrashScope) -> Unit,
    onRetentionChange: (TrashRetention) -> Unit,
    onDismissRequest: () -> Unit,
) {
    TabbedDialog(
        onDismissRequest = onDismissRequest,
        tabTitles = listOf(stringResource(AMMR.strings.am_trash_settings)),
    ) {
        Column(
            modifier = Modifier
                .padding(vertical = TabbedDialogPaddings.Vertical)
                .verticalScroll(rememberScrollState()),
        ) {
            SettingsSheet(
                scope = scope,
                retention = retention,
                onScopeChange = onScopeChange,
                onRetentionChange = onRetentionChange,
            )
        }
    }
}

@Composable
private fun ColumnScope.SettingsSheet(
    scope: TrashScope,
    retention: TrashRetention,
    onScopeChange: (TrashScope) -> Unit,
    onRetentionChange: (TrashRetention) -> Unit,
) {
    // Resolved to strings here rather than in SelectItem's toString, which is an
    // ordinary lambda and cannot call stringResource.
    val scopes = TrashScope.entries.toTypedArray()
    val scopeLabels = scopes.map { stringResource(it.labelRes()) }.toTypedArray()
    SelectItem(
        label = stringResource(AMMR.strings.am_pref_trash_scope),
        options = scopeLabels,
        selectedIndex = scopes.indexOf(scope).coerceAtLeast(0),
        onSelect = { onScopeChange(scopes[it]) },
    )

    val retentions = TrashRetention.entries.toTypedArray()
    val retentionLabels = retentions.map { stringResource(it.labelRes()) }.toTypedArray()
    SelectItem(
        label = stringResource(AMMR.strings.am_pref_trash_retention),
        options = retentionLabels,
        selectedIndex = retentions.indexOf(retention).coerceAtLeast(0),
        onSelect = { onRetentionChange(retentions[it]) },
    )
}

private fun TrashScope.labelRes() = when (this) {
    TrashScope.All -> AMMR.strings.am_trash_scope_all
    TrashScope.Local -> AMMR.strings.am_trash_scope_local
    TrashScope.None -> AMMR.strings.am_trash_scope_none
}

private fun TrashRetention.labelRes() = when (this) {
    TrashRetention.OneMonth -> AMMR.strings.am_trash_retention_1_month
    TrashRetention.TwoWeeks -> AMMR.strings.am_trash_retention_2_weeks
    TrashRetention.OneWeek -> AMMR.strings.am_trash_retention_1_week
    TrashRetention.FiveDays -> AMMR.strings.am_trash_retention_5_days
    TrashRetention.ThreeDays -> AMMR.strings.am_trash_retention_3_days
    TrashRetention.OneDay -> AMMR.strings.am_trash_retention_1_day
    TrashRetention.EightHours -> AMMR.strings.am_trash_retention_8_hours
    TrashRetention.TwoHours -> AMMR.strings.am_trash_retention_2_hours
    TrashRetention.Never -> AMMR.strings.am_trash_retention_never
}
// <-- AM (TRASH)
