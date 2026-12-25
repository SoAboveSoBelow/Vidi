package eu.kanade.tachiyomi.ui.player

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.core.graphics.toColorInt
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import animiru.domain.player.model.AudioChannels
import animiru.domain.player.model.ControlBinding
import animiru.domain.player.model.ControlSurface
import animiru.domain.player.model.DebandSettings
import animiru.domain.player.model.Debanding
import animiru.domain.player.model.Decoder.Companion.getDecoderFromValue
import animiru.domain.player.model.SubtitleJustification
import animiru.domain.player.model.SubtitlesBorderStyle
import animiru.domain.player.model.VideoFilters
// AM (MANUAL_QUALITY_PINS)
import animiru.domain.player.model.VideoQuality
import animiru.domain.player.service.SubtitleAssOverride
import cafe.adriel.voyager.core.annotation.InternalVoyagerApi
import eu.kanade.presentation.theme.playerRippleConfiguration
import eu.kanade.tachiyomi.ui.main.OpenEntryRequests
import eu.kanade.tachiyomi.ui.player.PlayerViewModel.PlayerEvent
import eu.kanade.tachiyomi.ui.player.cast.CastDialog
import eu.kanade.tachiyomi.ui.player.cast.CastScreen
import eu.kanade.tachiyomi.ui.player.cast.CastSheet
import eu.kanade.tachiyomi.ui.player.cast.components.CAST_PLAYBACK_MAX
import eu.kanade.tachiyomi.ui.player.cast.components.CAST_PLAYBACK_MIN
import eu.kanade.tachiyomi.ui.player.cast.components.CastDialogs
import eu.kanade.tachiyomi.ui.player.cast.components.CastSheets
import tachiyomi.cast.CastManagerEvent
// AM (MANUAL_QUALITY_PINS)
import eu.kanade.tachiyomi.ui.player.components.AdaptiveChoice
import eu.kanade.tachiyomi.ui.player.components.BrightnessOverlay
import eu.kanade.tachiyomi.ui.player.components.MpvSurface
import eu.kanade.tachiyomi.ui.player.components.OrientationOverlay
import eu.kanade.tachiyomi.ui.player.components.SystemAwakeOverlay
import eu.kanade.tachiyomi.ui.player.components.SystemBarOverlay
import eu.kanade.tachiyomi.ui.player.components.pinnedSurfaceGeometry
import eu.kanade.tachiyomi.ui.player.controls.DoubleTapToSeekOvals
import eu.kanade.tachiyomi.ui.player.controls.GestureHandler
import eu.kanade.tachiyomi.ui.player.controls.LocalPlayerButtonsClickEvent
import eu.kanade.tachiyomi.ui.player.controls.PlayerControls
import eu.kanade.tachiyomi.ui.player.controls.components.sheets.MoreSheetSettings
import eu.kanade.tachiyomi.ui.player.controls.PlayerDialogs
// AM (CUSTOM_EPISODE_ORDER) -->
import eu.kanade.tachiyomi.ui.player.controls.components.dialogs.SeasonAdvanceDialog
// <-- AM (CUSTOM_EPISODE_ORDER)
import eu.kanade.tachiyomi.ui.player.controls.PlayerPanels
import eu.kanade.tachiyomi.ui.player.controls.PlayerSheets
import eu.kanade.tachiyomi.ui.player.controls.components.panels.SubColorType
import eu.kanade.tachiyomi.ui.player.controls.components.panels.resetColors
import eu.kanade.tachiyomi.ui.player.controls.components.panels.resetTypography
import eu.kanade.tachiyomi.ui.player.controls.components.panels.toColorHexString
import eu.kanade.tachiyomi.ui.player.controls.components.sheets.toFixed
import eu.kanade.tachiyomi.ui.player.mpv.MpvVideoTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import eu.kanade.tachiyomi.ui.player.controls.components.ControlSlotMove
import eu.kanade.tachiyomi.ui.player.controls.editor.SlotEdit
import eu.kanade.tachiyomi.ui.player.controls.editor.SlotEditDialog
import eu.kanade.tachiyomi.ui.player.controls.editor.SlotEditSaver
import mihon.app.di.appGraph
import tachiyomi.core.common.preference.deleteAndGet
import tachiyomi.core.common.preference.minusAssign
import tachiyomi.core.common.preference.plusAssign
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.source.local.isLocal
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

