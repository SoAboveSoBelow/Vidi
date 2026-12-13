package eu.kanade.tachiyomi.ui.player.controls.components.sheets

import animiru.domain.player.model.AudioChannels
import animiru.domain.player.model.Decoder
import animiru.domain.player.service.AdvancedPlayerPreferences
import animiru.domain.player.service.AudioPreferences

// AM (SCROLLER_MORE) -->
/**
 * What the More sheet's settings do, independently of which player is showing it.
 *
 * Every row in that sheet is a property of whatever mpv instance is playing plus,
 * in two cases, a preference to remember it by. None of that is particular to the
 * full player, so when the feed's expanded card got the same sheet the choice was
 * between calling these three sequences again from a second place or naming them
 * once. The player's screen and a card both call these.
 *
 * [setProperty] and [command] are the instance's own - whichever that is.
 */
object MoreSheetSettings {

    /** Hardware decoding, which is mpv's to apply and nothing's to remember. */
    fun applyDecoder(setProperty: (String, String) -> Unit, decoder: Decoder) {
        setProperty("hwdec", decoder.value)
    }

    /**
     * The statistics overlay's page.
     *
     * Toggling the overlay and choosing a page are separate bindings in mpv's
     * stats script, so moving between off and any page has to toggle, and
     * landing on a page has to select it. Doing one without the other leaves the
     * overlay showing the previous page or showing nothing on a page that is
     * meant to be visible.
     */
    fun applyStatisticsPage(
        command: (Array<String>) -> Unit,
        preferences: AdvancedPlayerPreferences,
        current: Int,
        page: Int,
    ) {
        if ((page == 0) xor (current == 0)) {
            command(arrayOf("script-binding", "stats/display-stats-toggle"))
        }
        if (page != 0) command(arrayOf("script-binding", "stats/display-page-$page"))
        preferences.playerStatisticsPage.set(page)
    }

    /**
     * The audio channel layout.
     *
     * Reverse stereo is a filter rather than a layout, so switching into it has
     * to set the layout it rides on and switching out of it has to clear the
     * filter - otherwise the channels change and the swap stays.
     */
    fun applyAudioChannels(
        setProperty: (String, String) -> Unit,
        preferences: AudioPreferences,
        channels: AudioChannels,
    ) {
        preferences.audioChannels.set(channels)
        if (channels == AudioChannels.ReverseStereo) {
            setProperty(AudioChannels.AutoSafe.property, AudioChannels.AutoSafe.value)
        } else {
            setProperty(AudioChannels.ReverseStereo.property, "")
        }
        setProperty(channels.property, channels.value)
    }
}
// <-- AM (SCROLLER_MORE)
