// AM (ENCRYPTED_DOWNLOADS) -->
package eu.kanade.tachiyomi.data.vault

import android.content.Context
import android.provider.Settings
import android.util.Base64
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences.ForgetVaultOn
import eu.kanade.tachiyomi.core.security.SecurityPreferences.HiddenName
import eu.kanade.tachiyomi.data.decoy.DecoySwitch
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.decoy.Decoy
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/**
 * The keys to encrypted downloads, while there are any in memory.
 *
 * Three of them, because three things need different ones. The master key opens
 * everything, and is active while the user is in Vidi: unlocking brings it back, and
 * leaving puts it away. The queue gives new downloads theirs and outlives that, since
 * downloading does. And what is lined up to play has its own set aside, so that
 * playback carries on in the background as it does for anything else. So does what is
 * to be encrypted or decrypted.
 */
@Inject
@SingleIn(AppScope::class)
class Vault(
    private val preferences: SecurityPreferences,
    private val device: DeviceSeal,
    private val appPassword: AppPassword,
    private val context: Context,
    // AM (DUMMY_PASSWORD)
    private val decoySwitch: Lazy<DecoySwitch>,
) {

    /**
     * Something only the user can answer, and what they answered. [subject] is what it is
     * about, where there is more than one it could be.
     */
    class Request internal constructor(
        val kind: Kind,
        val subject: String? = null,
        /** Whether there is a password of the user's own yet. */
        val hasPassword: Boolean = true,
        /** For [Kind.AppPasswords], which can be for either. */
        private val chooseApp: (suspend (password: String, current: String, isDummy: Boolean) -> AppChoice)? = null,
        private val attempt: suspend (password: String, current: String) -> Boolean = { _, _ -> false },
    ) {
        enum class AppChoice { Done, WrongCurrent, Refused }

        enum class Kind {
            /** To choose the first password. */
            SetUp,

            /** To choose another, which takes the one there is. */
            Change,

            /** For the password there is, to decrypt every download. */
            Unencrypt,

            /** For the password there is. */
            Open,

            /** For the password of one file, which is not that. */
            File,

            /** For the one that opens the downloads on this phone. */
            Downloads,

            /** To choose the app password, which only has to do for this phone. */
            AppPassword,

            /** To choose another, or the dummy password or none, which takes the app password there is. */
            AppPasswords,

            /** For the app password, to confirm [subject]. */
            Confirm,

            /** For the password of a backup, which is then the user's if they have none. */
            Backup,
        }

        internal val answer = CompletableDeferred<Boolean>()

        // AM (LOCAL_NAMES)
        /** For [Kind.Unencrypt], whether that is to be done to the local source as well. */
        @Volatile
        var includesLocal = false

        /** A new password is being chosen, rather than one there is entered. */
        val isChoosing: Boolean get() = when (kind) {
            Kind.SetUp, Kind.Change, Kind.AppPassword, Kind.AppPasswords -> true
            else -> false
        }

        /** Whether [password] was the one, or if another is being chosen, whether [current] was. */
        suspend fun submit(password: String, current: String = ""): Boolean = attempt(password, current)

        /** [password] is empty to have no dummy password. */
        suspend fun submitApp(password: String, current: String, isDummy: Boolean): AppChoice =
            chooseApp?.invoke(password, current, isDummy) ?: AppChoice.Refused
    }

    private val master = MutableStateFlow<HeldMasterKey?>(null)

    // AM (KEYS_SET_ASIDE) -->
    /** Only for what is done in [asWorker]: the rest of Vidi is closed when the vault is. */
    private val work = WorkKeys()
    private val isWorker = ThreadLocal<Boolean>()
    private val workKeys: WorkKeys? get() = work.takeIf { isWorker.get() == true }
    // <-- AM (KEYS_SET_ASIDE)

    private val key: HeldMasterKey? get() = master.value

    private var queue: KeyQueue? = null
    private val playing = ConcurrentHashMap<String, ByteArray>()

    /** Of files made elsewhere, kept for good. */
    private val known = KnownKeys(File(context.filesDir, Decoy.nameOf(context, KNOWN_KEYS_FILE)))

    /** The same until Vidi closes, for a user with no password of their own to keep them with. */
    private val borrowed = ConcurrentHashMap<String, ByteArray>()

    /** Held while changing what is noted about files, which is read, added to and written back. */
    private val notes = Any()

    private val _onResumed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emits when the user may be there to ask, and when there is another password to try. */
    val onResumed = _onResumed.asSharedFlow()

    private val _request = MutableStateFlow<Request?>(null)

    /** What to ask the user, if anything is waiting on it. */
    val request = _request.asStateFlow()

    private val _isOpen = MutableStateFlow(false)
    val isOpen = _isOpen.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Opening and closing, one at a time: they start on their own and touch the key store. */
    private val transitions = Mutex()

    /** The master key put away while the user is out of Vidi and it has not locked yet. */
    private var setAside: String? = null

    /**
     * What the app password gave, while Vidi is unlocked with it: the master key is kept on
     * this phone with that. Null after another way in, or while locked.
     */
    private var appKey: HeldMasterKey? = null

    /** Vidi is unlocked with its own password and not the phone's lock. */
    val usesAppPassword: Boolean
        get() = preferences.useAuthenticator.get() && appPassword.isSet

    private val isLocked: Boolean
        get() = preferences.useAuthenticator.get() && SecureActivityDelegate.isLocked.value

    init {
        // A wipe that was cut short, as [forgetStored] takes the lock last. Or one from when
        // the lock was left there.
        if (hasPassword && preferences.vaultPassword.get().isEmpty()) {
            forgetStored()
            scope.launch { transitions.withLock { if (!hasPassword) forgetSeals() } }
        }
        // What this phone keeps follows what unlocks Vidi.
        merge(
            preferences.useAuthenticator.changes(),
            preferences.forgetVaultOn.changes(),
            preferences.forgetVaultUnusedDays.changes(),
        )
            .onEach { transitions.withLock { keepOnDevice() } }
            .launchIn(scope)
    }

    val hasPassword: Boolean
        get() = preferences.vaultLock.get().isNotEmpty()

    val encryptsDownloads: Boolean
        get() = preferences.encryptDownloads.get()

    // AM (LOCAL_NAMES)
    /** Whether files that were locked with another password are to be locked with the user's. */
    internal val overwritesOthers: Boolean
        get() = encryptsDownloads && preferences.overwritePasswords.get()

    /** Which names of a download being encrypted are to be hidden too. */
    val hiddenDownloadNames: Set<HiddenName>
        get() = preferences.hideDownloadNames.get().let { chosen -> HiddenName.entries.filter { it.name in chosen } }
            .toSet()

    /** Null while there is no password. */
    private val lock: PasswordLock?
        get() = preferences.vaultLock.get().takeIf { it.isNotEmpty() }
            ?.let { PasswordLock.fromByteArray(Base64.decode(it, Base64.NO_WRAP)) }

    private suspend fun setUp(password: String) = withContext(Dispatchers.Default) {
        check(!hasPassword) { "There is a password already, and files that need it" }
        val key = MasterKey.generate()
        val created = withBytesOf(password) {
            keepPassword(key, it)
            PasswordLock.create(key, it)
        }
        preferences.vaultLock.set(Base64.encodeToString(created.toByteArray(), Base64.NO_WRAP))
        transitions.withLock {
            open(key)
            keepOnDevice(renew = true)
        }
        _onResumed.tryEmit(Unit)
    }

    /**
     * Locks the master key and every download with [password] instead, those there are
     * already in the background. False if [current] is not the password now: getting into
     * Vidi is enough to watch what is in it, and not to take it over.
     */
    private suspend fun change(current: String, password: String): Boolean = withContext(Dispatchers.Default) {
        val key = withBytesOf(current) { lock?.open(it) } ?: return@withContext false
        val created = withBytesOf(password) { PasswordLock.create(key, it) }
        discardReady {
            // The lock last: VaultBackups takes it as saying that the password is there.
            withBytesOf(password) { keepPassword(key, it) }
            preferences.vaultLock.set(Base64.encodeToString(created.toByteArray(), Base64.NO_WRAP))
        }
        transitions.withLock {
            open(key)
            keepOnDevice(renew = true)
        }
        // For files from before a reinstall that have yet to be opened.
        withBytesOf(current, ::addPassword)?.let { old ->
            synchronized(notes) { preferences.vaultOldPasswords.set(preferences.vaultOldPasswords.get() + old) }
        }
        preferences.vaultIsPasswordNew.set(true)
        _onResumed.tryEmit(Unit)
        // The user may have left while it was working.
        if (!isOnScreen) pause()
        true
    }

    @Volatile
    private var isChanging = false

    /** What is ready for the next files is locked with the password there was before [change]. */
    private suspend inline fun discardReady(change: () -> Unit) {
        isChanging = true
        try {
            preparing.withLock {
                change()
                while (true) {
                    val old = ready.tryReceive().getOrNull() ?: break
                    readyCount.decrementAndGet()
                    old.keys.wipe()
                }
                // AM (KEYS_SET_ASIDE)
                work.wipe()
            }
        } finally {
            isChanging = false
        }
    }

    /**
     * Stops encrypting, and has every download there is decrypted in the background. False
     * if [password] is not the one: like changing it, this is more than getting into Vidi
     * allows.
     */
    private suspend fun unencrypt(password: String): Boolean = withContext(Dispatchers.Default) {
        if (!open(password)) return@withContext false
        unencryptions.incrementAndGet()
        preferences.encryptDownloads.set(false)
        preferences.vaultIsUnencrypting.set(true)
        _onResumed.tryEmit(Unit)
        // The user may have left while it was working.
        if (!isOnScreen) pause()
        true
    }

    /** How many times that was done since Vidi opened, for telling what was downloading then. */
    private val unencryptions = AtomicInteger()

    /** Whether [password] was the one. */
    private suspend fun open(password: String): Boolean = withContext(Dispatchers.Default) {
        val key = withBytesOf(password) { bytes ->
            lock?.open(bytes)?.also { keepPassword(it, bytes) }
        } ?: return@withContext false
        // It being asked for means that what this phone kept did not open.
        transitions.withLock {
            // Wiped meanwhile.
            if (!hasPassword) return@withContext false
            open(key)
            keepOnDevice(renew = true)
        }
        true
    }

    /**
     * Clears the password and all that came of it from this phone, stored and in memory: it
     * is as if none had been chosen. Downloads locked with it are like any made elsewhere.
     * What is already playing or downloading has keys of its own and is not interrupted.
     */
    suspend fun forgetOnDevice() = transitions.withLock { forget() }

    /** [forgetOnDevice], for a screen that does not stay to wait for it. */
    fun forgetSoon() {
        scope.launch { forgetOnDevice() }
    }

    // AM (KEYS_SET_ASIDE) -->
    /** What runs in this is let use what [prepareWork] has set aside. */
    internal fun asWorker(): CoroutineContext = isWorker.asContextElement(true)

    /** The names of what can be done whether or not the vault is open. */
    internal val readyWork: StateFlow<Set<String>> get() = work.ready

    /**
     * Sets the keys aside to what is in [needs], by name, which is in [readyWork] from then on.
     * Not if the vault closes on it before the last of them is certain. Each new file takes the
     * password, and so most of a second.
     */
    internal suspend fun prepareWork(needs: Map<String, WorkKeys.Needs>) = withContext(Dispatchers.Default) {
        preparing.withLock {
            needs.values.flatMap { it.files }.forEach { file ->
                val content = contentKeyOnPhone(file) ?: return@forEach
                work.put(idOf(file), content, detailsKey(file))
            }
            if (!isOpen.value) return@withLock
            val count = needs.values.sumOf { it.newFiles }
            if (count > 0) {
                val password = key?.use(::passwordBehind)
                if (password == null && !isOpen.value) return@withLock
                if (password != null && !prepareNew(count, password)) return@withLock
            }
            work.markReady(needs.keys)
        }
    }

    /** False if [discardReady] is to discard them. Erases [password]. */
    private suspend fun prepareNew(count: Int, password: ByteArray): Boolean = try {
        val left = AtomicInteger(count)
        val cores = Runtime.getRuntime().availableProcessors() / 2
        coroutineScope {
            repeat(Scrypt.workersFor(minOf(MAX_WORKERS, cores, count))) {
                launch {
                    val scrypt = Scrypt()
                    while (!isChanging && left.getAndDecrement() > 0) {
                        val keys = queue?.take() ?: break
                        val header = AgeFile.headerOf(keys.content, password, scrypt)
                        work.put(ReadyKeys(keys, header, preferences.vaultLock.get()))
                    }
                }
            }
        }
        !isChanging
    } finally {
        password.fill(0)
    }

    /** What was to be done with [name] takes more than was set aside for it. */
    internal fun prepareAgain(name: String) = work.markUnready(name)

    /** There is nothing left to do, or none of it can be done until the vault is open. */
    internal fun endWork() = work.wipe()
    // <-- AM (KEYS_SET_ASIDE)

    private suspend fun forget() {
        setAside = null
        close()
        forgetStored()
        // The next password comes with a master key of its own, and so with another queue.
        discardReady { queue = null }
        borrowed.keys.toList().forEach { id -> borrowed.remove(id)?.fill(0) }
        // What there is no answer to any more.
        _request.value?.takeIf { it.kind in NEEDING_PASSWORD }?.let { answer(it, done = false) }
        forgetSeals()
        withContext(Dispatchers.IO) {
            // Those there are now are what the next password is entered in front of.
            if (preferences.forgetsVaultOn(ForgetVaultOn.NEW_FINGERPRINT)) device.noteFingerprints()
        }
        _onResumed.tryEmit(Unit)
    }

    private suspend fun forgetSeals() {
        // It is held with one of them, and is what the next password is to be kept with.
        val held = appKey?.use { key -> MasterKey(key.use { it.copyOf() }) }
        withContext(Dispatchers.IO) { device.forget() }
        held?.let(::holdAppKey)
    }

    /** VaultBackups does the same with what it keeps, once the lock is gone. */
    private fun forgetStored() {
        known.clear()
        synchronized(notes) { preferences.ofPassword.forEach { it.delete() } }
        // They are to be found again, for the user to unlock if they choose to. Not by being
        // asked for what they have just wiped.
        preferences.hasAskedForDownloads.set(true)
        preferences.encryptedDownloadsToFind.set(preferences.encryptedDownloadsToFind.get() + 1)
        preferences.vaultLock.delete()
    }

    private inline fun <T> withBytesOf(password: String, block: (ByteArray) -> T): T {
        val bytes = password.toByteArray()
        return try {
            block(bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /** New files are locked with the password itself, so it is kept - behind the master key. */
    private fun keepPassword(key: MasterKey, password: ByteArray) {
        val sealed = key.use { seal(derive(it, ByteArray(0), PASSWORD_PURPOSE), password) }
        preferences.vaultPassword.set(Base64.encodeToString(sealed, Base64.NO_WRAP))
    }

    private fun passwordBehind(key: MasterKey): ByteArray? {
        val sealed = preferences.vaultPassword.get().takeIf { it.isNotEmpty() } ?: return null
        return key.use { unseal(derive(it, ByteArray(0), PASSWORD_PURPOSE), Base64.decode(sealed, Base64.NO_WRAP)) }
    }

    /**
     * Makes the vault active if the user is in Vidi and it is unlocked. Called on both, with
     * what the app password gave if that is what unlocked it.
     */
    fun resume(unlockedWith: AppPassword.Outcome.Right? = null) {
        scope.launch {
            unlockedWith?.key?.let { key -> transitions.withLock { holdAppKey(key) } }
            // Downloads may have been waiting for someone to ask.
            if (!reopen() && waiting.get() > 0) awaitReady()
            _onResumed.tryEmit(Unit)
        }
    }

    /** Puts the master key away. Called when Vidi leaves the screen. */
    fun pause() {
        scope.launch {
            transitions.withLock {
                // Not if the user came back before this had its turn.
                if (isOnScreen) return@withLock
                val key = master.value ?: return@withLock
                setAside = if (isLocked) null else key.sealed
                if (isLocked) dropAppKey()
                close()
            }
        }
    }

    /**
     * Brings the master key back from what this phone keeps. False where it keeps none
     * that opens - a new phone, or one whose screen lock was removed - which is when the
     * password is needed.
     */
    private suspend fun reopen(): Boolean = transitions.withLock {
        if (master.value != null) return@withLock true
        if (!hasPassword || preferences.vaultPassword.get().isEmpty()) return@withLock false
        if (!isOnScreen) return@withLock false
        if (isLocked) {
            // From here only an unlock opens it.
            setAside = null
            dropAppKey()
            return@withLock false
        }
        if (withContext(Dispatchers.IO) { isToForget() }) {
            logcat(LogPriority.INFO) { "ENCRYPTED_DOWNLOADS forgetting the password, as set" }
            forget()
            return@withLock false
        }
        val bytes = withContext(Dispatchers.IO) {
            setAside?.let(device::open)
                ?: preferences.vaultOnDevice.get().takeIf { it.isNotEmpty() }?.let(::openKept)
        } ?: return@withLock false
        // Kept rather than set aside is what has just taken an unlock to open.
        val isAfterUnlock = setAside == null
        setAside = null
        open(MasterKey(bytes))
        if (isAfterUnlock) keepInChip()
        keepOnDevice()
        // The password may have been asked for before the user got to unlocking.
        _request.value?.takeIf { it.kind == Request.Kind.Open }?.let { answer(it, done = true) }
        true
    }

    /**
     * Leaves the master key on this phone, to be opened by whatever opens Vidi. [renew]
     * replaces what is there already.
     */
    private suspend fun keepOnDevice(renew: Boolean = false) {
        val key = master.value ?: return
        val hasLock = preferences.useAuthenticator.get()
        val kept = device.kindOf(preferences.vaultOnDevice.get())
        if (usesAppPassword) {
            // Not there after getting in with the other password, which is no reason to
            // lose what the app password still opens.
            val key = appKey ?: return
            val isKept = !renew && preferences.vaultOnDevice.get().startsWith(APP_KEY_PREFIX) && !isExpiryDue()
            if (!isKept) keepWithAppKey(key)
            return
        }
        val isKept = if (hasLock) {
            kept == DeviceSeal.Kind.Unlock || kept == DeviceSeal.Kind.UnlockInChip
        } else {
            kept == DeviceSeal.Kind.Phone
        }
        if (renew || !isKept || isExpiryDue()) {
            seal(key, if (hasLock) DeviceSeal.Kind.Unlock else DeviceSeal.Kind.Phone, orElse = "")
        }
    }

    /**
     * Moves what is kept into the security chip, where the phone has one. Only right after
     * an unlock, which is when the chip will take it. Left as it is if the chip refuses.
     */
    private suspend fun keepInChip() {
        val key = master.value ?: return
        val isInPlace = device.kindOf(preferences.vaultOnDevice.get()) == DeviceSeal.Kind.UnlockInChip
        if (!preferences.useAuthenticator.get() || usesAppPassword || !device.hasChip || hasChipRefused) return
        if (isInPlace && !isExpiryDue()) return
        hasChipRefused = !seal(key, DeviceSeal.Kind.UnlockInChip, orElse = null)
    }

    private var hasChipRefused = false

    /** Whether it could be. If not, what is kept becomes [orElse], unless that is null. */
    private suspend fun seal(key: HeldMasterKey, kind: DeviceSeal.Kind, orElse: String?): Boolean {
        val until = expiry()
        val sealed = withContext(Dispatchers.IO) { key.use { device.trySeal(kind, it, until?.let(::Date)) } }
        (sealed ?: orElse)?.let { preferences.vaultOnDevice.set(it) }
        if (sealed != null) noteKept(until)
        return sealed != null
    }

    private fun noteKept(until: Long?) {
        preferences.vaultKeptUntil.set(until ?: 0)
        preferences.vaultKeptBoot.set(bootCount())
    }

    // --- App password -----------------------------------------------------------

    private fun holdAppKey(key: MasterKey) {
        appKey?.wipe()
        appKey = HeldMasterKey(key, device)
    }

    private fun dropAppKey() {
        appKey?.wipe()
        appKey = null
    }

    private fun keepWithAppKey(key: HeldMasterKey) {
        val held = master.value ?: return
        val sealed = held.use { bytes ->
            key.useKeyFor(APP_KEY_PURPOSE) { appKey -> bytes.use { seal(appKey, it) } }
        } ?: return
        preferences.vaultOnDevice.set(APP_KEY_PREFIX + Base64.encodeToString(sealed, Base64.NO_WRAP))
        noteKept(expiry())
    }

    private fun openKept(kept: String): ByteArray? {
        if (!kept.startsWith(APP_KEY_PREFIX)) return device.open(kept)
        val sealed = Base64.decode(kept.removePrefix(APP_KEY_PREFIX), Base64.NO_WRAP)
        return appKey?.useKeyFor(APP_KEY_PURPOSE) { unseal(it, sealed) }
    }

    /** Has the user choose an app password, which is what unlocks Vidi from then on. False if they did not. */
    suspend fun awaitAppPassword(): Boolean = canAsk &&
        ask(
            Request(Request.Kind.AppPassword) { password, _ ->
                if (Decoy.isActive(context) && !appPassword.isSet) {
                    // Without a lock there is nowhere else to enter the real one.
                    when (val outcome = appPassword.checkOther(password)) {
                        is AppPassword.Outcome.Right -> decoySwitch.value.cross(outcome)
                        is AppPassword.Outcome.TooSoon -> return@Request false
                        is AppPassword.Outcome.Wrong -> Unit
                    }
                }
                setAppPassword(password)
            },
        )

    private suspend fun setAppPassword(password: String): Boolean {
        val key = appPassword.set(password) ?: return false
        transitions.withLock {
            holdAppKey(key)
            keepOnDevice(renew = true)
        }
        return true
    }

    // AM (DUMMY_PASSWORD) -->
    /** Has the user choose another app password, or the dummy password, or remove that. */
    suspend fun awaitAppPasswords(): Boolean = canAsk &&
        ask(
            Request(
                kind = Request.Kind.AppPasswords,
                chooseApp = { password, current, isDummy ->
                    when {
                        !isAppPassword(current) -> Request.AppChoice.WrongCurrent
                        if (isDummy) appPassword.setDummy(password) else setAppPassword(password) ->
                            Request.AppChoice.Done
                        else -> Request.AppChoice.Refused
                    }
                },
            ),
        )
    // <-- AM (DUMMY_PASSWORD)

    /** The phone's own lock, or none, from here on. */
    suspend fun clearAppPassword() = transitions.withLock {
        appPassword.clear()
        dropAppKey()
        keepOnDevice()
    }

    /** Has the user show that they know the app password before something is changed. */
    suspend fun awaitConfirmation(title: String): Boolean = canAsk &&
        ask(
            Request(Request.Kind.Confirm, subject = title) { password, _ -> isAppPassword(password) },
        )

    private suspend fun isAppPassword(password: String): Boolean {
        val outcome = appPassword.check(password)
        forgetIfDue(outcome)
        (outcome as? AppPassword.Outcome.Right)?.key?.wipe()
        // Or the other one, or whoever has forgotten this could not change it.
        val isOther = outcome is AppPassword.Outcome.Wrong && openMaster(password)?.wipe() != null
        if (isOther) appPassword.forgetWrong()
        return outcome is AppPassword.Outcome.Right || isOther
    }

    /** Whether [password], the app password, unlocks Vidi. Does not return if it is the other Vidi it unlocks. */
    suspend fun unlockApp(password: String): AppPassword.Outcome =
        appPassword.check(password, mayBeOther = true).also {
            forgetIfDue(it)
            crossIfOther(it)
        }

    // AM (DUMMY_PASSWORD)
    private suspend fun crossIfOther(outcome: AppPassword.Outcome) {
        if (outcome is AppPassword.Outcome.Right && outcome.isOther) decoySwitch.value.cross(outcome)
    }

    /**
     * Whether [password], the one downloads are encrypted with, does: the way in for someone
     * who has forgotten the other. Tries at it are tries at that.
     */
    suspend fun unlockAppWithEncryption(password: String): AppPassword.Outcome {
        val outcome = appPassword.attempt { openMaster(password)?.let { AppPassword.Outcome.Right(it) } }
        forgetIfDue(outcome)
        val key = (outcome as? AppPassword.Outcome.Right)?.key ?: return outcome
        transitions.withLock { if (hasPassword) open(key) }
        return AppPassword.Outcome.Right(null)
    }

    private fun openMaster(password: String): MasterKey? =
        withBytesOf(password) { bytes -> lock?.open(bytes)?.also { keepPassword(it, bytes) } }

    private suspend fun forgetIfDue(outcome: AppPassword.Outcome) {
        val tries = (outcome as? AppPassword.Outcome.Wrong)?.tries ?: return
        if (!preferences.forgetsVaultOn(ForgetVaultOn.WRONG_APP_PASSWORDS)) return
        if (tries < preferences.forgetVaultWrongTries.get() || !hasPassword) return
        logcat(LogPriority.INFO) { "APP_PASSWORD forgetting the password, as set" }
        forgetOnDevice()
    }

    // --- Forgetting by itself -------------------------------------------------

    private fun expiry(): Long? = preferences.forgetVaultUnusedDays.get()
        .takeIf { preferences.forgetsVaultOn(ForgetVaultOn.UNUSED) }
        ?.let { System.currentTimeMillis() + it.days.inWholeMilliseconds + EXPIRY_LEEWAY.inWholeMilliseconds }

    /** Whether what is kept is good for another length of time than it should be from now. */
    private fun isExpiryDue(): Boolean {
        val kept = preferences.vaultKeptUntil.get()
        val wanted = expiry() ?: return kept != 0L
        // Put off by the leeway at a time: it takes a new key, and Vidi is opened often.
        return kept == 0L || abs(wanted - kept) > EXPIRY_LEEWAY.inWholeMilliseconds
    }

    /** Whether something has happened that the user wants the password forgotten for. */
    private fun isToForget(): Boolean {
        val boot = bootCount()
        val hasRestarted = preferences.vaultKeptBoot.get() != boot
        preferences.vaultKeptBoot.set(boot)
        val until = preferences.vaultKeptUntil.get()
        return preferences.forgetsVaultOn(ForgetVaultOn.RESTART) && hasRestarted ||
            preferences.forgetsVaultOn(ForgetVaultOn.NEW_FINGERPRINT) && device.haveFingerprintsChanged() ||
            until != 0L && System.currentTimeMillis() > until
    }

    private fun bootCount(): Int =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    /** Before the setting to forget on a new fingerprint is turned on: new since now. */
    suspend fun noteFingerprints() = withContext(Dispatchers.IO) { device.noteFingerprints() }

    @Synchronized
    private fun open(key: MasterKey) {
        // One queue for as long as there is this master key: downloads already waiting on it
        // are not to be left holding the end of another.
        if (queue == null) queue = KeyQueue(key)
        master.value?.wipe()
        master.value = HeldMasterKey(key, device)
        _isOpen.value = true
        prepare()
    }

    @Synchronized
    private fun close() {
        master.value?.wipe()
        master.value = null
        _isOpen.value = false
    }

    // --- Asking ---------------------------------------------------------------

    /** Has the user choose a password, unless there is one. False if they did not. */
    suspend fun awaitSetUp(): Boolean = hasPassword ||
        ask(
            Request(Request.Kind.SetUp) { password, _ ->
                if (!hasPassword) setUp(password)
                true
            },
        )

    /**
     * The vault open, with whatever that takes. The setting to encrypt can be there before
     * a password is, from a backup, and nothing is to go unencrypted for that.
     */
    private suspend fun awaitReady(): Boolean = if (hasPassword) awaitOpen() else canAsk && awaitSetUp()

    /** Has the user choose another password. False if they did not. */
    suspend fun awaitChange(): Boolean = hasPassword && canAsk &&
        ask(Request(Request.Kind.Change) { password, current -> change(current, password) })

    /** Has the user enter the password to have every download decrypted. False if they did not. */
    suspend fun awaitUnencrypt(onBegun: (includesLocal: Boolean) -> Unit): Boolean {
        if (!hasPassword || !canAsk) return false
        lateinit var request: Request
        request = Request(Request.Kind.Unencrypt) { password, _ ->
            unencrypt(password).also { if (it) onBegun(request.includesLocal) }
        }
        return ask(request)
    }

    /**
     * Has the user enter the password, unless it is not needed. False if they did
     * not, or if Vidi is locked or not on screen to ask them.
     */
    suspend fun awaitOpen(): Boolean {
        if (isOpen.value || reopen()) return true
        if (!hasPassword || !canAsk) return false
        return ask(Request(Request.Kind.Open) { password, _ -> open(password) })
    }

    /**
     * Whether [file] can be opened, having asked for whatever that takes if [mayAsk].
     * [isDownload] for one of the user's own, whose password is then theirs if they have none.
     */
    internal suspend fun awaitKeyTo(file: AgeFile, name: String, isDownload: Boolean, mayAsk: Boolean): Boolean {
        if (canOpen(file)) return true
        if (hasPassword) {
            if (!isOpen.value && !(mayAsk && awaitOpen())) return false
            if (canOpen(file) || unlockWithKnown(file)) return true
        }
        if (!file.hasPassword || !mayAsk || !canAsk) return false
        if (isDownload && !hasPassword) return askForDownloads(listOf(file)) && canOpen(file)
        val request = Request(Request.Kind.File, subject = name) { password, _ ->
            unlockWith(password, listOf(file), isOwn = false)
        }
        return ask(request) && canOpen(file)
    }

    /** Has the user enter a password that opens one of [files]. */
    internal suspend fun askForDownloads(files: List<AgeFile>): Boolean {
        if (!canAsk || hasPassword && !awaitOpen()) return false
        val request = Request(Request.Kind.Downloads, hasPassword = hasPassword) { password, _ ->
            unlockWith(password, files, isOwn = !hasPassword)
        }
        return ask(request)
    }

    internal suspend fun askForBackup(attempt: suspend (password: String) -> Boolean): Boolean =
        canAsk && ask(Request(Request.Kind.Backup, hasPassword = hasPassword) { password, _ -> attempt(password) })

    // AM (OPEN_ENCRYPTED_FILE)
    /** Returns once there is someone to ask: with Vidi on screen, and unlocked. */
    internal suspend fun awaitSomeone() {
        combine(
            ProcessLifecycleOwner.get().lifecycle.currentStateFlow,
            SecureActivityDelegate.isLocked,
            preferences.useAuthenticator.changes(),
        ) { _, _, _ -> canAsk }.first { it }
    }

    /** Whether there is anyone to ask. */
    internal val canAsk: Boolean get() = isOnScreen && !isLocked

    /**
     * One question at a time, and one however many are waiting on it: those after the
     * same thing all want the same answer.
     */
    private suspend fun ask(request: Request): Boolean {
        while (true) {
            val asked = synchronized(_request) {
                _request.value ?: request.also { _request.value = it }
            }
            val done = asked.answer.await()
            if (asked.kind == request.kind && asked.subject == request.subject) return done
        }
    }

    fun answer(request: Request, done: Boolean) {
        synchronized(_request) { if (_request.value === request) _request.value = null }
        request.answer.complete(done)
    }

    private val isOnScreen: Boolean
        get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    // --- Keys -----------------------------------------------------------------

    /** Keys that are ready to use, with the beginning of the file they are for. */
    class ReadyKeys internal constructor(
        val keys: FileKeys,
        internal val header: ByteArray,
        /** What [SecurityPreferences.vaultLock] was: the header is locked with the same password. */
        internal val lock: String,
    ) {
        /** What [unencryptions] was when a download was given this. */
        internal var takenAt = 0
    }

    private val readyCount = AtomicInteger()
    private val ready = Channel<ReadyKeys>(Channel.UNLIMITED, onUndeliveredElement = { readyCount.decrementAndGet() })

    /** Downloads waiting for keys there was nobody to unlock Vidi for. */
    private val waiting = AtomicInteger()

    /** How many downloads are to come. */
    @Volatile
    private var expected = 0

    /** One at a time: each takes as much memory as the last, and there is no hurry. */
    private val preparing = Mutex()

    init {
        // The setting is saved after the password it asks for, and so after the vault opens.
        preferences.encryptDownloads.changes()
            .onEach { prepare() }
            .launchIn(scope)
    }

    /**
     * Readies keys for [downloads], since what goes before each file takes the password
     * and most of a second, and by the time its turn comes Vidi may be locked.
     */
    fun expect(downloads: Int) {
        expected = downloads
        if (downloads > 0) prepare()
    }

    /**
     * Carries on once begun, whether or not the user leaves meanwhile, or downloads they
     * queued on the way out would stop there. The password is in memory until it is done.
     */
    private fun prepare() {
        if (!encryptsDownloads) return
        scope.launch {
            preparing.withLock {
                if (readyCount.get() >= wanted) return@withLock
                val password = key?.use(::passwordBehind) ?: return@withLock
                val scrypt = Scrypt()
                try {
                    while (readyCount.get() < wanted && !isChanging) {
                        val keys = queue?.take() ?: break
                        readyCount.incrementAndGet()
                        val header = AgeFile.headerOf(keys.content, password, scrypt)
                        ready.trySend(ReadyKeys(keys, header, preferences.vaultLock.get()))
                    }
                } finally {
                    password.fill(0)
                }
            }
        }
    }

    private val wanted: Int
        get() = expected + SPARE_KEYS

    /**
     * Keys for a new download, waiting for Vidi to be unlocked if there are none ready.
     * Null if the user turns encryption off instead.
     */
    suspend fun takeKeys(): ReadyKeys? {
        val taken = ready.tryReceive().getOrNull() ?: run {
            waiting.incrementAndGet()
            try {
                // Unlocking is what readies some, whoever does it and whenever.
                if (awaitReady()) prepare()
                receiveKeys()
            } finally {
                waiting.decrementAndGet()
            }
        } ?: return null
        readyCount.decrementAndGet()
        prepare()
        return taken.also { it.takenAt = unencryptions.get() }
    }

    // AM (ENCRYPT_ONE)
    /**
     * Keys for a file the user has asked to have encrypted, whether or not new downloads
     * are. Null while the vault is closed, once those from [prepareWork] have run out.
     */
    internal suspend fun newKeys(): ReadyKeys? {
        val keys = workKeys?.take()?.also { it.takenAt = unencryptions.get() } ?: makeKeys() ?: return null
        // AM (KEYS_SET_ASIDE): what was made with them is looked into again.
        workKeys?.put(idOf(keys.keys.position), keys.keys.content.copyOf(), keys.keys.details.copyOf())
        return keys
    }

    private suspend fun makeKeys(): ReadyKeys? = withContext(Dispatchers.Default) {
        preparing.withLock {
            val password = key?.use(::passwordBehind) ?: return@withLock null
            try {
                val keys = queue?.take() ?: return@withLock null
                ReadyKeys(keys, AgeFile.headerOf(keys.content, password, Scrypt()), preferences.vaultLock.get())
                    .also { it.takenAt = unencryptions.get() }
            } finally {
                password.fill(0)
            }
        }
    }

    private suspend fun receiveKeys(): ReadyKeys? = coroutineScope {
        val isOff = async { preferences.encryptDownloads.changes().first { !it } }
        try {
            select {
                ready.onReceive { it }
                isOff.onAwait { null }
            }
        } finally {
            isOff.cancel()
        }
    }

    /** Whether [contentKey] has one to give, found out without making it. */
    internal fun canOpen(file: AgeFile): Boolean {
        val id = idOf(file)
        if (playing.containsKey(id) || borrowed.containsKey(id) || masterOf(file) != null) return true
        // AM (KEYS_SET_ASIDE)
        if (workKeys?.contains(id) == true) return true
        return key != null && known.contains(file.position)
    }

    /** The caller's to erase, as is [detailsKey]. */
    internal fun contentKey(file: AgeFile): ByteArray? {
        val id = idOf(file)
        return playing[id]?.copyOf() ?: borrowed[id]?.copyOf() ?: contentKeyOnPhone(file)
    }

    private fun contentKeyOnPhone(file: AgeFile): ByteArray? {
        // AM (KEYS_SET_ASIDE)
        workKeys?.contentOf(idOf(file))?.let { return it }
        masterOf(file)?.let { own -> return own.use { KeyQueue.contentKeyAt(it, file.position) } }
        if (!known.contains(file.position)) return null
        return key?.useKeyFor(KNOWN_KEYS_PURPOSE) { known.get(file.position, it) }
    }

    /** Null for a file that is not the user's own, or one they have entered the password to. */
    internal fun detailsKey(file: AgeFile): ByteArray? =
        // AM (KEYS_SET_ASIDE)
        workKeys?.detailsOf(idOf(file))
            ?: key?.takeIf { file.position.isOf(it.id) || known.contains(file.position) }?.detailsKeyAt(file.position)

    // --- Files made elsewhere ---------------------------------------------------

    /**
     * Opens [file] with one of the passwords there are, if any does, and keeps its key.
     * Slow: every one of them has to be tried. So one that none opens is not tried again
     * until there is another.
     */
    internal suspend fun unlockWithKnown(file: AgeFile, scrypt: Scrypt = Scrypt()): Boolean =
        withContext(Dispatchers.Default) {
            if (!file.hasPassword || idOf(file) in preferences.vaultUnopened.get()) return@withContext false
            val held = key ?: return@withContext false
            val current = held.use(::passwordBehind)
            if (current != null && unlock(file, current, scrypt)) {
                noteUnlocked(file, isOther = false)
                return@withContext true
            }
            val others = preferences.vaultOtherPasswords.get()
            val isOpened = others.any { sealed ->
                val password = held.useKeyFor(PASSWORD_PURPOSE) { unseal(it, Base64.decode(sealed, Base64.NO_WRAP)) }
                (password != null && unlock(file, password, scrypt)).also { if (it) noteUnlocked(file, isOther = true) }
            }
            synchronized(notes) {
                // Unless it closed meanwhile, or another password has come since.
                if (!isOpened && key != null && preferences.vaultOtherPasswords.get() == others) {
                    preferences.vaultUnopened.set(preferences.vaultUnopened.get() + idOf(file))
                }
            }
            isOpened
        }

    /** Whether [password], which is erased, is [file]'s. */
    private fun unlock(file: AgeFile, password: ByteArray, scrypt: Scrypt): Boolean {
        val fileKey = try {
            file.unlock(password, scrypt) ?: return false
        } catch (e: IOException) {
            logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not try a password" }
            return false
        } finally {
            password.fill(0)
        }
        learn(file, fileKey)
        return true
    }

    private fun learn(file: AgeFile, fileKey: ByteArray) {
        val isKept = try {
            key?.useKeyFor(KNOWN_KEYS_PURPOSE) { known.put(file.position, fileKey, it) } != null
        } catch (e: IOException) {
            // Known until Vidi closes, and asked for again after.
            logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not write a file's key" }
            true
        }
        if (isKept) fileKey.fill(0) else borrowed[idOf(file)] = fileKey
    }

    /**
     * Whether [password] opens one of [files]. It is tried on others from then on, or if it
     * [isOwn], becomes the user's.
     */
    private suspend fun unlockWith(password: String, files: List<AgeFile>, isOwn: Boolean): Boolean =
        withContext(Dispatchers.Default) {
            val scrypt = Scrypt()
            val (file, fileKey) = withBytesOf(password) { bytes ->
                files.firstNotNullOfOrNull { file ->
                    try {
                        file.unlock(bytes, scrypt)?.let { file to it }
                    } catch (e: IOException) {
                        logcat(LogPriority.WARN, e) { "ENCRYPTED_DOWNLOADS could not try a password" }
                        null
                    }
                }
            } ?: return@withContext false
            if (hasPassword) {
                withBytesOf(password, ::addPassword)
            } else if (isOwn) {
                setUp(password)
            }
            learn(file, fileKey)
            noteUnlocked(file, isOther = !isOwn)
            _onResumed.tryEmit(Unit)
            true
        }

    /** What it is kept as among the others, or null if it is the user's own or cannot be kept now. */
    private fun addPassword(password: ByteArray): String? {
        val held = key ?: return null
        if (usePasswords { current, _ -> current.contentEquals(password) } != false) return null
        preferences.vaultOtherPasswords.get().firstOrNull { kept ->
            val other = held.useKeyFor(PASSWORD_PURPOSE) { unseal(it, Base64.decode(kept, Base64.NO_WRAP)) }
            other?.contentEquals(password).also { other?.fill(0) } == true
        }?.let { return it }
        val sealed = held.useKeyFor(PASSWORD_PURPOSE) { seal(it, password) }
            ?.let { Base64.encodeToString(it, Base64.NO_WRAP) } ?: return null
        synchronized(notes) {
            val others = preferences.vaultOtherPasswords.get()
            preferences.vaultOtherPasswords.set(others + sealed)
            // What none opened before, this one might.
            preferences.vaultUnopened.set(emptySet())
        }
        preferences.encryptedDownloadsToFind.set(preferences.encryptedDownloadsToFind.get() + 1)
        return sealed
    }

    /** Every download opens with the user's password by now, so those it was before are of no use. */
    internal fun forgetOldPasswords() = synchronized(notes) {
        val old = preferences.vaultOldPasswords.get()
        if (old.isEmpty()) return@synchronized
        logcat(LogPriority.INFO) { "ENCRYPTED_DOWNLOADS forgetting ${old.size} old passwords" }
        preferences.vaultOtherPasswords.set(preferences.vaultOtherPasswords.get() - old)
        preferences.vaultOldPasswords.delete()
    }

    /** One of the downloads goes on needing one of them, so they are kept like any other. */
    internal fun keepOldPasswords() = synchronized(notes) { preferences.vaultOldPasswords.delete() }

    /** Whether none of the passwords there are opens [file]. */
    internal fun isUnopened(id: String): Boolean = id in preferences.vaultUnopened.get()

    /** Runs [block] with the user's password and the others they have entered. Null while closed. */
    internal fun <T> usePasswords(block: (current: ByteArray, others: List<ByteArray>) -> T): T? {
        val held = key ?: return null
        val current = held.use(::passwordBehind) ?: return null
        val others = preferences.vaultOtherPasswords.get().mapNotNull { sealed ->
            held.useKeyFor(PASSWORD_PURPOSE) { unseal(it, Base64.decode(sealed, Base64.NO_WRAP)) }
        }
        return try {
            block(current, others)
        } finally {
            (others + current).forEach { it.fill(0) }
        }
    }

    /**
     * Takes over what a backup brings: [password], which is the user's own from then on if
     * they have none, and [others].
     */
    internal suspend fun adopt(password: ByteArray, others: List<ByteArray>) {
        if (!hasPassword) setUp(String(password)) else if (!isOpen.value) reopen()
        (others + password).forEach { addPassword(it) }
        // Restoring goes on without the user there.
        if (!isOnScreen) pause()
    }

    /** That a password was needed for [file], and whether it was one that is not the user's. */
    private fun noteUnlocked(file: AgeFile, isOther: Boolean) {
        if (!preferences.overwritePasswords.get()) return
        if (encryptsDownloads) {
            if (isOther) noteToUpdate(setOf(idOf(file)))
        } else {
            noteToDecrypt(setOf(idOf(file)))
        }
    }

    /** Files, by [idOf], that are to be locked with the current password. */
    internal fun noteToUpdate(files: Set<String>) = synchronized(notes) {
        preferences.vaultToUpdate.set(preferences.vaultToUpdate.get() + files)
    }

    internal fun noteUpdated(files: Set<String>) = synchronized(notes) {
        preferences.vaultToUpdate.set(preferences.vaultToUpdate.get() - files)
    }

    internal fun noteToDecrypt(files: Set<String>) = synchronized(notes) {
        preferences.vaultToDecrypt.set(preferences.vaultToDecrypt.get() + files)
    }

    internal fun noteDecrypted(files: Set<String>) = synchronized(notes) {
        preferences.vaultToDecrypt.set(preferences.vaultToDecrypt.get() - files)
    }

    /**
     * What [file] is to begin with to be locked with the current password, or null while
     * the vault is closed or has no key to it.
     */
    internal fun headerFor(file: AgeFile, scrypt: Scrypt): ByteArray? {
        val password = key?.use(::passwordBehind) ?: return null
        val fileKey = contentKeyOnPhone(file)
        return try {
            fileKey?.let { AgeFile.headerOf(it, password, scrypt) }
        } finally {
            password.fill(0)
            fileKey?.fill(0)
        }
    }

    /** Whether [file] was locked with another password than the user's when it was made, and can be opened. */
    internal fun isOthers(file: AgeFile): Boolean =
        key != null && masterOf(file) == null && known.contains(file.position)

    private fun masterOf(file: AgeFile): HeldMasterKey? =
        key?.takeIf { file.position.isOf(it.id) }

    /** Sets [file]'s key aside for playback. Nothing happens if it cannot be opened now. */
    internal fun keepForPlayback(file: AgeFile) {
        val key = contentKeyOnPhone(file) ?: return
        playing.put(idOf(file), key)?.fill(0)
    }

    fun forgetPlayback() {
        playing.keys.toList().forEach { id -> playing.remove(id)?.fill(0) }
    }

    /** The download [keys] were for is finished. */
    internal fun noteFinished(keys: ReadyKeys) {
        val file = setOf(idOf(keys.keys.position))
        when {
            // While it was going, it was asked for of every download.
            keys.takenAt != unencryptions.get() -> noteToDecrypt(file)
            keys.lock != preferences.vaultLock.get() -> noteToUpdate(file)
            else -> return
        }
        _onResumed.tryEmit(Unit)
    }

    internal fun idOf(file: AgeFile): String = idOf(file.position)

    private fun idOf(position: KeyPosition): String = Base64.encodeToString(position.toByteArray(), Base64.NO_WRAP)

    companion object {
        const val MIN_PASSWORD_LENGTH = 12

        private val NEEDING_PASSWORD = setOf(Request.Kind.Change, Request.Kind.Unencrypt, Request.Kind.Open)

        /** Ready beyond what is queued, for what is added behind the lock. */
        private const val SPARE_KEYS = 4

        /** Each takes 64 MB, and slows what is on screen down. */
        internal const val MAX_WORKERS = 4

        /** How long after its time a password may still be kept, for not making a new key at every unlock. */
        private val EXPIRY_LEEWAY = 3.hours

        private const val PASSWORD_PURPOSE = "vidi password"

        /** Of what is kept on this phone with the app password, beside [DeviceSeal.Kind]'s. */
        private const val APP_KEY_PREFIX = "a:"
        private const val APP_KEY_PURPOSE = "vidi app password"
        private const val KNOWN_KEYS_PURPOSE = "vidi keys of others"
        internal const val KNOWN_KEYS_FILE = "encrypted-file-keys"
    }
}
// <-- AM (ENCRYPTED_DOWNLOADS)
