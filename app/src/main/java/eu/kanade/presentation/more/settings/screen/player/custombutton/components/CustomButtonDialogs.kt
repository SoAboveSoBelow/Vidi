package eu.kanade.presentation.more.settings.screen.player.custombutton.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import animiru.domain.player.model.ControlAction
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.AlertDialog
import eu.kanade.presentation.more.settings.screen.player.editor.codeeditor.githubTheme
import eu.kanade.presentation.more.settings.screen.player.editor.codeeditor.luaHighlight
import eu.kanade.presentation.more.settings.screen.player.editor.codeeditor.toAnnotatedString
import eu.kanade.tachiyomi.ui.player.controls.components.controlButtonIconChoices
import eu.kanade.tachiyomi.ui.player.controls.components.customButtonIcon
import tachiyomi.domain.custombutton.model.CustomButton
import tachiyomi.i18n.MR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

private val DIALOG_ROW_MIN_HEIGHT = 48.dp

private enum class ButtonSlot(
    val labelRes: StringResource,
    val editorTitleRes: StringResource,
    val initialCode: (CustomButton) -> String,
) {
    Tap(
        labelRes = AYMR.strings.pref_player_controls_tap,
        editorTitleRes = AYMR.strings.pref_player_custom_button_content,
        initialCode = CustomButton::content,
    ),
    DoubleTap(
        labelRes = AYMR.strings.pref_player_controls_double_tap,
        editorTitleRes = AYMR.strings.pref_player_custom_button_content_double,
        initialCode = CustomButton::doubleTapContent,
    ),
    LongPress(
        labelRes = AYMR.strings.pref_player_controls_long_press,
        editorTitleRes = AYMR.strings.pref_player_custom_button_content_long,
        initialCode = CustomButton::longPressContent,
    ),
}

@Composable
fun CustomButtonButtonDialog(
    onDismissRequest: () -> Unit,
    onAction: (String, String, String, String, String, String?, Boolean) -> Unit,
    titleRes: StringResource,
    actionRes: StringResource,
    buttonNames: List<String>,
    initialState: CustomButton?,
    onDelete: (() -> Unit)? = null,
) {
    var title by remember { mutableStateOf(initialState?.name ?: "") }
    var icon by remember { mutableStateOf(initialState?.icon) }
    val codes = remember {
        mutableStateMapOf<ButtonSlot, String>().apply {
            ButtonSlot.entries.forEach { slot ->
                put(slot, initialState?.let(slot.initialCode).orEmpty())
            }
        }
    }
    fun codeOf(slot: ButtonSlot): String = codes[slot].orEmpty()

    // onStartup is init code generated into this button's block of custombuttons.lua
    // (it needs button_id in scope and runs whether or not user scripts are enabled).
    // It is not a user-facing slot, so the dialog carries the stored value through
    // unchanged; startup code of the user's own belongs in the script editor.
    val onStartup = initialState?.onStartup.orEmpty()
    var editingSlot by remember { mutableStateOf<ButtonSlot?>(null) }
    var confirmingDelete by remember { mutableStateOf(false) }

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(text = stringResource(AYMR.strings.pref_player_custom_button_delete_question)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingDelete = false
                    onDelete?.invoke()
                    onDismissRequest()
                }) {
                    Text(text = stringResource(AYMR.strings.action_yes))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
        return
    }

    editingSlot?.let { slot ->
        CustomButtonCodeDialog(
            titleRes = slot.editorTitleRes,
            initialCode = codeOf(slot),
            onDismissRequest = { editingSlot = null },
            onConfirm = { updated ->
                codes[slot] = updated
                editingSlot = null
            },
        )
        return
    }

    val titleAlreadyExists = remember(title) { buttonNames.contains(title) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (onDelete != null) {
                    TextButton(onClick = { confirmingDelete = true }) {
                        Text(text = stringResource(MR.strings.action_delete))
                    }
                } else {
                    Spacer(Modifier)
                }
                Row {
                    TextButton(onClick = onDismissRequest) {
                        Text(text = stringResource(MR.strings.action_cancel))
                    }
                    TextButton(
                        enabled = title.isNotEmpty() &&
                            codeOf(ButtonSlot.Tap).isNotEmpty() &&
                            !titleAlreadyExists,
                        onClick = {
                            onAction(
                                title,
                                codeOf(ButtonSlot.Tap),
                                codeOf(ButtonSlot.DoubleTap),
                                codeOf(ButtonSlot.LongPress),
                                onStartup,
                                icon,
                                codeOf(ButtonSlot.Tap).isToggleButton(onStartup),
                            )
                            onDismissRequest()
                        },
                    ) {
                        Text(text = stringResource(actionRes))
                    }
                }
            }
        },
        title = {
            Row {
                Text(text = stringResource(titleRes))
                initialState?.id?.let { buttonId ->
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = stringResource(AYMR.strings.pref_player_custom_button_id, buttonId),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.alpha(alpha = DISABLED_ALPHA),
                    )
                }
            }
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                ) {
                    OutlinedTextField(
                        modifier = Modifier.weight(1f),
                        value = title,
                        onValueChange = { title = it },
                        label = { Text(text = stringResource(AYMR.strings.pref_player_custom_button_title)) },
                        supportingText = {
                            val msgRes = if (title.isNotEmpty() && titleAlreadyExists) {
                                AYMR.strings.pref_player_custom_button_error_exists
                            } else {
                                MR.strings.information_required_plain
                            }
                            Text(text = stringResource(msgRes))
                        },
                        isError = title.isNotEmpty() && titleAlreadyExists,
                        singleLine = true,
                    )

                    ButtonIconPicker(
                        buttonId = initialState?.id ?: 0L,
                        selected = icon,
                        onSelect = { icon = it },
                        modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
                    )
                }

                ButtonSlot.entries.forEach { slot ->
                    CustomButtonActionRow(
                        labelRes = slot.labelRes,
                        code = codeOf(slot),
                        onEditCode = { editingSlot = slot },
                    )
                }
            }
        },
    )
}

