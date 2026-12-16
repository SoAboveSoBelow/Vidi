package eu.kanade.tachiyomi.ui.player

// AM (PLAYER_HOST_SCREEN) -->
// The real cutover of MainActivity.startPlayerActivity()'s internal path -
// see vidi-single-activity-scoping.md work item 2. Built from what
// PlayerFreshStartScreenSpike and PlayerVoyagerScreenSpike already proved
// on-device this session, plus a direct port of PlayerActivity.onNewIntent()'s
// three-case live-reuse logic (see that function's own LIVE_REDELIVERY_TRUST_FIX
// doc comment for the un-simplified version) - same anime+episode is a no-op,
// same anime different episode calls the existing, already-safe
// viewModel.changeEpisode() directly, a different anime entirely tears down
// and starts fresh (CROSS_SERIES_TEARDOWN_RELAUNCH_FIX's reasoning: hot-swap
// caused flash/bleed).
//
// NOT yet done, deliberately, same as every prior step in this session:
// NotificationReceiver/DeepLinkScreen (still target PlayerActivity directly -
// only MainActivity.startPlayerActivity()'s internal branch is cut over here).
// <-- AM (PLAYER_HOST_SCREEN)

// AM (PLAYER_OVERLAY_MIGRATION) -->
// No longer a Voyager Screen. Every previous attempt at the dummy-pip video
// freeze tried to patch how a SECOND MpvSurface/TextureView reattached the
// same persistent SurfaceTexture when dummy pip took over - invalidate(),
// requestLayout(), toggling hwdec, a full re-attachSurface() sequence, none
// of it held up, because none of it addressed the actual problem: two
// different Views were involved at all. Real apps with a floating mini-player
// don't do that - they keep ONE video surface alive for the whole session and
// just resize/reposition it; fullscreen and mini-player are layout states of
// the same surface, not two surfaces with a handoff between them.
//
// This is that: PlayerHostScreen is now a persistent composable, hosted once
// via PlayerOverlayHost() at MainActivity's root (outside the Navigator
// entirely - Voyager can't show two screens at once, and dummy pip needs the
// library/episode list underneath to stay visible and interactive, so the
// player can't be "the active Navigator screen" for either mode anymore).
// Survives, completely unchanged, across every fullscreen<->dummy-pip
// toggle AND across playlist switches (CROSS_ANIME_IN_PLACE_SWITCH - the
// request is no longer a key()): PlayerScreen's own MpvSurface call is
// never disposed, never recreated, for either transition.
//
// AM (DUMMY_PIP_REAL_SIZE_REVERT) -->
// Dummy pip is NOT a graphicsLayer scale/translate wrapped around a
// fullscreen-sized PlayerScreen - that structure has broken video
// rendering outright twice in this exact codebase (this session alone),
// for two different specific reasons each time, despite being fixed and
// re-verified in between. PlayerScreen renders directly at its own real,
// small size instead. The known tradeoff (mpv's real surface
// reconfiguration cost on every pinch frame) stays unresolved, in
// exchange for a version of this feature that reliably shows video at all.
//
// AM (DUMMY_PIP_REBUILD) -->
// The floating window itself was rebuilt as a self-contained component in
// DummyPipWindow.kt (Samsung-PiP behaviors: fling, edge stash, double-tap
// resize, enter/exit morph) - see that file's header. The real-size rule
// above still holds there: the morph animation's graphicsLayer transform
// is transient (exists only for the ~250ms animation, identity at rest),
// never a persistent wrap around a fullscreen-sized PlayerScreen.
// <-- AM (DUMMY_PIP_REBUILD)
// <-- AM (DUMMY_PIP_REAL_SIZE_REVERT)
// <-- AM (PLAYER_OVERLAY_MIGRATION)