@OptIn(InternalVoyagerApi::class)
@Composable
fun PlayerScreen(
    viewModel: PlayerViewModel,
    onBack: () -> Unit,
    // AM (DUMMY_PIP) -->
    // Optional, per-consumer callback - same pattern as onBack above,
    // which is likewise handled differently by each screen/Activity that
    // hosts this composable. Null (the default) preserves this function's
    // existing behavior exactly: PlayerActivity and the debug spike screens
    // don't pass one, so handleBackPress()'s pipOnExit branch below still
    // falls through to emitting Event.EnterPipFromBack for them, unchanged.
    // PlayerHostScreen is the only current caller that passes a real one -
    // see its own call site for what entering the dummy pip actually does.
    onEnterDummyPip: (() -> Unit)? = null,
    // <-- AM (DUMMY_PIP)
    // AM (PLAYER_BACK_PRIORITY_FIX) -->
    // See the BackHandler below. Null (the default) means "no re-keying" -
    // PlayerActivity and the spikes don't share their dispatcher with a
    // Navigator, so registration order never shifts under them.
    backPressPriorityKey: Any? = null,
    // <-- AM (PLAYER_BACK_PRIORITY_FIX)
    // AM (CONTROL_BINDINGS) -->
    /**
     * True when this player was opened to lay its controls out rather than to watch
     * something. Nothing about the screen changes except that a control reports the
     * slot it occupies instead of running what it is bound to - everything else, the
     * gesture layer included, is the session's as usual.
     */
    isLayoutEditor: Boolean = false,
    // AM (SCROLLER_CONTROLS_SURFACE): which surface's rows the editor is for,
    // and the rows this screen previews while editing them.
    editorSurface: ControlSurface = ControlSurface.Player,
    // <-- AM (CONTROL_BINDINGS)
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    // AM (CONTROL_BINDINGS) -->
    // Which slot the editor has open, and the dialog that edits it. Both are inert
    // unless this player was opened as the layout editor.
    var editingSlot by rememberSaveable(stateSaver = SlotEditSaver) { mutableStateOf(null as SlotEdit?) }
    // The slot a hold picked up, and with it the region whose empty positions are
    // being shown. Outlives the gesture on purpose - the positions it reveals are
    // there to be tapped - so it ends the way the app's other selection modes do:
    // by acting on the thing that started it, or by pressing back.
    var arranging by rememberSaveable(stateSaver = SlotEditSaver) { mutableStateOf(null as SlotEdit?) }
    val controlBindings = remember { context.appGraph.controlBindingPreferences }
    // <-- AM (CONTROL_BINDINGS)
    val appGraph = remember { context.appGraph }
    val interactionSource = remember { MutableInteractionSource() }
    val uiPreferences = remember { appGraph.uiPreferences }
    val playerPreferences = remember { appGraph.playerPreferences }
    // AM (PLAYLIST_SWIPE_ACTIONS): the playlist obeys the same swipe settings
    // the entry's episode list does.
    val libraryPreferences = remember { appGraph.libraryPreferences }
    // AM (ASPECT_OVERRIDE_PICKER) -->
    val aspectState by playerPreferences.aspectState.collectAsState()
    val aspectOverride by playerPreferences.aspectOverride.collectAsState()
    // <-- AM (ASPECT_OVERRIDE_PICKER)
    val audioPreferences = remember { appGraph.audioPreferences }
    val subtitlePreferences = remember { appGraph.subtitlePreferences }
    val decoderPreferences = remember { appGraph.decoderPreferences }
    val advancedPreferences = remember { appGraph.advancedPlayerPreferences }

    val stateData by viewModel.stateData.collectAsStateWithLifecycle()
    val uiData by viewModel.uiData.collectAsStateWithLifecycle()
    val playbackData by viewModel.playbackData.collectAsStateWithLifecycle()
    val castState by viewModel.castManager.castState.collectAsStateWithLifecycle()

    // AM (FIXED_SURFACE_SIZE) -->
    // mpv's rotation-corrected display aspect - the shape the video is actually
    // drawn at, which is the shape the fixed-size surface is pinned to. Null until
    // mpv reports one.
    val videoDisplayAspect by viewModel.aspectRatio.collectAsStateWithLifecycle()
    // <-- AM (FIXED_SURFACE_SIZE)

    // Common
    val showFailedHosters by playerPreferences.showFailedHosters.collectAsState()
    // AM (MANUAL_QUALITY_PINS) -->
    val videoQuality by playerPreferences.videoQuality.collectAsState()
    val adaptiveQualityPinned by viewModel.adaptiveQualityPinned.collectAsState()
    val adaptiveQuality = if (videoQuality == VideoQuality.ADAPTIVE) {
        AdaptiveChoice(selected = !adaptiveQualityPinned, onClick = viewModel::onAdaptiveQualityClicked)
    } else {
        null
    }
    // <-- AM (MANUAL_QUALITY_PINS)
    val emptyHosters by playerPreferences.showEmptyHosters.collectAsState()
    val speedPresets by playerPreferences.speedPresets.collectAsState()
    // AM (SYSTEM_BARS_DERIVED_FROM_CONTROLS) -->
    // Bar visibility is derived, never independently stored: bars show
    // iff (controls shown && this preference) or the dummy pip is up.
    // See PlayerViewModel's comment of the same tag.
    // <-- AM (SYSTEM_BARS_DERIVED_FROM_CONTROLS)
    val showStatusBarWithControls by playerPreferences.showSystemStatusBar.collectAsState()
    // AM (PLAYLIST_SWIPE_ACTIONS) -->
    // Crossed, exactly as AnimeViewModel crosses them: the two preference KEYS
    // are swapped relative to their property names (swipeToStartAction is
    // stored under pref_episode_swipe_end_action), so reading them straight
    // through puts each action on the opposite side from the entry list.
    val swipeStartAction by libraryPreferences.swipeToEndAction.collectAsState()
    val swipeEndAction by libraryPreferences.swipeToStartAction.collectAsState()
    // <-- AM (PLAYLIST_SWIPE_ACTIONS)
    val relativeTime by uiPreferences.relativeTime.collectAsState()
    val dateFormat by uiPreferences.dateFormat.collectAsState()

    // AM (SERVICE_OWNED_PLAYER) -->
    // Reading (not just collecting) playerReady here forces this scope to
    // recompose once bindToService resolves - including the (rare) case where
    // it swapped viewModel.mpv out from under an orphaned player. key(viewModel.mpv)
    // below then re-reads mpv fresh on that recomposition, and AndroidView tears
    // down/rebuilds against whatever changed (AndroidView's factory only runs once
    // per composable identity - it doesn't react to a later parameter change on
    // its own). Just calling collectAsStateWithLifecycle() without reading .value
    // wouldn't establish this dependency - Compose only recomposes readers of a
    // State's value, not callers of the function that produced it.
    val playerReady by viewModel.playerReady.collectAsStateWithLifecycle()
    // <-- AM (SERVICE_OWNED_PLAYER)

    var hasNavigatedBack by remember { mutableStateOf(false) }

    // AM (DUMMY_PIP_BACK_PASSTHROUGH_FIX) -->
    // While the dummy pip is floating, the player must NOT intercept back.
    // The fullscreen player is an overlay mode of the persistent host, not
    // a page on the app's backstack - so with the pip up, a back press
    // belongs to whatever app page is visible UNDERNEATH it. Disabling the
    // handler lets the press fall through to the Navigator below (and the
    // pip simply stays up, like real PiP) instead of bouncing between
    // pip<->fullscreen or dismissing the session.
    val dummyPipActive by (
        PlayerMediaHolder.current?.isDummyPipActiveFlow
            ?: remember { MutableStateFlow(false) }
        )
        .collectAsStateWithLifecycle()
    // <-- AM (DUMMY_PIP_BACK_PASSTHROUGH_FIX)

    // AM (PINCH_ZOOM) -->
    // The dummy pip never reaches onPictureInPictureModeChanged, so it needs the
    // same reset the real one gets: its entry/exit morph scales off the drawn video
    // rect, and a zoomed rect is not the one it measured.
    LaunchedEffect(dummyPipActive) {
        if (dummyPipActive) viewModel.resetVideoZoom()
    }
    // <-- AM (PINCH_ZOOM)

    // AM (BACK_HANDLER_STALE_GUARD_FIX) -->
    // hasNavigatedBack exists to prevent a rapid double-tap of back from firing
    // this handler's body twice in quick succession (redundant EnterPip/onBack()
    // calls mid-transition) - a real, worth-keeping protection. But it never
    // reset back to false on its own, which was invisible for as long as this
    // Composable was destroyed and rebuilt on every PIP-hide/reopen cycle (a
    // fresh remember{} each time). Now that the Activity (and this Composable)
    // can genuinely survive many such cycles in a row (see
    // PIP_BACKGROUND_PLAY_MODE_FIX), the first back-press-to-enter-PIP of a long
    // session permanently set this true - every later back press, including a
    // genuine "leave the player" one, silently did nothing from then on.
    // Resetting it after a short debounce window preserves the original
    // rapid-double-tap protection while not permanently blocking every
    // subsequent, genuinely separate back press for the rest of the session.
    LaunchedEffect(hasNavigatedBack) {
        if (hasNavigatedBack) {
            delay(500)
            hasNavigatedBack = false
        }
    }
    // <-- AM (BACK_HANDLER_STALE_GUARD_FIX)

    // AM (BACK_TRIGGERS_UNIFIED_FIX) -->
    // Was inlined directly in BackHandler below, only reachable from the system
    // back gesture/button - the in-player back button (TopLeftPlayerControls, via
    // PlayerControls' own onBack param) called the raw onBack() parameter
    // directly instead, skipping both hasNavigatedBack's debounce and the
    // PIP-preference check below entirely. That meant the in-player button never
    // entered PIP on back, regardless of the pip-on-exit setting, while the
    // system back button did - two different triggers for what's supposed to be
    // one action. Extracted so both call this same function and are guaranteed
    // to behave identically; see the PlayerControls call site below for the
    // other half of this.
    val handleBackPress: () -> Unit = {
        // <-- AM (BACK_TRIGGERS_UNIFIED_FIX)
        if (!hasNavigatedBack) {
            hasNavigatedBack = true
            // AM (BACK_PRESERVE_PAUSED_FIX) -->
            // Previously required !playbackData.paused, so backing out of a paused
            // video always skipped PIP entry and fell to onBack()'s genuine finish()
            // path - a full teardown, not the session-preserving background path.
            // Confirmed by the user: this made a paused video's session get fully
            // discarded on back, so reopening the same video reloaded it from
            // scratch instead of resuming. Dropping the paused check lets a paused
            // video enter PIP (and take the same preserve-session path) on back too,
            // same as an unpaused one.
            // AM (CONTROL_BINDINGS) -->
            // Back out of the editor leaves the EDITOR, it does not background the
            // player: the mode ends and whatever was playing underneath is simply
            // the player again, from which the next back does the usual pip-on-exit
            // thing. Entering pip here instead put the editor straight back on screen
            // when it expanded, and onBack() - the only thing that ends the mode -
            // was never reached.
            // <-- AM (CONTROL_BINDINGS)
            if (!isLayoutEditor &&
                !stateData.isCasting && stateData.isPipAvailable &&
                // <-- AM (BACK_PRESERVE_PAUSED_FIX)
                playerPreferences.pipOnExit.get() &&
                uiData.sheetShown == Sheets.None &&
                uiData.panelShown == Panels.None &&
                uiData.dialogShown == Dialogs.None
            ) {
                // AM (DUMMY_PIP) -->
                // See onEnterDummyPip's own doc comment above - this is the
                // one branch that actually changes behavior for callers that
                // pass it. Everything else about this eligibility check
                // (pipOnExit, casting/sheet/panel/dialog guards) is unchanged
                // and still applies identically to both outcomes.
                val enterDummyPip = onEnterDummyPip
                if (enterDummyPip != null) {
                    enterDummyPip()
                } else {
                    viewModel.handlePlayerEvent(PlayerEvent.EnterPipFromBack)
                }
                // <-- AM (DUMMY_PIP)
            } else {
                // AM (CONTROL_BINDINGS): leaving the editor must not disconnect a
                // cast the session it was opened over is still using.
                if (!isLayoutEditor) viewModel.castManager.disconnect()
                onBack()
            }
        }
    }

    // Disabled while the dummy pip is up - see
    // DUMMY_PIP_BACK_PASSTHROUGH_FIX above.
    // AM (PLAYER_BACK_PRIORITY_FIX) -->
    // Keyed on the Navigator's current top screen (MainActivity passes
    // navigator.lastItem.key). OnBackPressedDispatcher runs the MOST
    // RECENTLY ADDED enabled callback, and every background navigation
    // re-registers the Navigator's own back handling after this one - so
    // while any screen below the player could still pop, system back went
    // to the BACKGROUND page instead of the fullscreen player (only at the
    // library root, where the Navigator disables its handler, did this one
    // ever fire - the in-player back button calls handleBackPress()
    // directly, which is why it always worked). Re-running BackHandler's
    // DisposableEffect on every stack change re-adds this callback last,
    // so a visible fullscreen player owns system back again.
    key(backPressPriorityKey) {
        // AM (CONTROL_BINDINGS): back leaves arrange mode before it leaves the
        // player, which is how the app's other selection modes behave.
        BackHandler(enabled = arranging != null) {
            arranging = null
        }

        BackHandler(enabled = !dummyPipActive && arranging == null) {
            handleBackPress()
        }
    }
    // <-- AM (PLAYER_BACK_PRIORITY_FIX)

    // AM (DUMMY_PIP_BACKGROUND_CORNERS_FIX) -->
    // Inside the dummy pip this root black background is the box-sized
    // black square that peeked out behind the video's rounded corners
    // mid-resize: the pip's Compose layer clip (which used to round it)
    // comes OFF while pinching/tilted, and the TextureView's outline
    // clip only covers the video view itself. Draw the background as a
    // ROUNDED rect with the live pip corner radius instead - drawn, not
    // clipped, so it scales/rotates with the pip layer exactly like the
    // video. The radius is read at DRAW time (drawBehind): it changes
    // per frame during a pinch, and a composition read would recompose
    // this whole screen every frame. Radius 0 (fullscreen / morph, where
    // the layer clip does the rounding) = the plain square fill exactly
    // as before.
    // <-- AM (DUMMY_PIP_BACKGROUND_CORNERS_FIX)
    val pipCornerRadiusPx = LocalDummyPipCornerRadiusPx.current
    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val r = pipCornerRadiusPx?.floatValue ?: 0f
                if (r > 0f) {
                    drawRoundRect(Color.Black, cornerRadius = CornerRadius(r))
                } else {
                    drawRect(Color.Black)
                }
            },
    ) {
        OrientationOverlay(
            orientation = playbackData.currentOrientation,
        )

        if (stateData.isCasting) {
            val castUiData by viewModel.castUiData.collectAsStateWithLifecycle()
            CastScreen(
                stateData = stateData,
                castState = castState,
                castUiData = castUiData,
                onBack = {
                    if (!hasNavigatedBack) {
                        hasNavigatedBack = true
                        viewModel.castManager.disconnect()
                        onBack()
                    }
                },
                onStopCasting = viewModel::stopCasting,
                onSkipIntroClicked = viewModel::castOnSkipIntro,
                onClickChapter = { viewModel.setCastSheet(CastSheet.Chapter) },
                onClickDuration = { viewModel.toggleDurationTimer() },
                onSeekBarStart = viewModel::castStartSeek,
                onSeekBarEnd = viewModel::castEndSeek,
                onClickPlaylist = {
                    viewModel.setCastSheet(CastSheet.Playlist)
                },
                onClickSpeed = {
                    viewModel.setCastSheet(CastSheet.PlaybackSpeed)
                },
                onClickSubs = {
                    viewModel.setCastSheet(CastSheet.Subtitle)
                },
                onClickAudio = {
                    viewModel.setCastSheet(CastSheet.Audio)
                },
                onClickQuality = {
                    viewModel.setCastSheet(CastSheet.Quality)
                },
                onClickCustomButton = viewModel::castOnSeekIntro,
                onLongClickCustomButton = { viewModel.setCastDialog(CastDialog.IntroLength) },
                // AM (UNIFIED_CAST_PLAY_PAUSE) -->
                // PlayPause is intercepted here and routed through the ViewModel's
                // pauseUnpause() instead of going straight to CastManager - that's
                // the same function the (background-safe) MediaSession callback
                // uses, so there's exactly one play/pause path regardless of
                // caller. Every other CastManagerEvent has no such duplicate and
                // still goes straight to CastManager as before.
                onCastManagerEvent = { event ->
                    if (event is CastManagerEvent.PlayPause) {
                        viewModel.pauseUnpause()
                    } else {
                        viewModel.castManager.handleCastManagerEvent(event)
                    }
                },
                // <-- AM (UNIFIED_CAST_PLAY_PAUSE)
            )

            CastSheets(
                sheetShown = castUiData.sheetShown,
                isLoadingHosters = uiData.isLoadingHosters,
                hosterState = stateData.hosterState,
                expandedState = uiData.hosterExpandedList,
                selectedVideoIndex = uiData.selectedHosterVideoIndex,
                onClickHoster = viewModel::onHosterClicked,
                onClickVideo = viewModel::onVideoClicked,
                displayHosters = Pair(showFailedHosters, emptyHosters),
                castUiData = castUiData,
                onSelectTrack = viewModel::selectTrack,
                onClickChapter = {
                    viewModel.castSeekTo(it.start.toLong())
                    viewModel.dismissSheet()
                },
                speed = castState.speed.toFloat(),
                speedPresets = speedPresets.map {
                    it.toFloat()
                }.filter { it in CAST_PLAYBACK_MIN..CAST_PLAYBACK_MAX }.sorted(),
                onSpeedChange = {
                    viewModel.castManager.setSpeed(it.toDouble())
                },
                onAddSpeedPreset = { playerPreferences.speedPresets += it.toFixed(2).toString() },
                onRemoveSpeedPreset = { playerPreferences.speedPresets -= it.toFixed(2).toString() },
                onResetSpeedPresets = playerPreferences.speedPresets::delete,
                onMakeDefaultSpeed = { playerPreferences.playerSpeed.set(it.toFixed(2)) },
                onResetDefaultSpeed = {
                    viewModel.castManager.setSpeed(
                        playerPreferences.playerSpeed.deleteAndGet().toFixed(2).toDouble(),
                    )
                },
                episodeDisplayModeOf = stateData::displayModeOf,
                // AM (QUEUE_STAYS_OPEN)
                hiddenNameOf = { episode -> stateData.hiddenName.takeIf { stateData.isHidden(episode) } },
                currentEpisodeIndex = stateData.currentPlaylistIndex,
                episodeList = stateData.currentPlaylist,
                dateRelativeTime = relativeTime,
                dateFormat = dateFormat,
                onBookmarkClicked = viewModel::bookmarkEpisode,
                onFillermarkClicked = viewModel::fillermarkEpisode,
                onEpisodeClicked = {
                    viewModel.setCastSheet(CastSheet.None)
                    viewModel.changeEpisode(it)
                },
                onDismissRequest = { viewModel.setCastSheet(CastSheet.None) },
                dismissSheet = uiData.dismissSheet,
            )

            CastDialogs(
                dialogShown = castUiData.dialogShown,
                castUiData = castUiData,
                onSkipIntroLengthChange = viewModel::castSetSkipIntroLength,
                onDismissRequest = { viewModel.setCastDialog(CastDialog.None) },
            )
        } else {
            val mpvVolume by viewModel.propFlow<Int>("volume").collectAsStateWithLifecycle()
            // AM (A_PAIRS_BUFFER_IS_BOTH_HALVES): the entry's buffer rather than
            // this instance's, which for a pair is the video half alone - see
            // PlayerViewModel.bufferedPositionSeconds.
            val readAhead by viewModel.bufferedPositionSeconds.collectAsStateWithLifecycle()
            val remaining by viewModel.propFlow<Int>("playtime-remaining").collectAsStateWithLifecycle()
            val playbackSpeed by viewModel.propFlow<Float>("speed").collectAsStateWithLifecycle()

            // AM (SERVICE_OWNED_PLAYER) -->
            // key(viewModel.mpv, playerReady): forces AndroidView to fully tear down and
            // rebuild (re-running MpvSurface's factory, which attaches a fresh SurfaceView)
            // whenever mpv's identity changes - the orphan-dedup swap in
            // PlayerViewModel.bindToService(), specifically. Without this, the surface
            // would stay permanently attached to whatever player was live at first
            // composition, even after the ViewModel switched to a different one.
            //
            // AM (REDUNDANT_SURFACE_REBUILD_FIX) -->
            // playerReady dropped from the key. SYNCHRONOUS_HOLDER_LOOKUP_FIX changed
            // when _player's identity is resolved: it's now decided synchronously at
            // ViewModel construction (reusing an already-adopted player when one exists,
            // rather than always starting with a throwaway later swapped out once
            // bindToService() resolved). viewModel.player is already the final, correct
            // object at the very first composition - playerReady flipping false->true
            // shortly after no longer corresponds to any actual identity change, so
            // keying on it too was forcing a completely redundant extra Surface teardown
            // and rebuild on every single reopen: a visible loading flash and a genuine,
            // audible mpv vo reconfiguration for a player that never actually changed.
            // viewModel.mpv alone remains the correct key for the rare remaining case an
            // identity change genuinely does happen (e.g. two ViewModels racing to
            // construct at the same instant, one losing PlayerMediaHolder.adopt()'s
            // first-wins race).
            // <-- AM (REDUNDANT_SURFACE_REBUILD_FIX)
            // AM (FIXED_SURFACE_SIZE) -->
            // The surface is laid out at ONE fixed pixel size for the whole session
            // and changes its visible size by transform instead.
            //
            // The blink: TextureView ties its buffer to its VIEW size - onSizeChanged
            // pushes the new size straight into the SurfaceTexture, and MpvSurface
            // then tells mpv about it (android-surface-size), so mpv reconfigures its
            // output. Between the reallocation and the next frame decoded at the new
            // size there is nothing to draw, and PlayerScreen's black backdrop shows
            // through. That is the media blinking on every resize - rotation included,
            // which is how it was confirmed, with no PiP involved at all.
            //
            // A SurfaceView would not do this: the system keeps presenting the last
            // buffer across a resize, and SurfaceHolder.setFixedSize decouples buffer
            // from view outright. That is what mpv-android and other players use. This
            // app moved to TextureView so the dummy pip could transform the video with
            // a Compose graphicsLayer - which bought one convenient animation and paid
            // for it with this.
            //
            // Keeping the view's size constant gets the same result without
            // re-opening that: no onSizeChanged, so no reallocation, so no gap, and
            // mpv is told the size exactly once.
            //
            // Sized from the window's LONG edge so one buffer covers both
            // orientations, then scaled down uniformly to fit whichever one is
            // current. Fullscreen is unchanged: a uniform fit of a video-shaped box
            // is the same rect mpv was drawing inside its letterboxed surface before,
            // and the black around it is the backdrop this Box already draws.
            //
            // remember() on aspect and long edge, not on the live size: that is the
            // whole point. The window resizing must NOT recompute it.
            val density = LocalDensity.current
            BoxWithConstraints(
                // AM (PINCH_ZOOM): clipToBounds so a zoomed surface is cropped at the
                // window edge instead of drawing over the controls around it.
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                val windowWidthPx = with(density) { maxWidth.toPx() }
                val windowHeightPx = with(density) { maxHeight.toPx() }
                // AM (FIXED_SURFACE_SIZE) -->
                // One branch, always. The first version switched between a
                // fillMaxSize surface and a fixed-size one once mpv reported an
                // aspect, which is a different composable position - so the
                // AndroidView was destroyed and rebuilt, and the rebuilt view adopted
                // the persistent texture through a path that never told mpv its size.
                //
                // A fallback aspect keeps it on one path from the first frame, so the
                // surface is created once and lives for the session. When the real
                // aspect arrives the pinned size changes, which resizes the view once
                // - a single reallocation, before there is anything on screen to
                // blink - and onSurfaceTextureSizeChanged pushes the new size as
                // normal.
                val aspect = videoDisplayAspect?.toFloat()?.takeIf { it > 0.001f }
                    ?: FALLBACK_VIDEO_ASPECT
                // Widest the video can ever need is the window's long edge; its
                // height follows from the aspect, so the buffer is the video's own
                // shape and mpv has no margin to letterbox into.
                //
                // Rounded to whole px before being used as a remember key: rotation
                // swaps width and height so the long edge is the same number, but a
                // sub-pixel difference would still re-key this and resize the
                // surface, which is the one thing it exists to avoid.
                //
                // AM (PINNED_SURFACE_SURVIVES_PIP) -->
                // The LARGEST long edge seen, not the current window's.
                //
                // Rotation keeps the long edge the same number, so keying on the
                // window's was enough for it - but entering real PiP genuinely
                // shrinks the window, which re-keyed this and reallocated the buffer
                // on every entry. That gap was previously masked: with no source-rect
                // hint the system scaled the whole outgoing window through the
                // transition, so there was always something on screen. Once the hint
                // is correct the system hands over promptly and the gap is visible.
                //
                // Taking the maximum makes it monotonic: a PiP window is smaller than
                // the one it came from, so it cannot move this, and the buffer
                // survives the entry untouched. The cost is rendering at the larger
                // resolution and letting the system scale down, which is what pinning
                // means and is the same work the fullscreen case already does.
                //
                // Not derived from the display's real metrics on purpose: those need
                // API-level branching and still disagree with the window in
                // multi-window. Growing on demand needs none of that, and
                // self-corrects if the app happens to start in a small window - at
                // the price of one reallocation at that moment.
                val windowLongEdgePx = maxOf(windowWidthPx, windowHeightPx).roundToInt()
                val largestLongEdgePx = remember { mutableIntStateOf(0) }
                LaunchedEffect(windowLongEdgePx) {
                    if (windowLongEdgePx > largestLongEdgePx.intValue) {
                        largestLongEdgePx.intValue = windowLongEdgePx
                    }
                }
                // maxOf so the very first composition is already correct rather than
                // waiting a frame for the effect above.
                val longEdgePx = maxOf(largestLongEdgePx.intValue, windowLongEdgePx)
                // <-- AM (PINNED_SURFACE_SURVIVES_PIP)
                // AM (ENTRY_SCROLLER): the same three numbers, worked out
                // where a feed's surface can read the rule too - see
                // PinnedVideoSurface. The zoom layer below is still this
                // screen's own.
                val surfaceGeometry = remember(aspect, longEdgePx, windowWidthPx, windowHeightPx) {
                    pinnedSurfaceGeometry(
                        aspect = aspect,
                        longEdgePx = longEdgePx,
                        containerWidthPx = windowWidthPx,
                        containerHeightPx = windowHeightPx,
                    )
                }
                val fixedWidthPx = surfaceGeometry.widthPx
                val fixedHeightPx = surfaceGeometry.heightPx
                val fitScale = surfaceGeometry.fitScale
                // AM (PINCH_ZOOM) -->
                // The zoom rides on this layer rather than mpv's video-zoom: the
                // surface is the video's own shape, so the bars are space around it
                // that only scaling the box itself can cover. See PlayerViewModel's
                // videoZoom for the full reasoning.
                // The transform is NOT collected into composition. The player reads
                // viewModel.layerZoom/layerPanX/layerPanY inside the graphicsLayer
                // lambda below, where Compose defers the read to the draw phase, so a
                // pinch frame invalidates the layer and recomposes nothing.
                //
                // How much of the window the fitted video covers: the view model
                // needs it for the pan limits and for the zoom-to-fill detent.
                LaunchedEffect(fixedWidthPx, fixedHeightPx, fitScale, windowWidthPx, windowHeightPx) {
                    viewModel.setVideoCoverage(
                        coverX = fixedWidthPx * fitScale / windowWidthPx,
                        coverY = fixedHeightPx * fitScale / windowHeightPx,
                    )
                }
                val settleToken by viewModel.settleToken.collectAsStateWithLifecycle()
                LaunchedEffect(settleToken) {
                    val target = viewModel.settleTarget ?: return@LaunchedEffect
                    val fromZoom = viewModel.layerZoom
                    val fromPanX = viewModel.layerPanX
                    val fromPanY = viewModel.layerPanY
                    animate(0f, 1f, animationSpec = tween(ZOOM_SETTLE_MS)) { t, _ ->
                        viewModel.setLayerTransform(
                            zoom = lerp(fromZoom, target.first, t),
                            panX = lerp(fromPanX, target.second, t),
                            panY = lerp(fromPanY, target.third, t),
                        )
                    }
                    viewModel.onZoomSettled()
                }
                // <-- AM (PINCH_ZOOM)
                Box(
                    modifier = Modifier
                        // requiredSize, NOT size: size is clamped by the parent's
                        // constraints, so asking for the long edge inside the short
                        // edge of the window silently gave back the window's width
                        // instead. The buffer then still tracked the window - no
                        // pinning at all - while fitScale went on dividing by the
                        // size that was asked for, shrinking the picture away from
                        // every edge. requiredSize is the one that ignores the
                        // incoming constraints, which is exactly what a surface
                        // deliberately larger than its container needs.
                        .requiredSize(
                            width = with(density) { fixedWidthPx.toDp() },
                            height = with(density) { fixedHeightPx.toDp() },
                        )
                        .graphicsLayer {
                            // AM (PINCH_ZOOM): read here, inside the layer block, so
                            // these are draw-phase reads rather than composition ones.
                            // Pan is in window-relative units and converts here, where
                            // the window's px size is known.
                            scaleX = fitScale * viewModel.layerZoom
                            scaleY = fitScale * viewModel.layerZoom
                            translationX = viewModel.layerPanX * windowWidthPx
                            translationY = viewModel.layerPanY * windowHeightPx
                        },
                ) {
                    val qualitySwitch by viewModel.qualitySwitch.collectAsStateWithLifecycle()
                    qualitySwitch?.let { pending ->
                        key(pending.player) {
                            MpvSurface(
                                // AM (A_PREPARED_FRAME_IS_FULL_SIZE) -->
                                // The same size as the live surface, not a 1.dp stub.
                                //
                                // A prepared instance decodes at full resolution
                                // but its VO renders to the surface it was given,
                                // so a 1.dp surface meant mpv configured output at
                                // 3x3 px - "Video display: 1920x1080 -> 3x1" in the
                                // logs - and wrote 3-pixel frames into the
                                // instance's persistent texture. The promote then
                                // handed that texture to the full-size surface,
                                // which stretched a 3-pixel image across the
                                // screen: the first moment of every switch arrived
                                // as a smear until a correctly sized frame
                                // replaced it.
                                //
                                // It stays invisible for the same reason it always
                                // was - it is composed BEFORE the live surface in
                                // this Box, so the live one draws over it
                                // completely - and the cost is one extra
                                // full-size VO for the length of a preparation,
                                // which is the thing a preparation is for.
                                modifier = Modifier.fillMaxSize(),
                                // <-- AM (A_PREPARED_FRAME_IS_FULL_SIZE)
                                // AM (AN_OFFSCREEN_INSTANCE_FORCES_NO_WINDOW): no
                                // dummy video for an instance nobody is watching.
                                forceWindow = false,
                                player = pending.player,
                                videoOutput = viewModel.videoOutput,
                                onSurfaceAttachedChanged = { attached ->
                                    pending.clipPlayback.onSurfaceAttachedChanged(attached)
                                    pending.surfaceAttached.value = attached
                                },
                            )
                        }
                    }
                    key(viewModel.mpv) {
                        MpvSurface(
                            modifier = Modifier.fillMaxSize(),
                            player = viewModel.player,
                            videoOutput = viewModel.videoOutput,
                            onSurfaceAttachedChanged = { attached ->
                                viewModel.isSurfaceAttached = attached
                            },
                        )
                    }
                }
            }
            // <-- AM (FIXED_SURFACE_SIZE)
            // <-- AM (SERVICE_OWNED_PLAYER)

            GestureHandler(
                modifier = Modifier.fillMaxSize(),
                viewModel = viewModel,
                interactionSource = interactionSource,
            )

            // AM (PINCH_ZOOM) -->
            // While a release would be pulled onto a detent, the edge of the screen
            // picks up a faint white border - the hint is "let go here and you land
            // on it", so it belongs on the frame rather than in the text readout.
            val pendingDetent by viewModel.pendingZoomDetent.collectAsStateWithLifecycle()
            val detentBorderAlpha by animateFloatAsState(
                targetValue = if (pendingDetent != null) ZOOM_DETENT_BORDER_ALPHA else 0f,
                animationSpec = tween(ZOOM_SETTLE_MS),
                label = "zoom_detent_border",
            )
            if (detentBorderAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .border(
                            width = ZOOM_DETENT_BORDER_WIDTH.dp,
                            color = Color.White.copy(alpha = detentBorderAlpha),
                        ),
                )
            }
            // <-- AM (PINCH_ZOOM)

            DoubleTapToSeekOvals(
                amount = playbackData.doubleTapSeekAmount,
                text = playbackData.seekText,
                interactionSource = interactionSource,
            )

            SystemAwakeOverlay(
                paused = playbackData.paused,
            )

            BrightnessOverlay(
                brightness = playbackData.currentBrightness,
            )

            SystemBarOverlay(
                showStatusBar = (uiData.controlsShown && showStatusBarWithControls) || dummyPipActive,
            )

            var resetControls by remember { mutableStateOf(true) }

            // AM (SYSTEM_BARS_DERIVED_FROM_CONTROLS) -->
            // This effect now ONLY auto-hides the controls; bar visibility
            // follows controlsShown through SystemBarOverlay's derived
            // input above, so there is no second timer and no stale-bars
            // branch (the old REOPEN_STATUS_BAR_STUCK_FIX) to keep in
            // sync. Paused/seeking keeps controls up - and the bars with
            // them, exactly the tie the setting promises.
            // <-- AM (SYSTEM_BARS_DERIVED_FROM_CONTROLS)
            // AM (CONTROL_BINDINGS) -->
            // The controls ARE the screen in the editor, so the mode opens with them
            // up rather than waiting for a tap. Keyed on dummyPipActive too: entering
            // the editor from a floating pip expands it first, and the controls were
            // hidden when that pip was entered - so the reveal has to happen once the
            // expand has actually landed, not alongside the request for it.
            LaunchedEffect(isLayoutEditor, dummyPipActive) {
                if (isLayoutEditor && !dummyPipActive && !uiData.controlsShown) viewModel.showControls()
            }
            // <-- AM (CONTROL_BINDINGS)

            LaunchedEffect(
                uiData.controlsShown,
                playbackData.paused,
                playbackData.isSeeking,
                resetControls,
                isLayoutEditor,
            ) {
                if (!isLayoutEditor && uiData.controlsShown && !playbackData.paused && !playbackData.isSeeking) {
                    delay(uiData.playerTimeToDisappearMs.milliseconds)
                    viewModel.hideControls()
                }
            }

            CompositionLocalProvider(
                LocalRippleConfiguration provides playerRippleConfiguration,
                LocalPlayerButtonsClickEvent provides { resetControls = !resetControls },
                LocalContentColor provides Color.White,
            ) {
                // AM (DUMMY_PIP_CONTROLS_MIDSCREEN_FIX) -->
                // Don't compose the player's own controls at all while the
                // dummy pip is up - including during the enter/exit morph,
                // whose fullscreen-layout box is exactly where they used to
                // flash mid-screen: hiding via uiData.controlsShown=false
                // still plays PlayerControls' 300ms exit fade, and on entry
                // that fade runs INSIDE the morphing window (same 300ms),
                // visibly riding the shrink before the DUMMY_PIP_CONTROLS_
                // LEAK_FIX collector could even react. Removing the
                // composable is instant - no fade, nothing to leak - and is
                // stateless-safe: all control state lives in the ViewModel,
                // and on expand this recomposes fresh (controls hidden until
                // a tap, same as before). The LEAK_FIX collector stays as
                // the guard that keeps the VM-side state honest against
                // side-effect showControls() calls.
                // AM (SMALL_WINDOW_NO_CONTROLS) -->
                // Same reasoning as the dummy-pip guard above, for the window the
                // system resizes us into: real PiP.
                //
                // Hiding the controls by state cannot work there, and not because
                // the hide runs too late to be moved earlier - because it can never
                // be early enough by construction. The system owns the resize, it
                // gives no callback before it, and controlsShown=false starts
                // PlayerControls' 300ms exit fade rather than removing anything. So
                // whatever moment is chosen, there are frames where the controls are
                // drawn inside the small window, fading. That is the flash, and
                // every version of "hide it sooner" is a race against an animation
                // the OS is driving.
                //
                // This is not a race because it is not keyed on an event at all: the
                // controls' existence is a function of the size they would be laid
                // out in, read from the configuration the resize itself produces. The
                // first composition at PiP size already has no controls in it, so
                // there is no frame for them to appear in.
                //
                // Deliberately a size test rather than an isInPictureInPictureMode
                // test: anything this small cannot host these controls usefully, and
                // phrasing it as the size covers split-screen and freeform windows
                // without the player knowing anything about PiP.
                val configuration = LocalConfiguration.current
                val windowFitsControls = configuration.screenWidthDp >= MIN_CONTROLS_WIDTH_DP &&
                    configuration.screenHeightDp >= MIN_CONTROLS_HEIGHT_DP
                if (!dummyPipActive && windowFitsControls) {
                    // <-- AM (SMALL_WINDOW_NO_CONTROLS)
                    PlayerControls(
                        stateData = stateData,
                        uiData = uiData,
                        playbackData = playbackData,
                        onBack = handleBackPress,
                        onPlayerEvent = viewModel::handlePlayerEvent,
                        mpvVolume = mpvVolume,
                        readAhead = readAhead,
                        remaining = remaining,
                        playbackSpeed = playbackSpeed,
                        systemBarsVisible = uiData.controlsShown && showStatusBarWithControls,
                        modifier = Modifier.fillMaxSize(),
                        // AM (CONTROL_BINDINGS)
                        editSlot = if (isLayoutEditor) {
                            // Tapping a FILLED slot while arranging puts it down - the
                            // rows handle that themselves, since only they know which
                            // positions are filled. What reaches here is a tap meant to
                            // open a slot: any slot when not arranging, an empty one
                            // when arranging.
                            { region, index -> editingSlot = SlotEdit(region, index) }
                        } else {
                            null
                        },
                        insertSlot = if (isLayoutEditor) {
                            { region, index -> editingSlot = SlotEdit(region, index, isInsert = true) }
                        } else {
                            null
                        },
                        onArrangeStart = if (isLayoutEditor) {
                            { region, index -> arranging = SlotEdit(region, index) }
                        } else {
                            null
                        },
                        onArrangeEnd = { arranging = null },
                        onBackgroundTap = if (isLayoutEditor) {
                            { if (uiData.controlsShown) viewModel.hideControls() else viewModel.showControls() }
                        } else {
                            null
                        },
                        arrangingRegion = arranging?.region,
                        // AM (SCROLLER_CONTROLS_SURFACE): the rows under edit are
                        // the ones the editor was opened for.
                        surface = editorSurface,
                        // The row previews locally while dragging and submits its ordered
                        // swaps on release, keeping parent state out of the active gesture.
                        moveSlot = if (isLayoutEditor) {
                            { region, moves ->
                                // AM (SCROLLER_CONTROLS_SURFACE)
                                val preference = controlBindings.entries(editorSurface, region)
                                preference.set(preference.get().reordered(moves))
                            }
                        } else {
                            null
                        },
                    )
                }
                // <-- AM (DUMMY_PIP_CONTROLS_MIDSCREEN_FIX)

                // Sheets
                val showSubtitles by subtitlePreferences.screenshotSubtitles.collectAsState()
                val statisticsPage by advancedPreferences.playerStatisticsPage.collectAsState()

                val mpvDecoder by viewModel.propFlow<String>("hwdec-current").collectAsState()
                val decoder by remember { derivedStateOf { getDecoderFromValue(mpvDecoder ?: "auto") } }
                val audioChannels by audioPreferences.audioChannels.collectAsState()
                val pitchCorrection by audioPreferences.enablePitchCorrection.collectAsState()
                val mpvAudioPitchCorrection by viewModel.propFlow<Boolean>("audio-pitch-correction").collectAsState()

                val subtitles = remember(stateData.subtitleTracks, stateData.externalSubtitleTracks) {
                    stateData.subtitleTracks.map { MpvVideoTrack.Internal(it) } + stateData.externalSubtitleTracks
                }
                val audioTracks = remember(stateData.audioTracks, stateData.externalAudioTracks) {
                    stateData.audioTracks.map { MpvVideoTrack.Internal(it) } + stateData.externalAudioTracks
                }

                PlayerSheets(
                    sheetShown = uiData.sheetShown,
                    // AM (ASPECT_OVERRIDE_PICKER) -->
                    selectedAspect = aspectState,
                    onSelectAspect = { viewModel.setAspectRatio(it) },
                    selectedAspectOverride = aspectOverride,
                    onSelectAspectOverride = { viewModel.setAspectOverride(it) },
                    // <-- AM (ASPECT_OVERRIDE_PICKER)
                    subtitles = subtitles,
                    onAddSubtitle = viewModel::addSubtitle,
                    onSelectSubtitle = viewModel::selectSub,
                    audioTracks = audioTracks,
                    onAddAudio = viewModel::addAudio,
                    // AM (AUDIO_DESELECT_IS_EXPLICIT): the sheet is the only place
                    // a deselect can be intended, so it is the only place that
                    // decides one.
                    onSelectAudio = viewModel::toggleAudio,
                    isLoadingHosters = uiData.isLoadingHosters,
                    hosterState = stateData.hosterState,
                    expandedState = uiData.hosterExpandedList,
                    selectedVideoIndex = uiData.selectedHosterVideoIndex,
                    onClickHoster = viewModel::onHosterClicked,
                    onClickVideo = viewModel::onVideoClicked,
                    displayHosters = Pair(showFailedHosters, emptyHosters),
                    // AM (MANUAL_QUALITY_PINS)
                    adaptiveQuality = adaptiveQuality,
                    chapter = stateData.currentChapter,
                    chapters = stateData.chapters,
                    onSeekToChapter = viewModel::selectChapter,
                    decoder = decoder,
                    // AM (SCROLLER_MORE)
                    onUpdateDecoder = {
                        MoreSheetSettings.applyDecoder(viewModel::setPropertyString, it)
                    },
                    pitchCorrection = pitchCorrection || mpvAudioPitchCorrection == true,
                    onPitchCorrectionChange = {
                        audioPreferences.enablePitchCorrection.set(it)
                        viewModel.setPropertyBoolean("audio-pitch-correction", it)
                    },
                    speed = playbackSpeed ?: playerPreferences.playerSpeed.get(),
                    speedPresets = speedPresets.map { it.toFloat() }.sorted(),
                    onSpeedChange = {
                        viewModel.setPropertyFloat("speed", it.toFixed(2))
                    },
                    onAddSpeedPreset = { playerPreferences.speedPresets += it.toFixed(2).toString() },
                    onRemoveSpeedPreset = { playerPreferences.speedPresets -= it.toFixed(2).toString() },
                    onResetSpeedPresets = playerPreferences.speedPresets::delete,
                    onMakeDefaultSpeed = { playerPreferences.playerSpeed.set(it.toFixed(2)) },
                    onResetDefaultSpeed = {
                        viewModel.setPropertyFloat("speed", playerPreferences.playerSpeed.deleteAndGet().toFixed(2))
                    },
                    statisticsPage = statisticsPage,
                    audioChannels = audioChannels,
                    sleepTimerTimeRemaining = playbackData.remainingTime,
                    onStartSleepTimer = viewModel::startTimer,
                    // AM (SCROLLER_MORE)
                    onStatisticsPageChange = { page ->
                        MoreSheetSettings.applyStatisticsPage(
                            preferences = advancedPreferences,
                            page = page,
                        )
                    },
                    onAudioChannelsChange = {
                        MoreSheetSettings.applyAudioChannels(
                            setProperty = viewModel::setPropertyString,
                            preferences = audioPreferences,
                            channels = it,
                        )
                    },
                    isLocalSource = stateData.currentSource?.isLocal() == true,
                    showSubtitles = showSubtitles,
                    onToggleShowSubtitles = { subtitlePreferences.screenshotSubtitles.set(it) },
                    onSetAsArt = viewModel::setAsArt,
                    onShare = viewModel::shareImage,
                    onSave = viewModel::saveImage,
                    takeScreenshot = viewModel::takeScreenshot,
                    onDismissScreenshot = {
                        viewModel.setSheet(Sheets.None)
                        viewModel.unpause()
                    },
                    onOpenPanel = viewModel::setPanel,
                    onDismissRequest = { viewModel.setSheet(Sheets.None) },
                    dismissSheet = uiData.dismissSheet,
                )

                // Panels
                val subDelayPref by subtitlePreferences.subtitlesDelay.collectAsState()
                val subDelaySecondaryPref by subtitlePreferences.subtitlesSecondaryDelay.collectAsState()
                val deband by decoderPreferences.debanding.collectAsState()
                var subtitleColorType by remember { mutableStateOf(SubColorType.Text) }

                val subDelay by viewModel.propFlow<Double>("sub-delay").collectAsState()
                val subDelaySecondary by viewModel.propFlow<Double>("secondary-sub-delay").collectAsState()
                val subSpeed by viewModel.propFlow<Double>("sub-speed").collectAsState()
                val audioDelay by viewModel.propFlow<Double>("audio-delay").collectAsState()
                val isBold by viewModel.propFlow<Boolean>("sub-bold").collectAsState()
                val isItalic by viewModel.propFlow<Boolean>("sub-italic").collectAsState()
                val subJustify by viewModel.propFlow<String>("sub-justify").collectAsState()
                val subFont by viewModel.propFlow<String>("sub-font").collectAsState()
                val subFontSize by viewModel.propFlow<Int>("sub-font-size").collectAsState()
                val subBorderStyle by viewModel.propFlow<String>("sub-border-style").collectAsState()
                val subBorderSize by viewModel.propFlow<Int>("sub-outline-size").collectAsState()
                val subShadowOffset by viewModel.propFlow<Int>("sub-shadow-offset").collectAsState()
                val subColor by viewModel.propFlow<String>("sub-color").collectAsState()
                val subBorderColor by viewModel.propFlow<String>("sub-outline-color").collectAsState()
                val subBackgroundColor by viewModel.propFlow<String>("sub-back-color").collectAsState()
                val overrideAssSubs by viewModel.propFlow<String>("sub-ass-override").collectAsState()
                val subScale by viewModel.propFlow<Float>("sub-scale").collectAsState()
                val subPos by viewModel.propFlow<Int>("sub-pos").collectAsState()
                val mpvGpuNext by viewModel.propFlow<String>("vo").collectAsState()
                val debandSettingsMap = DebandSettings.entries.associateWith { setting ->
                    viewModel.propFlow<Int>(setting.mpvProperty).collectAsState().value ?: 0
                }
                val filterValuesMap = VideoFilters.entries.associateWith { filter ->
                    viewModel.propFlow<Int>(filter.mpvProperty).collectAsState().value ?: 0
                }

                PlayerPanels(
                    panelShown = uiData.panelShown,
                    onDismissRequest = { viewModel.setPanel(Panels.None) },

                    // Subtitle settings panel state
                    isBold = isBold ?: subtitlePreferences.boldSubtitles.get(),
                    isItalic = isItalic ?: subtitlePreferences.italicSubtitles.get(),
                    subJustify = subJustify?.let {
                        SubtitleJustification.byValue(it)
                    } ?: subtitlePreferences.subtitleJustification.get(),
                    subFont = subFont ?: subtitlePreferences.subtitleFont.get(),
                    subFontList = uiData.fontList,
                    subFontSize = subFontSize ?: subtitlePreferences.subtitleFontSize.get(),
                    subBorderStyle = subBorderStyle?.let { SubtitlesBorderStyle.byValue(it) }
                        ?: subtitlePreferences.borderStyleSubtitles.get(),
                    subBorderSize = subBorderSize ?: subtitlePreferences.subtitleBorderSize.get(),
                    subShadowOffset = subShadowOffset ?: subtitlePreferences.shadowOffsetSubtitles.get(),
                    subColor = subtitleColorType,
                    currentSubtitleColor = when (subtitleColorType) {
                        SubColorType.Text -> subColor?.toColorInt() ?: subtitlePreferences.textColorSubtitles.get()
                        SubColorType.Border -> subBorderColor?.toColorInt()
                            ?: subtitlePreferences.borderColorSubtitles.get()
                        SubColorType.Background -> subBackgroundColor?.toColorInt()
                            ?: subtitlePreferences.backgroundColorSubtitles.get()
                    },
                    overrideAssSubs = overrideAssSubs?.let { SubtitleAssOverride.byValue(it) }
                        ?: subtitlePreferences.overrideSubsASS.get(),
                    subScale = subScale ?: subtitlePreferences.subtitleFontScale.get(),
                    subPos = subPos ?: subtitlePreferences.subtitlePos.get(),
                    onSubBoldChange = {
                        viewModel.setPropertyBoolean("sub-bold", it)
                        subtitlePreferences.boldSubtitles.set(it)
                    },
                    onSubItalicChange = {
                        viewModel.setPropertyBoolean("sub-italic", it)
                        subtitlePreferences.italicSubtitles.set(it)
                    },
                    onSubJustifyChange = {
                        viewModel.setPropertyString("sub-justify", it.value)
                        subtitlePreferences.subtitleJustification.set(it)
                    },
                    onSubFontChange = {
                        viewModel.setPropertyString("sub-font", it)
                        subtitlePreferences.subtitleFont.set(it)
                    },
                    onSubFontSizeChange = {
                        viewModel.setPropertyInt("sub-font-size", it)
                        subtitlePreferences.subtitleFontSize.set(it)
                    },
                    onSubBorderStyleChange = {
                        viewModel.setPropertyString("sub-border-style", it.value)
                        subtitlePreferences.borderStyleSubtitles.set(it)
                    },
                    onSubBorderSizeChange = {
                        viewModel.setPropertyInt("sub-outline-size", it)
                        subtitlePreferences.subtitleBorderSize.set(it)
                    },
                    onSubShadowOffsetChange = {
                        viewModel.setPropertyInt("sub-shadow-offset", it)
                        subtitlePreferences.shadowOffsetSubtitles.set(it)
                    },
                    onSubColorChange = {
                        when (subtitleColorType) {
                            SubColorType.Text -> {
                                viewModel.setPropertyString("sub-color", it.toColorHexString())
                                subtitlePreferences.textColorSubtitles.set(it)
                            }

                            SubColorType.Border -> {
                                viewModel.setPropertyString("sub-outline-color", it.toColorHexString())
                                subtitlePreferences.borderColorSubtitles.set(it)
                            }

                            SubColorType.Background -> {
                                viewModel.setPropertyString("sub-back-color", it.toColorHexString())
                                subtitlePreferences.backgroundColorSubtitles.set(it)
                            }
                        }
                    },
                    onOverrideAssSubsChange = {
                        viewModel.setPropertyString("sub-ass-override", it.value)
                        subtitlePreferences.overrideSubsASS.set(it)
                    },
                    onSubScaleChange = {
                        viewModel.setPropertyFloat("sub-scale", it)
                        subtitlePreferences.subtitleFontScale.set(it)
                    },
                    onSubPosChange = {
                        viewModel.setPropertyInt("sub-pos", it)
                        subtitlePreferences.subtitlePos.set(it)
                    },
                    onSubColorTypeChange = { subtitleColorType = it },
                    onSubColorReset = {
                        resetColors(
                            preferences = subtitlePreferences,
                            setStringValue = viewModel::setPropertyString,
                            type = subtitleColorType,
                        )
                    },
                    onSubtitleSettingsReset = {
                        resetTypography(
                            setStringValue = viewModel::setPropertyString,
                            setIntValue = viewModel::setPropertyInt,
                            setBooleanValue = viewModel::setPropertyBoolean,
                            preferences = subtitlePreferences,
                        )
                    },
                    onSubtitleMiscReset = {
                        subtitlePreferences.subtitlePos.deleteAndGet().let {
                            viewModel.setPropertyInt("sub-pos", it)
                        }
                        subtitlePreferences.subtitleFontScale.deleteAndGet().let {
                            viewModel.setPropertyFloat("sub-scale", it)
                        }
                        subtitlePreferences.overrideSubsASS.deleteAndGet().let {
                            viewModel.setPropertyString("sub-ass-override", it.value)
                        }
                    },
                    subDelayMsPrimary = subDelay?.times(1000)?.roundToInt() ?: subDelayPref,
                    subDelayMsSecondary = subDelaySecondary?.times(1000)?.roundToInt() ?: subDelaySecondaryPref,
                    subSpeed = subSpeed ?: subtitlePreferences.subtitlesSpeed.get().toDouble(),
                    onSubDelayPrimaryChange = {
                        viewModel.setPropertyDouble("sub-delay", it / 1000.0)
                    },
                    onSubDelaySecondaryChange = {
                        viewModel.setPropertyDouble("secondary-sub-delay", it / 1000.0)
                    },
                    onSubSpeedChange = {
                        viewModel.setPropertyDouble("sub-speed", it)
                    },
                    onSubDelayApply = {
                        subtitlePreferences.subtitlesDelay.set((subDelay?.times(1000)?.roundToInt()) ?: 0)
                        subtitlePreferences.subtitlesSecondaryDelay.set(
                            (subDelaySecondary?.times(1000)?.roundToInt()) ?: 0,
                        )
                    },
                    onSubDelayReset = {
                        viewModel.setPropertyDouble("sub-delay", subtitlePreferences.subtitlesDelay.get() / 1000.0)
                        viewModel.setPropertyDouble(
                            "secondary-sub-delay",
                            subtitlePreferences.subtitlesSecondaryDelay.get() / 1000.0,
                        )
                        viewModel.setPropertyDouble("sub-speed", subtitlePreferences.subtitlesSpeed.get().toDouble())
                    },
                    audioDelayMs = (audioDelay?.times(1000))?.roundToInt() ?: audioPreferences.audioDelay.get(),
                    onAudioDelayChange = { viewModel.setPropertyDouble("audio-delay", it / 1000.0) },
                    onAudioDelayApply = {
                        audioPreferences.audioDelay.set((audioDelay?.times(1000)?.roundToInt()) ?: 0)
                    },
                    onAudioDelayReset = {
                        viewModel.setPropertyDouble("audio-delay", audioPreferences.audioDelay.get() / 1000.0)
                    },
                    onDebandChange = {
                        decoderPreferences.debanding.set(it)
                        when (it) {
                            Debanding.None -> {
                                viewModel.setPropertyString("deband", "no")
                                viewModel.mpvCommand("vf", "remove", "@deband")
                            }

                            Debanding.CPU -> {
                                viewModel.setPropertyString("deband", "no")
                                viewModel.mpvCommand("vf", "add", "@deband:gradfun=radius=12")
                            }

                            Debanding.GPU -> {
                                viewModel.setPropertyString("deband", "yes")
                                viewModel.mpvCommand("vf", "remove", "@deband")
                            }
                        }
                    },
                    onDebandReset = {
                        viewModel.setPropertyString("deband", "no")
                        viewModel.mpvCommand("vf", "remove", "@deband")
                        DebandSettings.entries.forEach {
                            viewModel.setPropertyInt(it.mpvProperty, it.preference(decoderPreferences).deleteAndGet())
                        }
                    },
                    onDebandSettingsChange = { setting, value ->
                        setting.preference(decoderPreferences).set(value)
                        viewModel.setPropertyInt(setting.mpvProperty, value)
                    },
                    onVideoFilterChange = { filter, value ->
                        filter.preference(decoderPreferences).set(value)
                        viewModel.setPropertyInt(filter.mpvProperty, value)
                    },
                    onFilterReset = {
                        VideoFilters.entries.forEach {
                            viewModel.setPropertyInt(it.mpvProperty, it.preference(decoderPreferences).deleteAndGet())
                        }
                    },
                    deband = deband,
                    isGpuNextEnabled = mpvGpuNext == "gpu-next",
                    filterValue = { filterValuesMap[it] ?: 0 },
                    debandSettings = { debandSettingsMap[it] ?: 0 },
                    modifier = Modifier,
                )

                // AM (PLAYER_ADD_TO_LIBRARY) -->
                // Shared exit for the add-to-library dialogs' off-player
                // actions - same steps as onOpenSource below.
                val leavePlayerForEntry: (Long) -> Unit = { animeId ->
                    onEnterDummyPip?.let { enterDummyPip ->
                        viewModel.setDialog(Dialogs.None)
                        enterDummyPip()
                        OpenEntryRequests.open(animeId)
                    }
                    Unit
                }
                // <-- AM (PLAYER_ADD_TO_LIBRARY)

                // Dialogs
                // AM (EXTERNAL_FOLDER_GRANT) -->
                // The folder picker lives here, beside the dialog that offers it,
                // because an Activity result needs a launcher registered in the
                // composition - the ViewModel cannot start one itself. It only
                // applies the result.
                val folderPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree(),
                ) { uri -> uri?.let { viewModel.applyExternalFolderGrant(it) } }
                // <-- AM (EXTERNAL_FOLDER_GRANT)
                PlayerDialogs(
                    dialogShown = uiData.dialogShown,
                    episodeDisplayModeOf = stateData::displayModeOf,
                    // AM (PLAYLIST_SEARCH_SCOPE) -->
                    // The unscoped list, so the search can widen as well as
                    // narrow, with the playing episode identified by id since a
                    // playlist index does not address this list.
                    currentEpisodeId = stateData.currentEpisode?.id,
                    episodeList = stateData.playlistUnscoped.ifEmpty { stateData.currentPlaylist },
                    // <-- AM (PLAYLIST_SEARCH_SCOPE)
                    dateRelativeTime = relativeTime,
                    dateFormat = dateFormat,
                    onBookmarkClicked = viewModel::bookmarkEpisode,
                    onFillermarkClicked = viewModel::fillermarkEpisode,
                    onEpisodeClicked = {
                        viewModel.setDialog(Dialogs.None)
                        // AM (PLAYER_EPISODE_LIST_SELECTION)
                        // Picking the episode already playing means "close
                        // this", not "start it again" - changeEpisode tears the
                        // session down and reloads, which for the current
                        // episode is a reload of what is already on screen.
                        if (it != stateData.currentEpisode?.id) {
                            viewModel.changeEpisode(it)
                        }
                    },
                    // AM (EPISODE_NAMES) -->
                    displayNameOf = stateData::queueNameOf,
                    // <-- AM (EPISODE_NAMES)
                    // AM (EPISODE_TAG_SEARCH) -->
                    searchFieldsOf = stateData::queueSearchFieldsOf,
                    // AM (PLAYLIST_LIBRARY_BADGE)
                    isFromLibraryEntry = stateData::isFromLibraryEntry,
                    // AM (QUEUE_GROUPED_PLAYLIST) -->
                    blockOf = { episode -> episode.id?.let { stateData.playlistBlockByEpisodeId[it] } },
                    sourceTitleOf = stateData::queueSourceOf,
                    // AM (QUEUE_STAYS_OPEN)
                    hiddenEpisodeIds = remember(
                        stateData.hidesAdult,
                        stateData.entriesNotAdult,
                        stateData.playlistUnscoped,
                        stateData.playlistQueuedEntryByEpisodeId,
                    ) {
                        stateData.playlistUnscoped.filter(stateData::isHidden).mapNotNull { it.id }.toSet()
                    },
                    // AM (QUEUE_SOURCE_TOTALS)
                    sourceIdOf = { episode ->
                        episode.id?.let { stateData.playlistQueuedEntryByEpisodeId[it]?.id }
                            ?: stateData.currentAnime?.id
                    },
                    blockSeasons = stateData.playlistBlockSeasons,
                    blockLastPlayed = stateData.playlistBlockLastPlayed,
                    // AM (PLAYLIST_SWIPE_ACTIONS) -->
                    swipeStartAction = swipeStartAction,
                    swipeEndAction = swipeEndAction,
                    downloadStates = stateData.playlistDownloadStates,
                    onSeenClicked = viewModel::setEpisodesSeen,
                    // AM (PLAYBACK_SEEN_REACHES_PLAYLIST)
                    playbackSeen = stateData.playlistPlaybackSeen,
                    // AM (PLAYLIST_ADD_TO_LIBRARY): the dialog it raises is one
                    // of the player's own, so unlike opening an entry this
                    // needs no way out of the player and is always offered.
                    onChangeCategories = viewModel::changePlaylistSelectionCategories,
                    onDownloadClicked = viewModel::toggleEpisodeDownload,
                    // <-- AM (PLAYLIST_SWIPE_ACTIONS)
                    onExpandSource = viewModel::loadBlockSeasons,
                    // AM (QUEUE_REORDER)
                    onMoveQueueEpisodes = viewModel::moveQueueEpisodes,
                    onReorderQueueBlocks = viewModel::reorderQueueBlocks,
                    // <-- AM (QUEUE_GROUPED_PLAYLIST)
                    // <-- AM (EPISODE_TAG_SEARCH)
                    // AM (PLAYLIST_SEARCH_SCOPE) -->
                    playlistAnimeId = stateData.currentAnime?.id,
                    // <-- AM (PLAYLIST_SEARCH_SCOPE)
                    // AM (PLAYER_EPISODE_LIST_SELECTION) -->
                    // AM (OPEN_ENTRY_ON_DOUBLE_TAP) -->
                    // Both only where the player can actually get out of the
                    // way: onEnterDummyPip is null for PlayerActivity and the
                    // spike screens, and opening an entry behind a fullscreen
                    // player would look like nothing happened.
                    //
                    // A source or season row stands for the entry its block
                    // was queued AS - the merge parent on a merged entry - so
                    // it opens that.
                    //
                    // AM (PLAYLIST_ROW_ENTRY_RESOLUTION): off the view model's
                    // own resolution, which the selection bar's library action
                    // shares - the maps were being read here as well, and two
                    // readings of what a merge row means is one too many.
                    onOpenSource = onEnterDummyPip?.let { enterDummyPip ->
                        { blockId: Long ->
                            val animeId = viewModel.playlistEntryOfBlock(blockId)?.id
                            if (animeId != null) {
                                viewModel.setDialog(Dialogs.None)
                                enterDummyPip()
                                OpenEntryRequests.open(animeId)
                            }
                        }
                    },
                    // An episode opens the entry it came from, which on a
                    // merged entry is the child that owns it. Falls back to the
                    // session's entry, which is the same thing on an ordinary
                    // one.
                    // AM (PLAYLIST_ROW_ENTRY_RESOLUTION)
                    onOpenEpisodeEntry = onEnterDummyPip?.let { enterDummyPip ->
                        { episodeId: Long ->
                            val animeId = viewModel.playlistEntryIdOfEpisode(episodeId)
                            if (animeId != null) {
                                viewModel.setDialog(Dialogs.None)
                                enterDummyPip()
                                OpenEntryRequests.open(animeId)
                            }
                        }
                    },
                    // <-- AM (OPEN_ENTRY_ON_DOUBLE_TAP)
                    // <-- AM (PLAYER_EPISODE_LIST_SELECTION)
                    // AM (PLAYER_ADD_TO_LIBRARY) -->
                    // AM (PLAYLIST_ADD_TO_LIBRARY)
                    onAddToLibraryAnyway = { anime ->
                        viewModel.setDialog(Dialogs.None)
                        viewModel.toggleAnimeFavorite(anime, checkDuplicate = false)
                    },
                    // The three actions that cannot be finished over a player.
                    // Migration needs MigrateAnimeDialog, which is an extension
                    // on a Voyager Screen and pushes a season-select screen of
                    // its own, and editing categories needs CategoryScreen; both
                    // live where the navigator does. So each leaves the player
                    // the way the episode list's open-entry button does and lands
                    // on an entry screen that has them - the duplicate for
                    // "Show entry" and "Migrate", the playlist's own entry for
                    // "Edit categories". Nothing happens where that exit does
                    // not exist (PlayerActivity, the spikes), as with that
                    // button.
                    onOpenAnime = { anime -> leavePlayerForEntry(anime.id) },
                    onMigrate = { anime -> leavePlayerForEntry(anime.id) },
                    onEditCategories = {
                        stateData.currentAnime?.id?.let { leavePlayerForEntry(it) }
                    },
                    // AM (PLAYLIST_ADD_TO_LIBRARY)
                    onConfirmCategories = { animeList, include, exclude ->
                        viewModel.setDialog(Dialogs.None)
                        viewModel.applyCategorySelection(animeList, include, exclude)
                    },
                    onDeleteDownloads = viewModel::deleteDownloadsOf,
                    // <-- AM (PLAYER_ADD_TO_LIBRARY)
                    // AM (LOCAL_SOURCE_DOWNLOAD) -->
                    // Both null for a playlist with nothing to fetch from - a
                    // local entry, or no entry at all - so the selection header
                    // offers neither rather than offering an action that would
                    // silently do nothing. canDownloadEpisodes answers that one
                    // question for both.
                    onDownloadEpisodes = viewModel::downloadEpisodes
                        .takeIf { stateData.canDownloadEpisodes },
                    // <-- AM (LOCAL_SOURCE_DOWNLOAD)
                    onDismissRequest = { viewModel.setDialog(Dialogs.None) },
                    // AM (EXTERNAL_FOLDER_GRANT) -->
                    // Read from collected state, not a ViewModel getter: a getter
                    // is evaluated once during composition - before the external
                    // load has set anything - and never recomposed, so the Grant
                    // action never appeared and the dialog only ever offered OK.
                    canGrantExternalFolder = stateData.canGrantExternalFolder,
                    // The picker's input IS EXTRA_INITIAL_URI, so this opens it
                    // already showing the video's own folder rather than making
                    // the user navigate to a place the app already knows.
                    onRequestExternalFolder = {
                        folderPicker.launch(viewModel.externalFolderPickerStartUri)
                    },
                    // <-- AM (EXTERNAL_FOLDER_GRANT)
                )

                // AM (CUSTOM_EPISODE_ORDER) -->
                // Separate from the Dialogs slot on purpose: this is a pending
                // playback decision, not a transient UI dialog - opening the
                // episode list must not discard it. Held back while in PiP,
                // where it can't be answered; the prompt stays pending in the
                // ViewModel and appears on return.
                val seasonAdvancePrompt = uiData.seasonAdvancePrompt
                if (seasonAdvancePrompt != null && !dummyPipActive) {
                    SeasonAdvanceDialog(
                        prompt = seasonAdvancePrompt,
                        // AM (NAMED_SEASONS) -->
                        seasons = stateData.playlistSeasons,
                        // <-- AM (NAMED_SEASONS)
                        onContinue = viewModel::confirmSeasonAdvance,
                        onDismissRequest = viewModel::dismissSeasonAdvance,
                    )
                }
                // <-- AM (CUSTOM_EPISODE_ORDER)

                // AM (CONTROL_BINDINGS) -->
                val slotEdit = editingSlot
                if (slotEdit != null) {
                    val preference = remember(slotEdit.region) {
                        // AM (SCROLLER_CONTROLS_SURFACE)
                        controlBindings.entries(editorSurface, slotEdit.region)
                    }
                    val entries = preference.get()
                    SlotEditDialog(
                        // Nothing to pre-fill for a position being inserted.
                        binding = entries.getOrNull(slotEdit.index).takeIf { !slotEdit.isInsert },
                        customButtons = uiData.customButtons,
                        onDismissRequest = { editingSlot = null },
                        onConfirm = { updated ->
                            preference.set(
                                if (slotEdit.isInsert) {
                                    entries.insertedAt(slotEdit.index, updated)
                                } else {
                                    entries.replacingOrAdding(slotEdit.index, updated)
                                },
                            )
                            editingSlot = null
                        },
                    )
                }
                // <-- AM (CONTROL_BINDINGS)
            }
        }
    }
}

