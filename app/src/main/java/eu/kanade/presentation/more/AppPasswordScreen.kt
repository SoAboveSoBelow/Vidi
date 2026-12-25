// AM (APP_PASSWORD) -->
package eu.kanade.presentation.more

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.vault.AppPassword
import eu.kanade.tachiyomi.data.vault.Vault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.stringResource

/** What Vidi opens with while it is locked with its own password. */
@Composable
fun AppPasswordScreen(
    vault: Vault,
    appPassword: AppPassword,
    isPin: Boolean,
    onUnlocked: (AppPassword.Outcome.Right) -> Unit,
) {
    var isForgotten by remember { mutableStateOf(false) }
    val entry = rememberPasswordEntry(appPassword, vault::unlockApp, onUnlocked)
    val onForgotten = { isForgotten = true }.takeIf { vault.canUnlockWithEncryption }

    Surface(Modifier.fillMaxSize()) {
        if (isPin) PinScreen(entry, onForgotten) else PasswordScreen(entry, onForgotten)
    }

    if (isForgotten) {
        ForgottenDialog(
            entry = rememberPasswordEntry(appPassword, vault::unlockAppWithEncryption, onUnlocked),
            onDismissRequest = { isForgotten = false },
        )
    }
}

/** For anything that takes a keyboard. */
@Composable
private fun PasswordScreen(entry: PasswordEntry, onForgotten: (() -> Unit)?) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    // Centred in what the keyboard leaves, and scrolled where that is too little.
    Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()).padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            LockHeader(stringResource(AMMR.strings.am_app_password_enter), problem = null)
            EntryField(
                entry = entry,
                label = stringResource(MR.strings.password),
                wrong = stringResource(AMMR.strings.am_app_password_wrong),
                keyboardType = KeyboardType.Password,
                modifier = Modifier.focusRequester(focus),
            )
            Button(enabled = entry.canSubmit, onClick = entry::submit) {
                Text(stringResource(MR.strings.action_ok))
            }
            ForgottenButton(onForgotten)
        }
    }
}

/** Laid out as Android's own lock screen is for a PIN: the dots above, round keys below. */
@Composable
private fun PinScreen(entry: PasswordEntry, onForgotten: (() -> Unit)?) {
    val problem = when {
        entry.waitSeconds > 0 -> stringResource(AMMR.strings.am_app_password_wait, entry.waitSeconds)
        entry.isWrong -> stringResource(AMMR.strings.am_app_pin_wrong)
        else -> null
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            // A keyboard that is plugged in types here as well.
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val typed = event.utf16CodePoint.takeIf { it in '0'.code..'9'.code }
                when {
                    typed != null -> entry.type(entry.password + typed.toChar())
                    event.key == Key.Backspace -> entry.type(entry.password.dropLast(1))
                    event.key == Key.Enter || event.key == Key.NumPadEnter -> entry.submit()
                    else -> return@onKeyEvent false
                }
                true
            }
            .focusRequester(focus)
            .focusable(),
    ) {
        val isWide = maxWidth > maxHeight
        // Four rows and what is between them, in what there is for them.
        val keySize = ((maxHeight * (if (isWide) 0.8f else 0.58f)) / 5).coerceAtMost(KEY_SIZE)
        val top: @Composable (Modifier) -> Unit = { modifier ->
            Column(
                modifier = modifier,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                LockHeader(stringResource(AMMR.strings.am_app_pin_enter), problem)
                Spacer(Modifier.height(32.dp))
                PinDots(entry.password.length)
            }
        }
        val bottom: @Composable () -> Unit = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                PinPad(entry, keySize)
                Spacer(Modifier.height(8.dp))
                ForgottenButton(onForgotten)
            }
        }
        if (isWide) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                top(Modifier.weight(1f))
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { bottom() }
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().padding(bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                top(Modifier.weight(1f))
                bottom()
            }
        }
    }
}

@Composable
private fun LockHeader(title: String, problem: String?) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Outlined.Lock, contentDescription = null)
        Spacer(Modifier.height(24.dp))
        Text(
            text = problem ?: title,
            style = MaterialTheme.typography.titleLarge,
            color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun PinDots(count: Int) {
    val description = stringResource(AMMR.strings.am_app_pin_length, count)
    val scroll = rememberScrollState()
    // The last of them stays in view, however many there are.
    LaunchedEffect(scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(
        modifier = Modifier
            .height(DOT_SIZE)
            .padding(horizontal = 32.dp)
            .horizontalScroll(scroll, enabled = false)
            .semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        repeat(count) { index ->
            key(index) {
                val scale = remember { Animatable(0f) }
                LaunchedEffect(Unit) { scale.animateTo(1f, spring(dampingRatio = 0.5f)) }
                Box(
                    Modifier
                        .size(DOT_SIZE)
                        .graphicsLayer {
                            scaleX = scale.value
                            scaleY = scale.value
                        }
                        .background(MaterialTheme.colorScheme.onSurface, CircleShape),
                )
            }
        }
    }
}

@Composable
private fun PinPad(entry: PasswordEntry, keySize: Dp) {
    val haptic = LocalHapticFeedback.current
    // Not while one is being checked, or has to be waited for.
    val canType = !entry.isWorking && entry.waitSeconds == 0
    val gap = keySize / 5

    @Composable
    fun Digit(digit: Char) = PinKey(
        size = keySize,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        isEnabled = canType,
        onClick = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            entry.type(entry.password + digit)
        },
    ) {
        Text(text = "$digit", fontSize = with(LocalDensity.current) { (keySize * 0.42f).toSp() })
    }

    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        listOf("123", "456", "789").forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(gap * 1.5f)) { row.forEach { Digit(it) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(gap * 1.5f)) {
            PinKey(
                size = keySize,
                color = MaterialTheme.colorScheme.secondaryContainer,
                isEnabled = canType && entry.password.isNotEmpty(),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    entry.type(entry.password.dropLast(1))
                },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    entry.type("")
                },
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.Backspace,
                    contentDescription = stringResource(AMMR.strings.am_app_pin_delete),
                )
            }
            Digit('0')
            PinKey(
                size = keySize,
                color = MaterialTheme.colorScheme.primary,
                isEnabled = entry.canSubmit,
                onClick = entry::submit,
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.ArrowForward,
                    contentDescription = stringResource(MR.strings.action_ok),
                )
            }
        }
    }
}