import android.content.pm.ActivityInfo
import androidx.activity.compose.LocalActivity
import animiru.domain.player.model.ControlSurface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.kanade.presentation.components.LocalAppDialogLayer
import eu.kanade.presentation.components.LocalPlayerDialogLayer
import eu.kanade.tachiyomi.animesource.model.SerializableHoster.Companion.serialize
import eu.kanade.tachiyomi.ui.main.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.util.system.logcat
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * Hosted once, at MainActivity's Compose root. Renders the persistent
 * PlayerHostScreen for whatever PlayerMediaHolder.playbackRequestFlow
 * currently holds, or nothing at all if there's no live request.
 */
@Composable
fun PlayerOverlayHost(
    // AM (PLAYER_BACK_PRIORITY_FIX) -->
    // The Navigator's current top screen key, forwarded to PlayerScreen's
    // BackHandler - see that fix tag for why the player's system-back
    // handler must re-register after every background navigation.
    backPressPriorityKey: Any? = null,
    // <-- AM (PLAYER_BACK_PRIORITY_FIX)
) {
    val request by PlayerMediaHolder.playbackRequestFlow.collectAsStateWithLifecycle()
    // AM (CONTROL_BINDINGS): the editor shows the player with nothing playing, so it
    // is the one case where the host renders without a request.
    val layoutEditor by PlayerMediaHolder.layoutEditorFlow.collectAsStateWithLifecycle()
    // AM (SCROLLER_CONTROLS_SURFACE)
    val layoutEditorSurface by PlayerMediaHolder.layoutEditorSurfaceFlow.collectAsStateWithLifecycle()
    val currentRequest = request
    if (currentRequest == null && !layoutEditor) {
        // AM (APP_WIDE_ORIENTATION_RESET_FIX) -->
        // The player locks requestedOrientation while it's up
        // (OrientationOverlay). With the persistent-host architecture
        // MainActivity outlives every player session, and nothing ever
        // reset it - the whole app stayed stuck in the player's last
        // orientation ("auto rotate broken app wide"). Reset to
        // UNSPECIFIED (system/user auto-rotate) whenever no player
        // session is live.
        val activity = LocalActivity.current
        LaunchedEffect(Unit) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        // <-- AM (APP_WIDE_ORIENTATION_RESET_FIX)
        return
    }
    // AM (CROSS_ANIME_IN_PLACE_SWITCH) -->
    // No longer keyed on the request. The key made "new anime = new
    // composition", which on every playlist switch threw away the entire
    // session subtree - including DummyPipContainer's remembered window
    // state (size/position/stash), which visibly reset to default on the
    // next pip entry. One persistent host now outlives request changes;
    // the reconciliation LaunchedEffect inside PlayerHostScreen routes
    // them (changeEpisode / changeAnime / no-op) instead.
    // <-- AM (CROSS_ANIME_IN_PLACE_SWITCH)
    // AM (PLAYER_DIALOG_LAYER) -->
    // Everything inside the player opens its dialogs into layer 4, hosted
    // after this composable in MainActivity's Box, instead of the app's layer
    // 2 which is hosted before it - an app dialog raised from the player (the
    // categories dialog, the duplicate sheet) belongs ABOVE the player, not
    // under it. Null outside a host, where the platform-window fallback does
    // the same job. See AppDialogLayer.kt.
    CompositionLocalProvider(LocalAppDialogLayer provides LocalPlayerDialogLayer.current) {
        // <-- AM (PLAYER_DIALOG_LAYER)
        // AM (CONTENT_AGNOSTIC_SESSION) -->
        // AM (EXTERNAL_PLAYBACK) -->
        // One host for both kinds, taking the request itself. A separate
        // ExternalPlayerHostScreen would have had to duplicate everything below
        // this composable's reconciliation effect - service binding, PiP
        // availability, the dummy-pip window, the PlayerScreen render - none of
        // which cares what is playing. The request type is only consulted where
        // it genuinely matters: the one effect that decides what to load.
        PlayerHostScreen(
            request = currentRequest,
            // AM (CONTROL_BINDINGS)
            isLayoutEditor = layoutEditor,
            // AM (SCROLLER_CONTROLS_SURFACE)
            editorSurface = layoutEditorSurface,
            backPressPriorityKey = backPressPriorityKey,
        )
        // <-- AM (EXTERNAL_PLAYBACK)
        // <-- AM (CONTENT_AGNOSTIC_SESSION)
    }
}