// AM (CONTROL_BINDINGS) -->
/**
 * Writing to a position past the end fills the gap with empty entries rather than
 * appending, so the position a user picked is the position they get.
 */
private fun List<ControlBinding>.replacingOrAdding(index: Int, binding: ControlBinding): List<ControlBinding> {
    val padded = this + List((index + 1 - size).coerceAtLeast(0)) { ControlBinding() }
    return padded.toMutableList().also { it[index] = binding }
}

/**
 * Puts a new control AT [index], moving everything from there along.
 *
 * The free positions a row reveals are not indices into the stored list - the middle
 * row opens them either side of its centre and the bottom row opens them in the gap
 * between its halves, so filling one has to insert where it sits rather than
 * overwrite whatever currently holds that index.
 */
private fun List<ControlBinding>.insertedAt(index: Int, binding: ControlBinding): List<ControlBinding> =
    toMutableList().also { it.add(index.coerceIn(0, it.size), binding) }

/** Applies the row's final visible placement in one write. */
private fun List<ControlBinding>.reordered(moves: List<ControlSlotMove>): List<ControlBinding> {
    if (moves.isEmpty() || moves.all { it.position == it.source }) return this

    // Negative positions are the top bar's virtual leading blanks. Materialize them
    // once, then place every visible source at its final position. Unseen entries keep
    // their relative positions and returning to the original order returns this list.
    val prefix = (-moves.minOf { it.position.index }).coerceAtLeast(0)
    val size = maxOf(
        this.size + prefix,
        moves.maxOf { it.position.index } + prefix + 1,
    )
    val result = MutableList(size) { ControlBinding() }
    forEachIndexed { index, binding -> result[index + prefix] = binding }
    moves.forEach { move ->
        result[move.position.index + prefix] = getOrElse(move.source.index) { ControlBinding() }
    }
    return result
}
// <-- AM (CONTROL_BINDINGS)

