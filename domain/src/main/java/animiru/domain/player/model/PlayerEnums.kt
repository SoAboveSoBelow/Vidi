/*
 * Copyright 2024 Abdallah Mehiz
 * https://github.com/abdallahmehiz/mpvKt
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package animiru.domain.player.model

import animiru.domain.player.service.DecoderPreferences
import dev.icerock.moko.resources.StringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.i18n.MR
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.i18n.aniyomi.AYMR

/**
 * Results of the set as art feature.
 */
enum class SetAsArt {
    Success,
    AddToLibraryFirst,
    Error,
}

enum class ArtType {
    Cover,
    Background,
    Thumbnail,
}

enum class PlayerOrientation(val titleRes: StringResource) {
    Free(MR.strings.rotation_free),
    Video(AYMR.strings.rotation_video),
    Portrait(MR.strings.rotation_portrait),
    ReversePortrait(MR.strings.rotation_reverse_portrait),
    SensorPortrait(AYMR.strings.rotation_sensor_portrait),
    Landscape(MR.strings.rotation_landscape),
    ReverseLandscape(AYMR.strings.rotation_reverse_landscape),
    SensorLandscape(AYMR.strings.rotation_sensor_landscape),
}

enum class VideoAspect(val titleRes: StringResource) {
    Crop(AYMR.strings.video_crop_screen),
    Fit(AYMR.strings.video_fit_screen),

    // AM (ASPECT_OVERRIDE_PICKER) -->
    // Retired from the UI, kept in the enum so stored preferences still parse.
    // Stretching to the screen was only ever a repair for content whose display
    // aspect is tagged wrong, and it repaired it by coincidence - the panel's shape
    // has nothing to do with the file's. [VideoAspectOverride] names the real ratio
    // instead, which fixes such a file on any display. Anyone who had this set is
    // moved to Fit plus the Screen override, which is the same picture.
    @Deprecated("Use VideoAspectOverride.Screen", ReplaceWith("VideoAspect.Fit"))
    Stretch(AYMR.strings.video_stretch_screen),
    // <-- AM (ASPECT_OVERRIDE_PICKER)
}

// AM (ASPECT_OVERRIDE_PICKER) -->
/**
 * A display aspect ratio to impose on the video, for files whose own metadata is
 * wrong - an anamorphic master tagged square, a 16:9 picture stored in a 4:3 frame.
 *
 * Deliberately not automatic: nothing in the container distinguishes genuinely 4:3
 * content from a squeezed 16:9 master, so guessing would mangle correctly tagged
 * video. Only the viewer can see that the faces are the wrong shape.
 *
 * [ratio] is what mpv's video-aspect-override takes; null means let the file decide,
 * and [useScreen] defers to the display's own ratio, which is what the old Stretch
 * mode did.
 */
enum class VideoAspectOverride(
    val titleRes: StringResource,
    val ratio: Double? = null,
    val useScreen: Boolean = false,
) {
    Auto(AYMR.strings.video_aspect_auto),
    Ratio4x3(AYMR.strings.video_aspect_4_3, 4.0 / 3.0),
    Ratio16x9(AYMR.strings.video_aspect_16_9, 16.0 / 9.0),
    Ratio185(AYMR.strings.video_aspect_1_85, 1.85),
    Ratio239(AYMR.strings.video_aspect_2_39, 2.39),
    Screen(AYMR.strings.video_stretch_screen, useScreen = true),
}
// <-- AM (ASPECT_OVERRIDE_PICKER)

/**
 * Action performed by a button, like double tap or media controls
 */
enum class SingleActionGesture(val stringRes: StringResource) {
    None(stringRes = AYMR.strings.single_action_none),
    Seek(stringRes = AYMR.strings.single_action_seek),
    PlayPause(stringRes = AYMR.strings.single_action_playpause),
    Switch(stringRes = AYMR.strings.single_action_switch),
    Custom(stringRes = AYMR.strings.single_action_custom),
    // AM (SCREENSHOT_GESTURE) -->
    Screenshot(stringRes = AYMR.strings.single_action_screenshot),
    // <-- AM (SCREENSHOT_GESTURE)
}