// AM (DUMMY_PIP_REBUILD) -->
// All dummy-pip sizing constants moved into DummyPipWindow.kt with the
// rest of the implementation - including the AOSP-derived 0.6/0.3/1.0
// screen-width percentages (see DUMMY_PIP_REAL_AOSP_VALUES_FIX in git
// history for where those came from).
// <-- AM (DUMMY_PIP_REBUILD)

@Composable
fun PlayerHostScreen(
    // AM (EXTERNAL_PLAYBACK) -->
    // Was six loose library parameters. The request carries them, and carries
    // which kind of request it is - which the reconciliation effect below needs
    // and six longs could not express.
    request: PlaybackRequest?,
    // <-- AM (EXTERNAL_PLAYBACK)
    // AM (CONTROL_BINDINGS): null request plus this is the editor; null request
    // without it cannot happen, the overlay having already returned.
    isLayoutEditor: Boolean = false,
    // AM (SCROLLER_CONTROLS_SURFACE)
    editorSurface: ControlSurface = ControlSurface.Player,
    // AM (PLAYER_BACK_PRIORITY_FIX) -->
    // Forwarded to PlayerScreen unchanged - see PlayerOverlayHost.
    backPressPriorityKey: Any? = null,
    // <-- AM (PLAYER_BACK_PRIORITY_FIX)
) {
    val context = LocalContext.current
    val graph = remember { context.appGraph }
    val scope = rememberCoroutineScope()

    var viewModel by remember { mutableStateOf<PlayerViewModel?>(null) }

    // AM (CROSS_ANIME_IN_PLACE_SWITCH) -->
    // Runs once, at this persistent host's first composition (the host is no
    // longer keyed on the request - see PlayerOverlayHost). This effect now
    // owns ONLY session setup: adopt the live ViewModel if one exists
    // (regardless of which anime it plays - reconciling the CONTENT is the
    // LaunchedEffect further down, so a playlist switch no longer tears
    // anything down), or bind the service and create a fresh one. The fresh
    // branch deliberately does NOT call init() itself anymore: the initial
    // load goes through the same reconciliation effect as every later
    // request, so ALL episode/anime loads serialize through the ViewModel's
    // episodeChangeJob and a rapid A->B switch cancels cleanly instead of
    // racing a fire-and-forget init.
    // <-- AM (CROSS_ANIME_IN_PLACE_SWITCH)
    DisposableEffect(Unit) {
        val existingHolder = PlayerMediaHolder.current
        val existingViewModel = existingHolder?.takeIf { it.hasAdoptedPlayer }?.viewModel

        if (existingViewModel != null) {
            logcat(LogPriority.INFO) {
                "PLAYER_HOST_SCREEN reusing existing viewModel=${System.identityHashCode(existingViewModel)} " +
                    "for ${request?.sessionKey}"
            }
            existingHolder.hasExternalScreenConsumer = true
            // AM (DUMMY_PIP_REOPEN_STAYS_PIP_FIX) -->
            // Was: existingHolder.isDummyPipActive = false (DUMMY_PIP_STALE_
            // ON_REOPEN_FIX) - but that fired on EVERY re-adoption of a live
            // session, including plain app re-entry (activity recreated
            // while the dummy pip floated, e.g. after being backgrounded
            // paused): reopening the app snapped the video fullscreen
            // instead of leaving the pip up. The case that line actually
            // existed for - "this host's request supersedes what's playing"
            // - is now the reconciliation effect's job (it expands the pip
            // only when it genuinely switches content), so adoption itself
            // leaves the mode untouched and the pip survives a reopen.
            // <-- AM (DUMMY_PIP_REOPEN_STAYS_PIP_FIX)
            viewModel = existingViewModel
            // AM (PLAYER_OVERLAY_MIGRATION) -->
            // Unconditional now, unlike the old Screen-based version's own
            // guarded form - this composable is never disposed just for
            // entering dummy pip anymore (it stays mounted, visually
            // transformed instead), so onDispose here only ever fires for a
            // genuine end-of-session, exactly like the original pre-dummy-
            // pip behavior this is restoring.
            onDispose { existingHolder.hasExternalScreenConsumer = false }
            // <-- AM (PLAYER_OVERLAY_MIGRATION)
        } else {
            if (existingHolder != null) {
                logcat(LogPriority.INFO) {
                    "PLAYER_HOST_SCREEN tearing down stale holder=${System.identityHashCode(existingHolder)} " +
                        "before originating a fresh session"
                }
                existingHolder.release()
                context.stopService(PlayerBackgroundPlaybackService.newIntent(context))
            }

            val vm = graph.playerViewModelFactory.create(SavedStateHandle())
            logcat(LogPriority.INFO) {
                "PLAYER_HOST_SCREEN constructed fresh viewModel=${System.identityHashCode(vm)} " +
                    "${request?.sessionKey}"
            }

            val connection = object : android.content.ServiceConnection {
                override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) {
                    val binder = service as? PlayerBackgroundPlaybackService.LocalBinder ?: return
                    val holder = binder.getMediaHolder()
                    holder.hasExternalScreenConsumer = true
                    holder.isDummyPipActive = false
                    vm.bindToService(holder)

                    // AM (PLAYER_HOST_SCREEN_NOTIFICATION_FIX) -->
                    // onStopRequested clears the playback request instead of
                    // PlayerActivity's finish() or the old navigator.pop() -
                    // same intent (ending the whole session), adapted to
                    // this composable's own lifecycle.
                    binder.getService().start(
                        isPlaying = !vm.playbackData.value.paused,
                        mediaSessionToken = holder.mediaSession?.sessionToken,
                        onTogglePlayPause = {
                            if (vm.playbackData.value.paused) vm.unpause() else vm.pause()
                            binder.getService().updatePlaybackState(!vm.playbackData.value.paused)
                        },
                        onStopRequested = {
                            vm.pause()
                            context.stopService(PlayerBackgroundPlaybackService.newIntent(context))
                            PlayerMediaHolder.clearPlaybackRequest()
                        },
                    )
                    // <-- AM (PLAYER_HOST_SCREEN_NOTIFICATION_FIX)

                    // NOTE: no init() call here - the reconciliation effect
                    // below performs the initial load (via changeAnime ->
                    // init) once viewModel is set, so every load this host
                    // ever triggers is serialized through episodeChangeJob.

                    viewModel = vm
                }

                override fun onServiceDisconnected(name: android.content.ComponentName?) {
                    logcat(LogPriority.WARN) { "PLAYER_HOST_SCREEN onServiceDisconnected" }
                }
            }

            context.startService(PlayerBackgroundPlaybackService.newIntent(context))
            context.bindService(
                PlayerBackgroundPlaybackService.newIntent(context),
                connection,
                android.content.Context.BIND_AUTO_CREATE,
            )

            onDispose { context.unbindService(connection) }
        }
    }

    // AM (CROSS_ANIME_IN_PLACE_SWITCH) -->
    // THE single reconciliation point for every playback request against the
    // live session (this host persists across requests now, so requests must
    // be APPLIED, not re-composed): identical target = no-op; same anime,
    // different episode = changeEpisode(); different anime = changeAnime()'s
    // in-place switch (same player, same surface, same pip window). A first
    // request on a freshly created ViewModel (nothing loaded yet) also lands
    // here and performs the initial load. Any actual switch expands the
    // dummy pip first - opening an episode lands in fullscreen, same as the
    // same-anime tap behavior already had.
    //
    // lastReconciled seeds from what the session is ACTUALLY playing at
    // adoption time (not from the request): an adopted session that has
    // drifted from the request (e.g. the episode it started on vs the one
    // tapped now - the old PLAYER_HOST_SCREEN_EPISODE_SWITCH_FIX case) is
    // still corrected on this effect's first run, while a fresh ViewModel
    // seeds null so its initial load always fires exactly once.
    // AM (EXTERNAL_PLAYBACK) -->
    // lastReconciled is a SessionKey now, not a (animeId, episodeId) pair, and
    // is seeded from the ViewModel's own settledSessionKey - which answers for
    // an external session too, where currentAnime/currentEpisode are both
    // legitimately null and the old pair read as (null, null): indistinguishable
    // from a fresh ViewModel, so the effect would have reloaded the external
    // file on every recomposition.
    val reconcilingViewModel = viewModel
    var lastReconciled by remember(reconcilingViewModel) {
        mutableStateOf(reconcilingViewModel?.settledSessionKey)
    }
    LaunchedEffect(reconcilingViewModel, request) {
        val vm = reconcilingViewModel ?: return@LaunchedEffect
        // AM (CONTROL_BINDINGS): no request is the editor, which has nothing to load.
        val target = request ?: return@LaunchedEffect
        val last = lastReconciled
        if (last != null && last == target.sessionKey) return@LaunchedEffect

        // AM (LOAD_FAILURE_NOT_FATAL) -->
        // Records what the session ACTUALLY ended up on, not what was asked
        // for. A load that fails now rolls the session back to the entry it
        // was playing (see PlayerViewModel.restoreSession), so writing the
        // request here would leave this host convinced it is showing an entry
        // the ViewModel had already abandoned - and every later request would
        // reconcile against that wrong baseline.
        suspend fun recordSettledTarget() {
            vm.awaitEpisodeChange()
            lastReconciled = vm.settledSessionKey
        }
        // <-- AM (LOAD_FAILURE_NOT_FATAL)

        when (target) {
            is PlaybackRequest.External -> {
                // No same-anime/cross-anime distinction to make: an external
                // file has no entry to stay within, so every external request
                // that is not already settled is a full load. changeToExternal
                // runs on the same episodeChangeJob as every other load, so a
                // rapid A->B still cancels cleanly.
                PlayerMediaHolder.current?.isDummyPipActive = false
                vm.changeToExternal(
                    uri = target.uri,
                    title = target.title,
                    // AM (EXTERNAL_RESUME_POSITION)
                    positionMs = target.positionMs,
                    // AM (EXTERNAL_APP_LABEL)
                    appLabel = target.appLabel,
                )
                recordSettledTarget()
            }
            is PlaybackRequest.Library -> {
                val hostList = target.hosterList?.let { it.serialize() } ?: ""
                when {
                    // Fresh ViewModel, nothing loaded - initial load. Guarded by
                    // currentAnime so an adopted-VM race (state not yet read)
                    // can't double-load.
                    last == null -> {
                        if (vm.stateData.value.currentAnime == null) {
                            vm.changeAnime(
                                animeId = target.animeId,
                                episodeId = target.episodeId,
                                hostList = hostList,
                                hostIndex = target.hosterIndex,
                                vidIndex = target.videoIndex,
                                // AM (PLAYBACK_QUEUE)
                                continuesQueue = target.continuesQueue,
                            )
                            recordSettledTarget()
                        }
                    }
                    // Same entry, different episode. Was `animeId ->` on the
                    // pair's first component; the added Library check is what
                    // that comparison did implicitly when the only possible
                    // session was a library one - an external session must not
                    // fall into the same-anime branch on a null animeId.
                    last is SessionKey.Library && last.animeId == target.animeId -> {
                        PlayerMediaHolder.current?.isDummyPipActive = false
                        vm.changeEpisode(target.episodeId)
                        recordSettledTarget()
                    }
                    else -> {
                        PlayerMediaHolder.current?.isDummyPipActive = false
                        vm.changeAnime(
                            animeId = target.animeId,
                            episodeId = target.episodeId,
                            hostList = hostList,
                            hostIndex = target.hosterIndex,
                            vidIndex = target.videoIndex,
                            // AM (PLAYBACK_QUEUE)
                            continuesQueue = target.continuesQueue,
                        )
                        recordSettledTarget()
                    }
                }
            }
        }
    }
    // <-- AM (EXTERNAL_PLAYBACK)
    // <-- AM (CROSS_ANIME_IN_PLACE_SWITCH)

    val currentViewModel = viewModel
    if (currentViewModel == null) {
        LoadingScreen()
        return
    }

    // AM (PIP_AVAILABILITY_MISSING_FIX) -->
    // Same device/preference capability check PlayerActivity does, run once
    // per viewModel identity.
    LaunchedEffect(currentViewModel) {
        currentViewModel.updateHasPip(
            context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
                graph.playerPreferences.enablePip.get(),
        )
    }
    // <-- AM (PIP_AVAILABILITY_MISSING_FIX)

    // AM (SELF_PIP_AUTO_ENTER_FIX) -->
    // Keeps MainActivity.updateAutoEnterPipParams() fresh whenever pause
    // state changes.
    DisposableEffect(currentViewModel) {
        val mainActivity = context as? MainActivity
        val job = scope.launch {
            currentViewModel.playbackData.collect {
                mainActivity?.updateAutoEnterPipParams()
            }
        }
        onDispose { job.cancel() }
    }
    // <-- AM (SELF_PIP_AUTO_ENTER_FIX)

    val holder = PlayerMediaHolder.current
    val isDummyPipActive by (holder?.isDummyPipActiveFlow ?: remember { MutableStateFlow(false) })
        .collectAsStateWithLifecycle()

    // AM (DUMMY_PIP_CONTROLS_LEAK_FIX) -->
    // PlayerScreen is never disposed for the fullscreen<->dummy-pip
    // transition (that's the whole point of the overlay architecture), so
    // its own controls-visibility state carries straight through unchanged -
    // confirmed on-device, PlayerScreen's own controls (seek bar, big center
    // play/pause, etc.) stayed visible, tiny, underneath the dummy-pip's own
    // controls, both on first entry and again afterward (several
    // PlayerViewModel functions call showControls() as a side effect
    // unrelated to any tap). This actively fights back: any time controls
    // turn on while dummy pip is active, hide them again immediately.
    //
    // Only controlsShown is managed here - system bar visibility is derived
    // (SYSTEM_BARS_DERIVED_FROM_CONTROLS): bars follow the dummy-pip flag
    // itself while pip is up, and follow controlsShown again the instant it
    // clears, so neither the old "bars stuck on after expand" nor the
    // "controls without bars" desync can occur anymore.
    // AM (REAL_PIP_CONTROLS_LEAK_FIX) -->
    // Real PiP is included in the same guard. The side-effect showControls() calls
    // this exists to fight back against happen in there too - which is why the play,
    // next and previous buttons turned up in the PiP window after everything else had
    // hidden, and then sat there until the auto-hide timeout.
    //
    // Keeping the ViewModel state honest is only half of it; PlayerScreen also stops
    // composing the controls in either state, because hiding by state plays a fade.
    val inRealPip = LocalInRealPip.current
    LaunchedEffect(isDummyPipActive, inRealPip, currentViewModel) {
        if (isDummyPipActive || inRealPip) {
            // <-- AM (REAL_PIP_CONTROLS_LEAK_FIX)
            currentViewModel.uiData.collect { uiData ->
                if (uiData.controlsShown) {
                    currentViewModel.hideControls()
                }
            }
        }
    }
    // <-- AM (DUMMY_PIP_CONTROLS_LEAK_FIX)

    // AM (DUMMY_PIP_SYSTEM_VOLUME_UI) -->
    // Was DUMMY_PIP_EXTERNAL_VOLUME_BAR: a collector suppressing the
    // in-player volume slider and ticking a custom pill DummyPipContainer
    // rendered above the window. Replaced by the OS's own volume panel -
    // MainActivity.onKeyDown routes volume keys to
    // AudioManager.adjustStreamVolume(FLAG_SHOW_UI) while dummy pip is
    // active, so nothing here (or in the window) renders volume UI at all.
    // <-- AM (DUMMY_PIP_SYSTEM_VOLUME_UI)

    // AM (DUMMY_PIP_REBUILD) -->
    // The entire floating-window implementation (gestures, animations,
    // controls, stash tab) now lives in DummyPipWindow.kt - see that file's
    // header for the full design. This screen only feeds it session state
    // and translates its callbacks into holder/viewModel mutations.
    val videoState by currentViewModel.stateData.collectAsStateWithLifecycle()
    val playbackData by currentViewModel.playbackData.collectAsStateWithLifecycle()
    val dummyPipController = rememberDummyPipController()

    // AM (QUEUE_SOURCE_STEP) -->
    // A key rather than a check inside the callbacks: whether the double tap
    // is wired at all decides whether it steals the window's size-toggle
    // gesture, so a queue of one source has to leave that gesture alone
    // rather than consume it and do nothing.
    val hasMultipleQueuedSources = remember(videoState.playlistBlockByEpisodeId) {
        videoState.playlistBlockByEpisodeId.values.distinct().size > 1
    }
    // <-- AM (QUEUE_SOURCE_STEP)

    val dummyPipActions = remember(currentViewModel, hasMultipleQueuedSources) {
        DummyPipActions(
            onTogglePlayPause = {
                if (currentViewModel.playbackData.value.paused) {
                    currentViewModel.unpause()
                } else {
                    currentViewModel.pause()
                }
            },
            onSkipPrevious = { currentViewModel.nextEpisode(next = false) },
            onSkipNext = { currentViewModel.nextEpisode(next = true) },
            // AM (QUEUE_SOURCE_STEP) -->
            onSkipPreviousSource = {
                currentViewModel.nextSource(next = false)
            }.takeIf { hasMultipleQueuedSources },
            onSkipNextSource = {
                currentViewModel.nextSource(next = true)
            }.takeIf { hasMultipleQueuedSources },
            // <-- AM (QUEUE_SOURCE_STEP)
            // Called by DummyPipContainer only AFTER its exit morph has
            // visually completed - flipping this any earlier would swap the
            // video Box back to fillMaxSize mid-animation.
            onExpand = { holder?.isDummyPipActive = false },
            // Same semantics as the old dismissAndPause(): pause and hide,
            // but keep the session (holder, service, notification) alive.
            onDismiss = {
                currentViewModel.pause()
                holder?.isDummyPipActive = false
                holder?.hasExternalScreenConsumer = false
                PlayerMediaHolder.clearPlaybackRequest()
            },
            // Same semantics as the old enterBackgroundPlay(): the
            // notification is already always-on while playing, so "background
            // play" is just clearing the UI without pausing or tearing down.
            onEnterBackground = {
                holder?.isDummyPipActive = false
                holder?.hasExternalScreenConsumer = false
                PlayerMediaHolder.clearPlaybackRequest()
            },
            // AM (DUMMY_PIP_REPORTS_WINDOW_RECT) -->
            // Straight onto the holder, which is the only thing MainActivity can
            // see - the window itself never touches the holder, same as every other
            // action here.
            onWindowRectChanged = { rect -> holder?.dummyPipWindowRect = rect },
            // <-- AM (DUMMY_PIP_REPORTS_WINDOW_RECT)
        )
    }

    // AM (DUMMY_PIP_REAL_VIDEO_RECT) -->
    val videoOutputRect by currentViewModel.videoOutputRect.collectAsStateWithLifecycle()
    val videoDisplayAspect by currentViewModel.aspectRatio.collectAsStateWithLifecycle()
    // <-- AM (DUMMY_PIP_REAL_VIDEO_RECT)

    DummyPipContainer(
        isPipRequested = isDummyPipActive,
        videoWidth = videoState.videoWidth,
        videoHeight = videoState.videoHeight,
        // AM (DUMMY_PIP_REAL_VIDEO_RECT) -->
        videoDisplayAspect = videoDisplayAspect?.toFloat(),
        videoOutputRect = videoOutputRect,
        // <-- AM (DUMMY_PIP_REAL_VIDEO_RECT)
        isPaused = playbackData.paused,
        actions = dummyPipActions,
        controller = dummyPipController,
    ) {
        PlayerScreen(
            viewModel = currentViewModel,
            // AM (CONTROL_BINDINGS)
            isLayoutEditor = isLayoutEditor,
            // AM (SCROLLER_CONTROLS_SURFACE)
            editorSurface = editorSurface,
            onBack = {
                // AM (CONTROL_BINDINGS): the editor is the flag, so leaving it clears
                // the flag; a real session still ends by clearing its request.
                if (isLayoutEditor) {
                    PlayerMediaHolder.closeLayoutEditor()
                } else {
                    PlayerMediaHolder.clearPlaybackRequest()
                }
            },
            backPressPriorityKey = backPressPriorityKey,
            // AM (CONTROL_BINDINGS) -->
            // Null is this parameter's existing way of saying the surface cannot get
            // out of the way (it is already null for PlayerActivity and the spike
            // screens), so the editor says it the same way rather than guarding each
            // of the call sites that reads it. There is no video to shrink into a
            // window, and the controls being laid out are the point of the screen.
            onEnterDummyPip = if (isLayoutEditor) {
                null
            } else {
                {
                if (holder?.isDummyPipActive == true) {
                    // Effectively unreachable: PlayerScreen's BackHandler
                    // is now DISABLED while the dummy pip is up (see
                    // DUMMY_PIP_BACK_PASSTHROUGH_FIX in PlayerScreen.kt), so
                    // system back presses fall through to the app pages
                    // underneath the pip instead of coming here. Kept as a
                    // harmless fallback for any non-BackHandler caller.
                    dummyPipController.requestExpand()
                } else {
                    // AM (DUMMY_PIP_ENTRY_CLOSES_MENUS) -->
                    // Any open sheet/panel/dialog belongs to the
                    // fullscreen player - entering pip with one up left
                    // it floating fullscreen under/behind the pip window
                    // with the pip's own gestures swallowing the touches
                    // meant to dismiss it. Real PiP entry does the same
                    // (see PlayerActivity.onPictureInPictureModeChanged's
                    // setSheet(Sheets.None)).
                    // <-- AM (DUMMY_PIP_ENTRY_CLOSES_MENUS)
                    currentViewModel.setSheet(Sheets.None)
                    currentViewModel.setPanel(Panels.None)
                    currentViewModel.setDialog(Dialogs.None)
                    // Hide PlayerScreen's own controls BEFORE flipping
                    // the flag, not after: the DUMMY_PIP_CONTROLS_LEAK_FIX
                    // collector only reacts once the flag is already true,
                    // so for a frame the player's full-size controls rode
                    // along inside the shrinking window - the visible
                    // entry flash. Must come AFTER the closers above -
                    // each of them calls showControls() as a side effect.
                    currentViewModel.hideControls()
                    holder?.isDummyPipActive = true
                    // AM (DUMMY_PIP_STALE_AUTO_ENTER_FIX) -->
                    // Without this, the OS keeps whatever auto-enter
                    // registration was last pushed before this exact
                    // moment until the next pause state change happens
                    // to trigger a fresh one - which may never come
                    // before the user actually leaves the app.
                    (context as? MainActivity)?.updateAutoEnterPipParams()
                    // <-- AM (DUMMY_PIP_STALE_AUTO_ENTER_FIX)
                    }
                }
            },
        )
    }
    // <-- AM (DUMMY_PIP_REBUILD)
}