// AM (SMALL_WINDOW_NO_CONTROLS) -->
// Below either of these the player's own controls are not composed at all - see the
// guard in PlayerScreen for why this is a size test and not a PiP test.
//
// Chosen to sit well clear of both ends rather than tuned to a device: a real PiP
// window is a couple of hundred dp at most, while a phone in landscape is 640dp+
// wide and in portrait 300dp+ wide with far more height.
private const val MIN_CONTROLS_WIDTH_DP = 280
private const val MIN_CONTROLS_HEIGHT_DP = 180
// <-- AM (SMALL_WINDOW_NO_CONTROLS)

// AM (FIXED_SURFACE_SIZE) -->
// Shape the surface is pinned to before mpv has reported a real one. Only ever
// visible for the moment before the first frame's aspect arrives.
private const val FALLBACK_VIDEO_ASPECT = 16f / 9f

// AM (PINCH_ZOOM) -->
/** How long the pull onto a detent takes after a release. */
private const val ZOOM_SETTLE_MS = 180

/** The release hint: a faint white frame at the edge of the screen. */
private const val ZOOM_DETENT_BORDER_ALPHA = 0.35f
private const val ZOOM_DETENT_BORDER_WIDTH = 3
// <-- AM (PINCH_ZOOM)
// <-- AM (FIXED_SURFACE_SIZE)