/**
 * Key codes sent through the `Custom` option in gestures
 */
enum class CustomKeyCodes(val keyCode: String) {
    DoubleTapLeft("0x10001"),
    DoubleTapCenter("0x10002"),
    DoubleTapRight("0x10003"),
    MediaPrevious("0x10004"),
    MediaPlay("0x10005"),
    MediaNext("0x10006"),
}

enum class Decoder(val title: String, val value: String) {
    AutoCopy("Auto", "auto-copy"),
    Auto("Auto", "auto"),
    SW("SW", "no"),
    HW("HW", "mediacodec-copy"),
    HWPlus("HW+", "mediacodec"),
    ;

    companion object {
        fun getDecoderFromValue(value: String): Decoder {
            return entries.first { it.value == value }
        }
    }
}

enum class Debanding(val stringRes: StringResource) {
    None(AMMR.strings.player_sheets_deband_none),
    CPU(AMMR.strings.player_sheets_deband_cpu),
    GPU(AMMR.strings.player_sheets_deband_gpu),
}

enum class VideoFilters(
    val titleRes: StringResource,
    val preference: (DecoderPreferences) -> Preference<Int>,
    val mpvProperty: String,
) {
    BRIGHTNESS(
        AYMR.strings.player_sheets_filters_brightness,
        { it.brightnessFilter },
        "brightness",
    ),
    SATURATION(
        AYMR.strings.player_sheets_filters_Saturation,
        { it.saturationFilter },
        "saturation",
    ),
    CONTRAST(
        AYMR.strings.player_sheets_filters_contrast,
        { it.contrastFilter },
        "contrast",
    ),
    GAMMA(
        AYMR.strings.player_sheets_filters_gamma,
        { it.gammaFilter },
        "gamma",
    ),
    HUE(
        AYMR.strings.player_sheets_filters_hue,
        { it.hueFilter },
        "hue",
    ),
}

enum class DebandSettings(
    val stringRes: StringResource,
    val preference: (DecoderPreferences) -> Preference<Int>,
    val mpvProperty: String,
    val start: Int,
    val end: Int,
) {
    Iterations(
        AMMR.strings.player_sheets_deband_iterations,
        { it.debandIterations },
        "deband-iterations",
        0,
        16,
    ),
    Threshold(
        AMMR.strings.player_sheets_deband_threshold,
        { it.debandThreshold },
        "deband-threshold",
        0,
        200,
    ),
    Range(
        AMMR.strings.player_sheets_deband_range,
        { it.debandRange },
        "deband-range",
        1,
        64,
    ),
    Grain(
        AMMR.strings.player_sheets_deband_grain,
        { it.debandGrain },
        "deband-grain",
        0,
        200,
    ),
}

enum class AudioChannels(val titleRes: StringResource, val property: String, val value: String) {
    Auto(AYMR.strings.pref_player_audio_channels_auto, "audio-channels", "auto-safe"),
    AutoSafe(AYMR.strings.pref_player_audio_channels_auto_safe, "audio-channels", "auto"),
    Mono(AYMR.strings.pref_player_audio_channels_mono, "audio-channels", "mono"),
    Stereo(AYMR.strings.pref_player_audio_channels_stereo, "audio-channels", "stereo"),
    ReverseStereo(AYMR.strings.pref_player_audio_channels_reverse_stereo, "af", "pan=[stereo|c0=c1|c1=c0]"),
}

enum class SubtitleJustification(
    val value: String,
) {
    Left("left"),
    Center("center"),
    Right("right"),
    Auto("auto"),
    ;

    companion object {
        fun byValue(value: String): SubtitleJustification {
            return when (value) {
                "left" -> Left
                "center" -> Center
                "right" -> Right
                else -> Auto
            }
        }
    }
}

