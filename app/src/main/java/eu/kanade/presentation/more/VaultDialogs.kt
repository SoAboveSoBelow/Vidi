// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.presentation.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.player.components.ExposedTextDropDownMenu
import eu.kanade.tachiyomi.core.security.SecurityPreferences.ForgetVaultOn
import eu.kanade.tachiyomi.data.vault.AppPassword
import eu.kanade.tachiyomi.data.vault.Vault
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

/** Asks whatever the vault is waiting on, over anything that is on screen. */
@Composable
fun VaultDialogHost(vault: Vault) {
    val request = vault.request.collectAsState().value ?: return
    VaultDialog(vault, request)
}

@Composable
private fun VaultDialog(vault: Vault, request: Vault.Request) {
    val scope = rememberCoroutineScope()
    // Not saveable: that would write the password to the activity's saved state.
    var password by remember(request) { mutableStateOf("") }
    var repeated by remember(request) { mutableStateOf("") }
    var isWrong by remember(request) { mutableStateOf(false) }
    var isWorking by remember(request) { mutableStateOf(false) }
    var suggestion by remember(request) { mutableStateOf<String?>(null) }
    var current by remember(request) { mutableStateOf("") }

    val advice = LocalContext.current.appGraph.passwordAdvice
    // Of the password it was found out about: another keystroke makes it another one.
    val checked by produceState<Pair<String, Boolean>?>(null, password) {
        value = if (request.isChoosing && password.length >= Vault.MIN_PASSWORD_LENGTH) {
            password to advice.isEasyToGuess(password)
        } else {
            null
        }
    }
    val isEasyToGuess = checked?.takeIf { it.first == password }?.second

    // AM (DUMMY_PASSWORD) -->
    val isAppChange = request.kind == Vault.Request.Kind.AppPasswords
    var isDummy by remember(request) { mutableStateOf(false) }
    var isRefused by remember(request) { mutableStateOf(false) }
    fun submitApp(chosen: String) {
        isWorking = true
        scope.launch {
            val outcome = request.submitApp(chosen, current, isDummy)
            isWorking = false
            isWrong = outcome == Vault.Request.AppChoice.WrongCurrent
            isRefused = outcome == Vault.Request.AppChoice.Refused
            if (outcome == Vault.Request.AppChoice.Done) vault.answer(request, done = true)
        }
    }
    // <-- AM (DUMMY_PASSWORD)
    val isPassKeyChange = request.kind == Vault.Request.Kind.Change
    val isChanging = isPassKeyChange || isAppChange
    // The app password is guessed at on this phone or not at all, and can be a PIN.
    val isForApp = request.kind == Vault.Request.Kind.AppPassword || isAppChange
    var isWiping by remember(request) { mutableStateOf(false) }

    if (isWiping) {
        WipePassKeyDialog(
            onDismissRequest = { isWiping = false },
            onConfirm = {
                vault.answer(request, done = false)
                vault.forgetSoon()
            },
        )
        return
    }

    val isSameAsApp = isDummy && password.isNotEmpty() && password == current
    val wrong = if (isForApp || request.kind == Vault.Request.Kind.Confirm) {
        AMMR.strings.am_app_password_wrong
    } else {
        AMMR.strings.am_vault_wrong_password
    }
    val minLength = if (isForApp) AppPassword.MIN_LENGTH else Vault.MIN_PASSWORD_LENGTH
    val isTooShort = request.isChoosing && password.length < minLength
    val differs = request.isChoosing && repeated.isNotEmpty() && repeated != password
    val canConfirm = !isWorking && password.isNotEmpty() && (!isChanging || current.isNotEmpty()) &&
        !isSameAsApp && (!request.isChoosing || !isTooShort && (isForApp || isEasyToGuess == false) && repeated == password)

    AlertDialog(
        onDismissRequest = { if (!isWorking) vault.answer(request, done = false) },
        title = {
            DialogTitle(
                canWipe = isPassKeyChange && vault.isOnDevice,
                isEnabled = !isWorking,
                onWipe = { isWiping = true },
                text = stringResource(
                    when (request.kind) {
                        Vault.Request.Kind.SetUp -> AMMR.strings.am_vault_set_up_title
                        Vault.Request.Kind.Change -> AMMR.strings.am_vault_set_up_title
                        Vault.Request.Kind.Unencrypt -> AMMR.strings.am_vault_decrypt_library
                        Vault.Request.Kind.Open -> AMMR.strings.am_vault_open_title
                        Vault.Request.Kind.File -> AMMR.strings.am_vault_file_title
                        Vault.Request.Kind.Downloads -> AMMR.strings.am_vault_downloads_title
                        Vault.Request.Kind.Backup -> AMMR.strings.am_vault_backup_title
                        Vault.Request.Kind.AppPassword -> AMMR.strings.am_app_password_choose
                        Vault.Request.Kind.AppPasswords -> AMMR.strings.am_app_password_change
                        Vault.Request.Kind.Confirm -> AMMR.strings.am_app_password_enter
                    },
                ),
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // AM (DUMMY_PASSWORD)
                if (isAppChange) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        listOf(false to AMMR.strings.am_lock_with_password, true to AMMR.strings.am_dummy_password_short)
                            .forEachIndexed { index, (value, label) ->
                                SegmentedButton(
                                    selected = isDummy == value,
                                    onClick = {
                                        isDummy = value
                                        isRefused = false
                                    },
                                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                                    enabled = !isWorking,
                                ) {
                                    Text(stringResource(label))
                                }
                            }
                    }
                }
                when (request.kind) {
                    Vault.Request.Kind.SetUp -> stringResource(AMMR.strings.am_vault_set_up_warning)
                    Vault.Request.Kind.Change -> stringResource(AMMR.strings.am_vault_change_info)
                    Vault.Request.Kind.Unencrypt -> stringResource(AMMR.strings.am_vault_unencrypt_info)
                    Vault.Request.Kind.Open -> null
                    Vault.Request.Kind.AppPassword -> stringResource(AMMR.strings.am_app_password_info)
                    Vault.Request.Kind.AppPasswords ->
                        if (isDummy) stringResource(AMMR.strings.am_dummy_password_info) else null
                    Vault.Request.Kind.Confirm -> request.subject
                    Vault.Request.Kind.File ->
                        stringResource(AMMR.strings.am_vault_file_info, request.subject.orEmpty())
                    Vault.Request.Kind.Downloads -> stringResource(
                        if (request.hasPassword) {
                            AMMR.strings.am_vault_downloads_info
                        } else {
                            AMMR.strings.am_vault_downloads_info_first
                        },
                    )
                    Vault.Request.Kind.Backup -> stringResource(
                        if (request.hasPassword) {
                            AMMR.strings.am_vault_backup_info
                        } else {
                            AMMR.strings.am_vault_backup_info_first
                        },
                    )
                }?.let { Text(it) }
                if (request.kind == Vault.Request.Kind.Unencrypt) {
                    var inBackground by remember(request) { mutableStateOf(request.inBackground) }
                    InBackgroundOption(
                        isOn = inBackground,
                        onChange = {
                            inBackground = it
                            request.inBackground = it
                        },
                    )
                }
                if (isChanging) {
                    PasswordField(
                        value = current,
                        onValueChange = {
                            current = it
                            isWrong = false
                        },
                        label = stringResource(
                            if (isPassKeyChange) {
                                AMMR.strings.am_vault_current_password
                            } else {
                                AMMR.strings.am_app_password_current
                            },
                        ),
                        error = if (isWrong) stringResource(wrong) else null,
                    )
                }
                PasswordField(
                    value = password,
                    onValueChange = {
                        password = it
                        isRefused = false
                        if (!isChanging) isWrong = false
                    },
                    label = stringResource(
                        when {
                            isDummy -> AMMR.strings.am_dummy_password
                            isAppChange -> AMMR.strings.am_app_password_new
                            isPassKeyChange -> AMMR.strings.am_vault_new_password
                            isForApp || request.kind == Vault.Request.Kind.Confirm -> MR.strings.password
                            else -> AMMR.strings.am_vault_pass_key
                        },
                    ),
                    error = when {
                        // The phone's key store would not have it, which is no fault of the password.
                        isSameAsApp -> stringResource(AMMR.strings.am_dummy_password_same)
                        isRefused || isWrong && isForApp && !isAppChange -> stringResource(AMMR.strings.am_app_password_failed)
                        isWrong && !isChanging -> stringResource(wrong)
                        isTooShort && password.isNotEmpty() ->
                            stringResource(AMMR.strings.am_vault_too_short, minLength)
                        isEasyToGuess == true && !isForApp -> stringResource(AMMR.strings.am_vault_easy_to_guess)
                        else -> null
                    },
                )
                if (request.isChoosing) {
                    PasswordField(
                        value = repeated,
                        onValueChange = { repeated = it },
                        label = stringResource(
                            if (isForApp) {
                                AMMR.strings.am_app_password_repeat
                            } else {
                                AMMR.strings.am_vault_repeat_password
                            },
                        ),
                        error = if (differs) {
                            stringResource(
                                if (isForApp) {
                                    AMMR.strings.am_app_passwords_differ
                                } else {
                                    AMMR.strings.am_vault_passwords_differ
                                },
                            )
                        } else {
                            null
                        },
                    )
                    // Only the first field is filled in: typing it once is how the user
                    // finds out whether they have it written down.
                    suggestion?.let {
                        Text(stringResource(AMMR.strings.am_vault_suggestion_note))
                        Text(text = it, style = MaterialTheme.typography.titleMedium)
                    }
                    // AM (DUMMY_PASSWORD): offered whether or not there is one, which is not for it to say.
                    if (isDummy) {
                        TextButton(
                            enabled = !isWorking && current.isNotEmpty(),
                            onClick = { submitApp("") },
                        ) {
                            Text(stringResource(AMMR.strings.am_dummy_password_remove))
                        }
                    }
                    if (isForApp) return@Column
                    TextButton(
                        enabled = !isWorking,
                        onClick = {
                            scope.launch {
                                val words = advice.suggest()
                                suggestion = words
                                password = words
                                repeated = ""
                            }
                        },
                    ) {
                        Text(stringResource(AMMR.strings.am_vault_suggest))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canConfirm,
                onClick = onClick@{
                    if (isAppChange) {
                        submitApp(password)
                        return@onClick
                    }
                    isWorking = true
                    scope.launch {
                        val opened = request.submit(password, current)
                        isWorking = false
                        isWrong = !opened
                        if (opened) vault.answer(request, done = true)
                    }
                },
            ) {
                Text(stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(enabled = !isWorking, onClick = { vault.answer(request, done = false) }) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

/** Whether going through the library goes on after the user leaves. */
@Composable
fun InBackgroundOption(isOn: Boolean, onChange: (Boolean) -> Unit) {
    Column {
        LabeledCheckbox(
            label = stringResource(AMMR.strings.am_vault_in_background),
            checked = isOn,
            onCheckedChange = onChange,
        )
        Text(
            text = stringResource(AMMR.strings.am_vault_in_background_info),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** With what clears the pass key from this phone at its end, while there is one to clear. */
@Composable
private fun DialogTitle(text: String, canWipe: Boolean, isEnabled: Boolean, onWipe: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f))
        if (canWipe) {
            IconButton(onClick = onWipe, enabled = isEnabled) {
                Icon(Icons.Outlined.Delete, contentDescription = stringResource(AMMR.strings.am_vault_forget))
            }
        }
    }
}

@Composable
private fun WipePassKeyDialog(onDismissRequest: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(AMMR.strings.am_vault_forget)) },
        text = { Text(stringResource(AMMR.strings.am_vault_forget_warning)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(AMMR.strings.am_vault_forget_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
private fun PasswordField(value: String, onValueChange: (String) -> Unit, label: String, error: String?) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = error?.let { { Text(it) } },
        isError = error != null,
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
}

@Composable
fun ForgetVaultOn.label(unusedDays: Int, wrongTries: Int): String = when (this) {
    ForgetVaultOn.UNUSED ->
        pluralStringResource(AMMR.plurals.am_vault_forget_after_days, count = unusedDays, unusedDays)
    ForgetVaultOn.RESTART -> stringResource(AMMR.strings.am_vault_forget_on_restart)
    ForgetVaultOn.NEW_FINGERPRINT -> stringResource(AMMR.strings.am_vault_forget_on_fingerprint)
    ForgetVaultOn.WRONG_APP_PASSWORDS -> stringResource(AMMR.strings.am_vault_forget_on_wrong, wrongTries)
}

/** What the password is to be forgotten for by itself, and after how long. */
@Composable
fun ForgetVaultOnDialog(
    offered: List<ForgetVaultOn>,
    chosen: List<ForgetVaultOn>,
    unusedDays: Int,
    wrongTries: Int,
    onDismissRequest: () -> Unit,
    onConfirm: (chosen: Set<ForgetVaultOn>, unusedDays: Int, wrongTries: Int) -> Unit,
) {
    var selected by remember { mutableStateOf(chosen.toSet()) }
    var days by remember { mutableStateOf(unusedDays) }
    var tries by remember { mutableStateOf(wrongTries) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(AMMR.strings.am_vault_forget_after)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(AMMR.strings.am_vault_forget_info))
                offered.forEach { event ->
                    LabeledCheckbox(
                        label = event.label(days, tries),
                        checked = event in selected,
                        onCheckedChange = { selected = if (it) selected + event else selected - event },
                    )
                    if (event == ForgetVaultOn.UNUSED && event in selected) {
                        val options = UnusedDays.associateBy { pluralStringResource(MR.plurals.day, count = it, it) }
                        ExposedTextDropDownMenu(
                            selectedValue = pluralStringResource(MR.plurals.day, count = days, days),
                            options = options.keys.toList(),
                            label = stringResource(AMMR.strings.am_vault_forget_unused_time),
                            onValueChangedEvent = { days = options.getValue(it) },
                            // Under the label of the box it belongs to.
                            modifier = Modifier.padding(start = 32.dp, bottom = 8.dp),
                        )
                    }
                    if (event == ForgetVaultOn.WRONG_APP_PASSWORDS && event in selected) {
                        ExposedTextDropDownMenu(
                            selectedValue = "$tries",
                            options = WrongTries.map { "$it" },
                            label = stringResource(AMMR.strings.am_vault_forget_wrong_tries),
                            onValueChangedEvent = { tries = it.toInt() },
                            modifier = Modifier.padding(start = 32.dp, bottom = 8.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(selected, days, tries) }) {
                Text(stringResource(MR.strings.action_ok))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

private val UnusedDays = listOf(1, 3, 7, 14, 30, 60, 90)
private val WrongTries = listOf(3, 5, 10, 20)
// <-- AM (ENCRYPTED_DOWNLOADS)