@Composable
private fun PinKey(
    size: Dp,
    color: Color,
    isEnabled: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    // Round until pressed, as the phone's own are.
    val interactions = remember { MutableInteractionSource() }
    val isPressed by interactions.collectIsPressedAsState()
    val corner by animateIntAsState(if (isPressed) 30 else 50, label = "corner")
    val contentColor = contentColorFor(color).takeOrElse { MaterialTheme.colorScheme.onSurface }
    CompositionLocalProvider(LocalContentColor provides contentColor) {
        Box(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(percent = corner))
                .background(color)
                .combinedClickable(
                    interactionSource = interactions,
                    indication = LocalIndication.current,
                    enabled = isEnabled,
                    role = Role.Button,
                    onLongClick = onLongClick,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) { content() }
    }
}

@Composable
private fun ForgottenButton(onForgotten: (() -> Unit)?) {
    if (onForgotten == null) return
    TextButton(onClick = onForgotten) {
        Text(stringResource(AMMR.strings.am_app_password_forgotten))
    }
}

private val KEY_SIZE = 80.dp
private val DOT_SIZE = 14.dp

/** Asks for the password downloads are encrypted with instead. */
@Composable
private fun ForgottenDialog(entry: PasswordEntry, onDismissRequest: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(stringResource(AMMR.strings.am_app_password_forgotten)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(AMMR.strings.am_app_password_forgotten_info))
                EntryField(
                    entry = entry,
                    label = stringResource(AMMR.strings.am_app_password_encryption),
                    wrong = stringResource(AMMR.strings.am_vault_wrong_password),
                    keyboardType = KeyboardType.Password,
                    modifier = Modifier.focusRequester(focus),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = entry.canSubmit, onClick = entry::submit) {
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

/** What is being typed, and what came of it. */
private class PasswordEntry(
    private val scope: CoroutineScope,
    private val attempt: suspend (String) -> AppPassword.Outcome,
    private val onUnlocked: (AppPassword.Outcome.Right) -> Unit,
) {
    // Not saveable: that would write the password to the activity's saved state.
    var password by mutableStateOf("")
        private set
    var isWrong by mutableStateOf(false)
        private set
    var isWorking by mutableStateOf(false)
        private set
    var waitSeconds by mutableIntStateOf(0)

    val canSubmit: Boolean get() = !isWorking && password.isNotEmpty() && waitSeconds == 0

    fun type(value: String) {
        // Not under what is being checked.
        if (isWorking) return
        password = value
        isWrong = false
    }

    fun submit() {
        if (!canSubmit) return
        isWorking = true
        scope.launch {
            val outcome = attempt(password)
            isWorking = false
            if (outcome is AppPassword.Outcome.Right) {
                onUnlocked(outcome)
            } else {
                isWrong = outcome is AppPassword.Outcome.Wrong
                password = ""
            }
        }
    }
}

@Composable
private fun rememberPasswordEntry(
    appPassword: AppPassword,
    attempt: suspend (String) -> AppPassword.Outcome,
    onUnlocked: (AppPassword.Outcome.Right) -> Unit,
): PasswordEntry {
    val scope = rememberCoroutineScope()
    val entry = remember { PasswordEntry(scope, attempt, onUnlocked) }
    // Looked at after every try, and counted down while there is a wait.
    LaunchedEffect(entry.isWorking) {
        do {
            entry.waitSeconds = secondsOf(appPassword.waitMillis())
            delay(500)
        } while (entry.waitSeconds > 0)
    }
    return entry
}

@Composable
private fun EntryField(
    entry: PasswordEntry,
    label: String,
    wrong: String,
    keyboardType: KeyboardType,
    modifier: Modifier,
) {
    val problem = when {
        entry.waitSeconds > 0 -> stringResource(AMMR.strings.am_app_password_wait, entry.waitSeconds)
        entry.isWrong -> wrong
        else -> null
    }
    OutlinedTextField(
        value = entry.password,
        onValueChange = entry::type,
        modifier = modifier,
        label = { Text(label) },
        supportingText = problem?.let { { Text(it) } },
        isError = problem != null,
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = keyboardType,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { entry.submit() }),
    )
}

/** Rounded up, so that it is not over while it says 0. */
private fun secondsOf(millis: Long): Int = ((millis + 999) / 1000).toInt()
// <-- AM (APP_PASSWORD)