enum class SubtitleAssOverride(
    val value: String,
    val titleRes: StringResource,
) {
    No("no", AMMR.strings.player_sheets_subtitles_ass_no),
    Yes("yes", AMMR.strings.player_sheets_subtitles_ass_yes),
    Scale("scale", AMMR.strings.player_sheets_subtitles_ass_scale),
    Force("force", AMMR.strings.player_sheets_subtitles_ass_force),
    Strip("strip", AMMR.strings.player_sheets_subtitles_ass_strip),
    ;

    companion object {
        fun byValue(value: String): SubtitleAssOverride {
            return when (value) {
                "strip" -> Strip
                "force" -> Force
                "scale" -> Scale
                "yes" -> Yes
                else -> No
            }
        }
    }
}

enum class SubtitlesBorderStyle(
    val value: String,
    val titleRes: StringResource,
) {
    OutlineAndShadow("outline-and-shadow", AYMR.strings.player_sheets_subtitles_border_style_outline_and_shadow),
    OpaqueBox("opaque-box", AYMR.strings.player_sheets_subtitles_border_style_opaque_box),
    BackgroundBox("background-box", AYMR.strings.player_sheets_subtitles_border_style_background_box),
    ;

    companion object {
        fun byValue(value: String): SubtitlesBorderStyle {
            return when (value) {
                "outline-and-shadow" -> OutlineAndShadow
                "opaque-box" -> OpaqueBox
                "background-box" -> BackgroundBox
                else -> throw IllegalArgumentException("Unsupported border style: $value")
            }
        }
    }
}

// AM (BOTTOM_PLAYER_BUTTONS) -->
/**
 * Buttons that could be shown in the customizable row along the bottom of the player.
 *
 * AM (CONTROL_BINDINGS): superseded by [ControlAction], which covers these alongside
 * everything else a control can be bound to. Kept only so a stored `pref_bottom_player_buttons`
 * written before the change still parses while the Bottom region's starting layout is
 * derived from it.
 */
enum class BottomPlayerButton(val stringRes: StringResource) {
    Lock(AYMR.strings.pref_bottom_button_lock),
    Rotation(AYMR.strings.pref_bottom_button_rotation),
    Speed(AYMR.strings.pref_bottom_button_speed),
    Chapters(AYMR.strings.pref_bottom_button_chapters),
    PictureInPicture(AYMR.strings.pref_bottom_button_pip),
    AspectRatio(AYMR.strings.pref_bottom_button_aspect_ratio),
    Screenshot(AYMR.strings.pref_bottom_button_screenshot),
    // AM (CAST) -->
    Cast(AMMR.strings.pref_cast),
    // <-- AM (CAST)
}
// <-- AM (BOTTOM_PLAYER_BUTTONS)

// AM (ADAPTIVE_QUALITY) -->
/**
 * The quality a video is played at unless the source overrides it.
 *
 * One preference with adaptation as one of its values, rather than a quality
 * that is implicitly "whatever the source picked" plus a switch that turns
 * adaptation on beside it. Those were two settings for one decision, and
 * between them they could not express the ordinary wish of wanting 720p.
 *
 * [targetHeight] is the frame height this asks for, and null is adaptation -
 * the one value that is not a target, because the whole point of it is that no
 * single rendition is the answer for the length of an episode. A target is a
 * wish rather than a demand: the nearest rendition at or below it is what a
 * source that does not offer it exactly resolves to, and the lowest it has
 * where everything it offers is higher.
 */
enum class VideoQuality(val targetHeight: Int?) {
    ADAPTIVE(null),
    UHD(2160),
    QHD(1440),
    FHD(1080),
    HD(720),
    SD(480),
    LOW(360),
}
// <-- AM (ADAPTIVE_QUALITY)

// AM (PLAYBACK_QUEUE) -->
/** When the playback queue empties itself - see PlayerPreferences.queueCleaning. */
enum class QueueCleaning {
    /**
     * Emptied when the app is next started fresh: the process is gone, the
     * playback notification with it, so nothing is mid-session and the queue
     * the user left behind is stale.
     */
    CLEAR_ON_CLOSE,

    /**
     * Emptied when an episode is picked from an entry, which starts a new
     * queue from that entry. Navigating within the player's own playlist is
     * not a pick - that is moving through the queue, not replacing it.
     */
    CLEAR_ON_EPISODE_SELECTION,

    /** Never emptied on its own. */
    KEEP,
}
// <-- AM (PLAYBACK_QUEUE)
