package eu.kanade.presentation.more.settings.screen.player

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import animiru.domain.player.model.PlayerOrientation
import animiru.domain.player.model.QueueCleaning
import animiru.domain.player.model.VideoQuality
import animiru.domain.player.service.PlayerPreferences
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.tachiyomi.ui.player.JUST_PLAYER
import eu.kanade.tachiyomi.ui.player.MPV_KT
import eu.kanade.tachiyomi.ui.player.MPV_KT_PREVIEW
import eu.kanade.tachiyomi.ui.player.MPV_PLAYER
import eu.kanade.tachiyomi.ui.player.MPV_REMOTE
import eu.kanade.tachiyomi.ui.player.MX_PLAYER
import eu.kanade.tachiyomi.ui.player.MX_PLAYER_FREE
import eu.kanade.tachiyomi.ui.player.MX_PLAYER_PRO
import eu.kanade.tachiyomi.ui.player.NEXT_PLAYER
import eu.kanade.tachiyomi.ui.player.VLC_PLAYER
import eu.kanade.tachiyomi.ui.player.WEB_VIDEO_CASTER
import eu.kanade.tachiyomi.ui.player.X_PLAYER
import eu.kanade.tachiyomi.util.system.castIncluded
import eu.kanade.tachiyomi.util.system.toast
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.text.NumberFormat

object PlayerSettingsPlayerScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = AYMR.strings.pref_player_internal

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val playerPreferences = remember { context.appGraph.playerPreferences }
        val basePreferences = remember { context.appGraph.basePreferences }
        val deviceSupportsPip = basePreferences.deviceHasPip()
        return listOfNotNull(
            Preference.PreferenceItem.ListPreference(
                preference = playerPreferences.progressPreference,
                entries = mapOf(
                    1.00F to stringResource(AYMR.strings.pref_progress_100),
                    0.95F to stringResource(AYMR.strings.pref_progress_95),
                    0.90F to stringResource(AYMR.strings.pref_progress_90),
                    0.85F to stringResource(AYMR.strings.pref_progress_85),
                    0.80F to stringResource(AYMR.strings.pref_progress_80),
                    0.75F to stringResource(AYMR.strings.pref_progress_75),
                    0.70F to stringResource(AYMR.strings.pref_progress_70),
                ),
                title = stringResource(AYMR.strings.pref_progress_mark_as_seen),
            ),
            Preference.PreferenceItem.SwitchPreference(
                preference = playerPreferences.preserveWatchingPosition,
                title = stringResource(AYMR.strings.pref_preserve_watching_position),
            ),
            // AM (A_HISTORY_HAS_A_THRESHOLD) -->
            // Beside "at what point to mark as seen" rather than under browse,
            // because the two are the same kind of statement - what counts as
            // having watched something - and this one is not the feed's: the
            // player obeys it too.
            //
            // A list, like the mark-as-seen point above it: the values that
            // matter are a few whole seconds, which is a choice to pick from
            // rather than a number to enter.
            Preference.PreferenceItem.ListPreference(
                preference = playerPreferences.historyThresholdSeconds,
                entries = HISTORY_THRESHOLD_CHOICES.associateWith { seconds ->
                    stringResource(AMMR.strings.am_history_min_seconds_choice, seconds)
                },
                title = stringResource(AMMR.strings.am_pref_history_threshold),
                subtitle = stringResource(AMMR.strings.am_pref_history_threshold_summary),
            ),
            // <-- AM (A_HISTORY_HAS_A_THRESHOLD)
            // AM (RECENT_EPISODE_POSITIONS_PERSISTED) -->
            Preference.PreferenceItem.ListPreference(
                preference = playerPreferences.recentEpisodePositionSlots,
                entries = (1..10).associateWith { it.toString() },
                title = stringResource(AMMR.strings.player_pref_recent_episode_position_slots),
                onValueChanged = {
                    // Trim the persisted cache down to the new limit right away, rather
                    // than waiting for the next write to notice it shrank.
                    context.appGraph.recentPositionManager.onSlotsPreferenceChanged()
                    true
                },
            ),
            // AM (RETAIN_RECENT_EPISODE_MEDIA) -->
            // One control, not a toggle plus a size: an allowance of nothing is
            // the off state, and a separate switch would allow "on, with no room",
            // which means nothing. How many episodes are kept has no control of
            // its own either - it follows the temporary-position slots above.
            Preference.PreferenceItem.ListPreference(
                preference = playerPreferences.retainRecentEpisodeMediaMaxBytes,
                entries = listOf(
                    0L,
                    512L * 1024 * 1024,
                    1L * 1024 * 1024 * 1024,
                    2L * 1024 * 1024 * 1024,
                    5L * 1024 * 1024 * 1024,
                    10L * 1024 * 1024 * 1024,
                ).associateWith { bytes ->
                    when {
                        bytes == 0L -> stringResource(AMMR.strings.player_pref_retain_recent_episode_media_off)
                        bytes < 1024L * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
                        else -> "${bytes / (1024 * 1024 * 1024)} GB"
                    }
                },
                title = stringResource(AMMR.strings.player_pref_retain_recent_episode_media_size),
                onValueChanged = {
                    // Lowering it - to Off or otherwise - should free the disk now,
                    // not at the next prune.
                    context.appGraph.recentPositionManager.onRetainMediaPreferenceChanged()
                    true
                },
            ),
            // <-- AM (RETAIN_RECENT_EPISODE_MEDIA)
            // <-- AM (RECENT_EPISODE_POSITIONS_PERSISTED)
            Preference.PreferenceItem.SwitchPreference(
                preference = playerPreferences.switchOnFailure,
                title = stringResource(AMMR.strings.player_pref_switch_on_failure),
            ),
            // AM (NETWORK_BUFFER_SECONDS) -->
            // A short fixed list rather than a free number: the trade isn't
            // guessable from a seconds value (more buffer costs RAM and wastes
            // data on an episode the user drops after two minutes, less costs
            // rebuffering), and an open field invites a value that turns the app
            // into a memory hog. Streaming only - downloaded playback ignores it.
            Preference.PreferenceItem.ListPreference(
                preference = playerPreferences.networkBufferSeconds,
                entries = listOf(15, 30, 60).associateWith {
                    stringResource(AYMR.strings.player_seek_n_seconds, it)
                },
                title = stringResource(AMMR.strings.player_pref_network_buffer_seconds),
            ),
            // <-- AM (NETWORK_BUFFER_SECONDS)
            // AM (ADAPTIVE_QUALITY): sits next to the buffer setting because the
            // two are the same subject - the buffer is what an automatic switch
            // spends and what protects it while it lands.
            //
            // No subtitle. The old one explained a switch whose title did not
            // say what it did; a list whose first entry is "Adaptive" says it
            // by being a list of qualities.
            Preference.PreferenceItem.ListPreference(
                preference = playerPreferences.videoQuality,
                entries = VideoQuality.entries.associateWith { quality ->
                    quality.targetHeight?.let { "${it}p" }
                        ?: stringResource(AMMR.strings.player_pref_video_quality_adaptive)
                },
                title = stringResource(AMMR.strings.player_pref_video_quality),
            ),
            Preference.PreferenceItem.ListPreference(
                preference = playerPreferences.defaultPlayerOrientationType,
                entries = PlayerOrientation.entries.associateWith {
                    stringResource(it.titleRes)
                },
                title = stringResource(AYMR.strings.pref_category_player_orientation),
            ),
            // AM (PLAYBACK_QUEUE)
            getQueueGroup(playerPreferences = playerPreferences),
            getControlsGroup(playerPreferences = playerPreferences),
            getHosterGroup(playerPreferences = playerPreferences),
            getDisplayGroup(playerPreferences = playerPreferences),
            getIntroSkipGroup(playerPreferences = playerPreferences),
            if (deviceSupportsPip) getPipGroup(playerPreferences = playerPreferences) else null,
            // AM (CAST) -->
            if (castIncluded) getCastGroup(playerPreferences = playerPreferences) else null,
            // <-- AM (CAST)
            getExternalPlayerGroup(
                playerPreferences = playerPreferences,
                basePreferences = basePreferences,
            ),
        )
    }

    // AM (PLAYBACK_QUEUE) -->
    @Composable
    private fun getQueueGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(AMMR.strings.am_pref_category_queue),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = playerPreferences.queueCleaning,
                    // Ordered by how much they throw away, most first, so the
                    // list reads as a scale rather than an arbitrary set.
                    entries = mapOf(
                        QueueCleaning.CLEAR_ON_EPISODE_SELECTION to
                            stringResource(AMMR.strings.am_pref_queue_cleaning_on_selection),
                        QueueCleaning.CLEAR_ON_CLOSE to
                            stringResource(AMMR.strings.am_pref_queue_cleaning_on_close),
                        QueueCleaning.KEEP to
                            stringResource(AMMR.strings.am_pref_queue_cleaning_keep),
                    ),
                    title = stringResource(AMMR.strings.am_pref_queue_cleaning),
                ),
                // A number, not a list: this is "how far back to remember",
                // which is a quantity a user can reason about directly, unlike
                // the old cap on queue length - and it caps nothing, so there
                // is no trade to steer them away from.
                //
                // AM (NUMBER_PREFERENCE): typed, not dragged. The slider's
                // range had to stay small to stay aimable, which made the
                // ceiling the control's limit rather than the feature's.
                Preference.PreferenceItem.NumberPreference(
                    preference = playerPreferences.queueAutoTrim,
                    range = 0..99,
                    title = stringResource(AMMR.strings.am_pref_queue_tail_length),
                    subtitle = stringResource(AMMR.strings.am_pref_queue_tail_length_summary),
                ),
            ),
        )
    }
    // <-- AM (PLAYBACK_QUEUE)

    @Composable
    private fun getControlsGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val allowGestures = playerPreferences.allowGestures
        val showLoading = playerPreferences.showLoadingCircle
        val showChapter = playerPreferences.showCurrentChapter
        val rememberPlayerBrightness = playerPreferences.rememberPlayerBrightness
        val rememberPlayerVolume = playerPreferences.rememberPlayerVolume

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_category_controls),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = allowGestures,
                    title = stringResource(AYMR.strings.pref_controls_allow_gestures_in_panels),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = showLoading,
                    title = stringResource(AYMR.strings.pref_controls_show_loading),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = showChapter,
                    title = stringResource(AYMR.strings.pref_controls_show_chapter_indicator),
                    subtitle = stringResource(AYMR.strings.pref_controls_show_chapter_indicator_info),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = rememberPlayerBrightness,
                    title = stringResource(AYMR.strings.pref_remember_brightness),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = rememberPlayerVolume,
                    title = stringResource(AYMR.strings.pref_remember_volume),
                ),
            ),
        )
    }

    @Composable
    private fun getHosterGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val showFailure = playerPreferences.showFailedHosters
        val showEmpty = playerPreferences.showEmptyHosters

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_hosters),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = showFailure,
                    title = stringResource(AYMR.strings.pref_hosters_show_failure),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = showEmpty,
                    title = stringResource(AYMR.strings.pref_hosters_show_empty),
                ),
            ),
        )
    }

    @Composable
    private fun getDisplayGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val fullScreen = playerPreferences.playerFullscreen
        val hideControls = playerPreferences.hideControls
        val displayVol = playerPreferences.displayVolPer
        val showSystemBar = playerPreferences.showSystemStatusBar
        val reduceMotion = playerPreferences.reduceMotion
        val hideTime = playerPreferences.playerTimeToDisappear

        val panelOpacityPref = playerPreferences.panelOpacity
        val panelOpacity by panelOpacityPref.collectAsState()
        val numberFormat = remember { NumberFormat.getPercentInstance() }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_display),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = fullScreen,
                    title = stringResource(AYMR.strings.pref_player_fullscreen),
                    enabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = hideControls,
                    title = stringResource(AYMR.strings.pref_player_hide_controls),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = displayVol,
                    title = stringResource(AYMR.strings.pref_controls_display_volume_percentage),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = showSystemBar,
                    title = stringResource(AYMR.strings.pref_show_system_bar),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = reduceMotion,
                    title = stringResource(AYMR.strings.pref_reduce_motion),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = hideTime,
                    entries = listOf(500, 1000, 1500, 2000, 2500, 3000, 3500, 4000, 4500, 5000).associateWith {
                        stringResource(AYMR.strings.pref_player_time_to_disappear_summary, it)
                    },
                    title = stringResource(AYMR.strings.pref_player_time_to_disappear),
                ),
                Preference.PreferenceItem.SliderPreference(
                    value = panelOpacity,
                    valueRange = 0..100,
                    title = stringResource(AYMR.strings.pref_panel_opacity),
                    valueString = numberFormat.format(panelOpacity / 100f),
                    onValueChanged = { panelOpacityPref.set(it) },
                ),
            ),
        )
    }

    @Composable
    private fun getIntroSkipGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val enableSkipIntro = playerPreferences.enableSkipIntro
        val isIntroSkipEnabled by enableSkipIntro.collectAsState()

        val enableAutoAniSkip = playerPreferences.autoSkipIntro
        val enableNetflixAniSkip = playerPreferences.enableNetflixStyleIntroSkip
        val waitingTimeAniSkip = playerPreferences.waitingTimeIntroSkip

        // AniSkip
        val enableAniSkip = playerPreferences.aniSkipEnabled
        val disableAniSkipChapters = playerPreferences.disableAniSkipOnChapters
        val isAniSkipEnabled by enableAniSkip.collectAsState()
        // AM (CUSTOM_EPISODE_ORDER) -->
        val askBeforeNextSeason = playerPreferences.askBeforeNextSeason
        // The prompt interrupts autoplay's end-of-season advance, so with
        // autoplay off there is nothing for it to interrupt.
        val isAutoplayEnabled by playerPreferences.autoplayEnabled.collectAsState()
        // <-- AM (CUSTOM_EPISODE_ORDER)

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_category_intro_skip),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = enableSkipIntro,
                    title = stringResource(AYMR.strings.pref_enable_intro_skip),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = enableAutoAniSkip,
                    title = stringResource(AYMR.strings.pref_enable_auto_skip_ani_skip),
                    enabled = isIntroSkipEnabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = enableNetflixAniSkip,
                    title = stringResource(AYMR.strings.pref_enable_netflix_style_aniskip),
                    enabled = isIntroSkipEnabled,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = waitingTimeAniSkip,
                    entries = mapOf(
                        5 to stringResource(AYMR.strings.pref_waiting_time_aniskip_5),
                        6 to stringResource(AYMR.strings.pref_waiting_time_aniskip_6),
                        7 to stringResource(AYMR.strings.pref_waiting_time_aniskip_7),
                        8 to stringResource(AYMR.strings.pref_waiting_time_aniskip_8),
                        9 to stringResource(AYMR.strings.pref_waiting_time_aniskip_9),
                        10 to stringResource(AYMR.strings.pref_waiting_time_aniskip_10),
                    ),
                    title = stringResource(AYMR.strings.pref_waiting_time_aniskip),
                    enabled = isIntroSkipEnabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = enableAniSkip,
                    title = stringResource(AYMR.strings.pref_enable_aniskip),
                    enabled = isIntroSkipEnabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = disableAniSkipChapters,
                    title = stringResource(AYMR.strings.pref_disable_aniskip_chapter),
                    enabled = isIntroSkipEnabled && isAniSkipEnabled,
                ),
                Preference.PreferenceItem.InfoPreference(
                    title = stringResource(AYMR.strings.pref_category_player_aniskip_info),
                    enabled = isIntroSkipEnabled,
                ),
                // AM (CUSTOM_EPISODE_ORDER) -->
                Preference.PreferenceItem.SwitchPreference(
                    preference = askBeforeNextSeason,
                    title = stringResource(AMMR.strings.am_pref_ask_before_next_season),
                    subtitle = stringResource(AMMR.strings.am_pref_ask_before_next_season_summary),
                    enabled = isAutoplayEnabled,
                ),
                // <-- AM (CUSTOM_EPISODE_ORDER)
            ),
        )
    }

    @Composable
    private fun getPipGroup(playerPreferences: PlayerPreferences): Preference.PreferenceGroup {
        val enablePip = playerPreferences.enablePip
        val pipEpisodeToasts = playerPreferences.pipEpisodeToasts
        val pipOnExit = playerPreferences.pipOnExit
        val pipFirstButtonAction = playerPreferences.pipFirstButtonAction

        val isPipEnabled by enablePip.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_category_pip),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = enablePip,
                    title = stringResource(AYMR.strings.pref_enable_pip),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = pipEpisodeToasts,
                    title = stringResource(AYMR.strings.pref_pip_episode_toasts),
                    enabled = isPipEnabled,
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = pipOnExit,
                    title = stringResource(AYMR.strings.pref_pip_on_exit),
                    enabled = isPipEnabled,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = pipFirstButtonAction,
                    title = stringResource(AMMR.strings.pip_first_button_action),
                    entries = mapOf(
                        0 to stringResource(AMMR.strings.pip_first_button_action_skip_10),
                        1 to stringResource(AMMR.strings.pip_first_button_action_previous_episode),
                        2 to stringResource(AMMR.strings.pip_first_button_action_background_play),
                    ),
                    enabled = isPipEnabled,
                ),
            ),
        )
    }

    // AM (CAST) -->
    @Composable
    private fun getCastGroup(
        playerPreferences: PlayerPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current

        val enableCast = playerPreferences.enableCast
        val castProxy = playerPreferences.castProxy
        val castProxyPort = playerPreferences.castProxyPort

        val enableCastValue by enableCast.collectAsState()
        val enableCastProxyValue by castProxy.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(AMMR.strings.pref_cast),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = enableCast,
                    title = stringResource(AMMR.strings.pref_cast_enable),
                    onValueChanged = {
                        context.toast(MR.strings.requires_app_restart)
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = castProxy,
                    title = stringResource(AMMR.strings.pref_cast_proxy),
                    enabled = enableCastValue,
                ),
                Preference.PreferenceItem.EditTextInfoPreference(
                    preference = castProxyPort,
                    dialogSubtitle = stringResource(AMMR.strings.pref_cast_port_subtitle),
                    title = stringResource(AMMR.strings.pref_cast_port),
                    enabled = enableCastValue && enableCastProxyValue,
                    validate = { pref ->
                        val port = pref.toIntOrNull()
                            ?: return@EditTextInfoPreference false

                        if (port !in 1025..65535) {
                            return@EditTextInfoPreference false
                        }

                        true
                    },
                    errorMessage = { _ ->
                        stringResource(AMMR.strings.pref_cast_port_error)
                    },
                ),
            ),
        )
    }
    // <-- AM (CAST)

    @Composable
    private fun getExternalPlayerGroup(
        playerPreferences: PlayerPreferences,
        basePreferences: BasePreferences,
    ): Preference.PreferenceGroup {
        val alwaysUseExternalPlayer = playerPreferences.alwaysUseExternalPlayer
        val externalPlayerPreference = playerPreferences.externalPlayerPreference

        val pm = basePreferences.context.packageManager
        val installedPackages = pm.getInstalledPackages(0)
        val supportedPlayers = installedPackages.filter { it.packageName in externalPlayers }

        val packageNames = supportedPlayers.map { it.packageName }
        val packageNamesReadable = supportedPlayers
            .map { pm.getApplicationLabel(it.applicationInfo!!).toString() }

        val packageNamesMap: Map<String, String> =
            packageNames.zip(packageNamesReadable)
                .toMap()

        return Preference.PreferenceGroup(
            title = stringResource(AYMR.strings.pref_category_external_player),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = alwaysUseExternalPlayer,
                    title = stringResource(AYMR.strings.pref_always_use_external_player),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = externalPlayerPreference,
                    entries = (mapOf("" to "None") + packageNamesMap),
                    title = stringResource(AYMR.strings.pref_external_player_preference),
                ),
            ),
        )
    }
}

val externalPlayers = listOf(
    MPV_PLAYER,
    MX_PLAYER,
    MX_PLAYER_FREE,
    MX_PLAYER_PRO,
    VLC_PLAYER,
    MPV_KT,
    MPV_KT_PREVIEW,
    MPV_REMOTE,
    JUST_PLAYER,
    NEXT_PLAYER,
    X_PLAYER,
    WEB_VIDEO_CASTER,
)

// AM (A_HISTORY_HAS_A_THRESHOLD) -->
/**
 * The thresholds offered, in seconds.
 *
 * The same range the history screen's own filter offers, so the write side and
 * the read side are chosen from the same set of numbers. What this separates is
 * something opened by mistake from something actually started, and that
 * boundary is a few seconds wide; a longer wait would start losing records of
 * things genuinely watched, which no later filter can bring back.
 */
private val HISTORY_THRESHOLD_CHOICES = 1..10
// <-- AM (A_HISTORY_HAS_A_THRESHOLD)