@Composable
private fun ButtonIconPicker(
    buttonId: Long,
    selected: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = customButtonIcon(buttonId, selected),
                contentDescription = stringResource(AYMR.strings.pref_player_custom_button_icon),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = {
                    Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium)) {
                        Icon(imageVector = customButtonIcon(buttonId, null), contentDescription = null)
                        Text(text = stringResource(MR.strings.label_default))
                    }
                },
                onClick = {
                    expanded = false
                    onSelect(null)
                },
            )
            controlButtonIconChoices.forEach { choice ->
                DropdownMenuItem(
                    text = {
                        Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium)) {
                            Icon(imageVector = choice.icon, contentDescription = null)
                            Text(text = stringResource(choice.action.stringRes))
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(choice.key)
                    },
                )
            }
        }
    }
}

@Composable
private fun CustomButtonActionRow(
    labelRes: StringResource,
    code: String,
    onEditCode: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEditCode)
            .heightIn(min = DIALOG_ROW_MIN_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = code.actionLabel(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CustomButtonCodeDialog(
    titleRes: StringResource,
    initialCode: String,
    onDismissRequest: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val luaHighlight = remember { luaHighlight(githubTheme) }
    var code by remember {
        mutableStateOf(
            TextFieldValue(
                annotatedString = luaHighlight.toAnnotatedString(initialCode),
                composition = null,
            ),
        )
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = stringResource(titleRes)) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
            ) {
                CodeActionPicker(
                    code = code.text,
                    onSelect = { lua ->
                        code = TextFieldValue(
                            annotatedString = luaHighlight.toAnnotatedString(lua),
                            selection = TextRange(lua.length),
                            composition = null,
                        )
                    },
                )

                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it.copy(luaHighlight.toAnnotatedString(it.text)) },
                    minLines = 8,
                    maxLines = 16,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(code.text) }) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun CodeActionPicker(
    code: String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
                .heightIn(min = DIALOG_ROW_MIN_HEIGHT),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = code.actionLabel(),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            ControlAction.selectable
                .filterNot { it == ControlAction.PrimaryCustomButton }
                .forEach { action ->
                    DropdownMenuItem(
                        text = { Text(text = stringResource(action.stringRes)) },
                        onClick = {
                            expanded = false
                            onSelect(action.toControlActionLua())
                        },
                    )
                }
        }
    }
}

@Composable
private fun String.actionLabel(): String {
    val assignedAction = assignedControlAction()
    return when {
        assignedAction != null -> stringResource(assignedAction.stringRes)
        isBlank() -> stringResource(MR.strings.none)
        else -> stringResource(AYMR.strings.single_action_custom)
    }
}

private val controlActionLuaPattern = Regex(
    pattern = """\s*aniyomi\.control_action\(\s*["']([a-z_]+)["']\s*\)\s*""",
)

private fun String.isToggleButton(onStartup: String): Boolean =
    contains("aniyomi.set_button_toggle") || onStartup.contains("aniyomi.set_button_toggle")

private fun String.assignedControlAction(): ControlAction? = controlActionLuaPattern.matchEntire(this)
    ?.groupValues
    ?.getOrNull(1)
    ?.let(ControlAction::fromKey)

private fun ControlAction.toControlActionLua(): String = if (this == ControlAction.None) {
    ""
} else {
    "aniyomi.control_action(\"$key\")"
}

@Composable
fun CustomButtonCreateDialog(
    onDismissRequest: () -> Unit,
    onCreate: (String, String, String, String, String, String?, Boolean) -> Unit,
    buttonNames: List<String>,
) {
    CustomButtonButtonDialog(
        onDismissRequest = onDismissRequest,
        onAction = onCreate,
        titleRes = AYMR.strings.pref_player_custom_button_add,
        actionRes = MR.strings.action_add,
        buttonNames = buttonNames,
        initialState = null,
    )
}

@Composable
fun CustomButtonEditDialog(
    onDismissRequest: () -> Unit,
    onDelete: (() -> Unit)? = null,
    onEdit: (String, String, String, String, String, String?, Boolean) -> Unit,
    buttonNames: List<String>,
    initialState: CustomButton,
) {
    CustomButtonButtonDialog(
        onDismissRequest = onDismissRequest,
        onAction = onEdit,
        titleRes = AYMR.strings.pref_player_custom_button_edit,
        actionRes = MR.strings.action_edit,
        buttonNames = buttonNames,
        initialState = initialState,
        onDelete = onDelete,
    )
}

@Composable
fun CustomButtonDeleteDialog(
    onDismissRequest: () -> Unit,
    onDelete: () -> Unit,
    buttonTitle: String,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = {
            TextButton(onClick = {
                onDelete()
                onDismissRequest()
            }) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        title = { Text(text = stringResource(AYMR.strings.pref_player_custom_button_delete)) },
        text = {
            Text(text = stringResource(AYMR.strings.pref_player_custom_button_delete_confirm, buttonTitle))
        },
    )
}
