package animiru.domain.player.service

import animiru.domain.player.model.BottomPlayerButton
import animiru.domain.player.model.ControlAction
import animiru.domain.player.model.ControlAnchor
import animiru.domain.player.model.ControlBinding
import animiru.domain.player.model.ControlInput
import animiru.domain.player.model.ControlLayout
import animiru.domain.player.model.ControlLayoutRecord
import animiru.domain.player.model.ControlRegion
import animiru.domain.player.model.ControlSurface
import animiru.domain.player.model.CustomKeyCodes
import animiru.domain.player.model.SingleActionGesture
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum
import tachiyomi.core.common.preference.getEnumSlots
import tachiyomi.domain.custombutton.model.CustomButton
import tachiyomi.domain.custombutton.repository.CustomButtonRepository

// AM (CONTROL_BINDINGS) -->

/**
 * Per-surface control bindings.
 *
 * One record per [ControlSurface] rather than one preference per binding: the old
 * scheme needed a new key, a new field and a new settings row for every slot added,
 * which doesn't survive user-orderable regions.
 *
 * Button options are shared by action identity. A one-time migration seeds them from
 * the current layout so existing installs retain their customized secondary actions.
 */
@Inject
@SingleIn(AppScope::class)
class ControlBindingPreferences(
    private val preferenceStore: PreferenceStore,
    private val customButtonRepository: CustomButtonRepository,
) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val rawLayouts = mutableMapOf<ControlSurface, Preference<ControlLayout>>()
    private val layouts = mutableMapOf<ControlSurface, Preference<ControlLayout>>()
    private val optionsMigrated by lazy {
        preferenceStore.getBoolean("pref_control_button_options_migrated", false)
    }

    // AM (SCROLLER_CONTROLS_SURFACE): the scroller's rows arrived after this
    // surface did - it was stored for the feed's gestures with no regions at
    // all - so every install has a layout for it that predates having any
    // controls. Without this the rows ship empty for everyone who has ever
    // opened the feed.
    //
    // AM (A_A_SEED_IS_NOT_A_ONE_SHOT): a revision rather than a flag, so a
    // correction to the seed reaches a row that is still the seed. The key is
    // new because the flag it replaces recorded only that seeding had happened
    // and not what was laid down, which is the thing a later build has to know.
    private val scrollerSeedRevision by lazy {
        preferenceStore.getInt("pref_control_scroller_seed_revision", 0)
    }

    private companion object {
        /**
         * AM (A_A_SEED_IS_NOT_A_ONE_SHOT): bump this whenever [scrollerRegion]'s
         * current rows change, and leave the revision it replaces behind in that
         * function - an install still holding it is an install the correction is
         * meant for, and the old rows are how it is recognised.
         */
        const val SCROLLER_SEED_REVISION = 4
    }

    // AM (A_A_LOOP_IS_A_BUTTON_NOT_A_PROPERTY)
    private val loopButtonPlaced by lazy {
        // AM (A_A_A_BLANKED_SLOT_IS_NOT_A_CHOICE): a second key, so this runs
        // once more on this build. The first pass placed the control while the
        // resolution path was still turning it into None, and any layout saved
        // in that window - opening the editor is enough - kept the blank.
        // Those users are not people who removed it; they are people who never
        // had it.
        preferenceStore.getBoolean("pref_control_loop_button_placed_v2", false)
    }
    private val storedButtonOptions by lazy {
        preferenceStore.getObjectFromString(
            key = "pref_control_button_options",
            defaultValue = emptyMap<ControlAction, ControlBinding>(),
            serializer = { options ->
                json.encodeToString(
                    options.mapKeys { (action, _) -> action.key }.mapValues { (_, binding) ->
                        ControlLayoutRecord.BindingRecord(
                            tap = binding.tap.key,
                            doubleTap = binding.doubleTap?.key,
                            longPress = binding.longPress?.key,
                        )
                    },
                )
            },
            deserializer = { stored ->
                runCatching {
                    json.decodeFromString<Map<String, ControlLayoutRecord.BindingRecord>>(stored)
                        .mapNotNull { (key, record) ->
                            ControlAction.fromKey(key)?.let { it to record.toBinding() }
                        }.toMap()
                }.getOrDefault(emptyMap())
            },
        )
    }

    @Synchronized
    private fun rawLayout(surface: ControlSurface): Preference<ControlLayout> = rawLayouts.getOrPut(surface) {
        preferenceStore.getObjectFromString(
            key = "pref_control_layout_${surface.key}",
            defaultValue = legacyLayout(surface),
            serializer = { json.encodeToString(ControlLayoutRecord.from(it)) },
            deserializer = { stored ->
                runCatching { json.decodeFromString<ControlLayoutRecord>(stored).toLayout().withoutFixedRegionControls() }
                    .getOrElse { legacyLayout(surface) }
            },
        )
    }

    @Synchronized
    fun layout(surface: ControlSurface): Preference<ControlLayout> = layouts.getOrPut(surface) {
        LayoutPreference(rawLayout(surface))
    }

    /** Shared tap, double-tap and hold behavior, keyed by the button placed in a slot. */
    fun buttonOptions(): Preference<Map<ControlAction, ControlBinding>> = ButtonOptionsPreference()

    // AM (A_A_LOOP_IS_A_BUTTON_NOT_A_PROPERTY) -->
    /**
     * Puts the loop control on the player's top bar once, for a layout stored
     * before the control existed.
     *
     * A new entry in the defaults only reaches an install that has no stored
     * layout yet, and every existing one has had its layout written since
     * first launch - so without this the control ships and nobody has it until
     * they go looking in the editor for a button they have no reason to know
     * about.
     *
     * Once, and recorded, so removing it afterwards sticks. Skipped where the
     * action is already bound somewhere, and where the bar is already at its
     * cap, since silently dropping one of the user's own buttons to make room
     * would be worse than not placing it.
     */
    @Synchronized
    private fun ensureLoopButtonPlaced() {
        if (loopButtonPlaced.get()) return
        loopButtonPlaced.set(true)

        val source = rawLayout(ControlSurface.Player)
        val layout = source.get()
        val alreadyBound = layout.regions.values.flatten().any { entry ->
            entry.tap == ControlAction.ToggleLoop || entry.button == ControlAction.ToggleLoop
        }
        if (alreadyBound) return

        val topBar = layout.regions[ControlRegion.TopBar].orEmpty()
        if (topBar.size >= ControlRegion.TopBar.hardCap) return
        val autoPlayIndex = topBar.indexOfFirst { it.tap == ControlAction.ToggleAutoPlay }
        val at = if (autoPlayIndex >= 0) autoPlayIndex + 1 else topBar.size
        val placed = topBar.toMutableList().apply { add(at, ControlBinding(tap = ControlAction.ToggleLoop)) }
        source.set(layout.withEntries(ControlRegion.TopBar, placed))
    }
    // <-- AM (A_A_LOOP_IS_A_BUTTON_NOT_A_PROPERTY)

    // AM (SCROLLER_CONTROLS_SURFACE) -->
    /**
     * Brings the scroller's rows up to the current seed.
     *
     * AM (A_A_SEED_IS_NOT_A_ONE_SHOT): the first version of this ran once
     * against "has this surface any entries at all", and recorded that it had
     * run. Everything the seed was corrected to afterwards - the rotation
     * button, the position-for-position grid, which side mute sits on, the
     * media buttons - was therefore written into a function no install that
     * had ever opened the feed would read again. Three builds changed the seed
     * and changed nothing on a device, because a seed that can only be laid
     * down once is not a default, it is a migration that already happened.
     *
     * So the seed is revised instead. The revision a surface was seeded at is
     * stored, and a stored revision below the current one is brought forward
     * where the rows still hold a seed - any of the seeds this app has ever
     * written, since the one-shot it replaces recorded no revision to compare
     * against. Rows that match none of them are somebody's own arrangement and
     * are left exactly as they are.
     */
    @Synchronized
    private fun ensureScrollerSeeded() {
        if (scrollerSeedRevision.get() >= SCROLLER_SEED_REVISION) return
        scrollerSeedRevision.set(SCROLLER_SEED_REVISION)

        val source = rawLayout(ControlSurface.Scroller)
        val stored = source.get()
        val isUnseeded = stored.regions.values.all { it.isEmpty() }
        val holdsASeed = (1..SCROLLER_SEED_REVISION).any { revision ->
            ControlRegion.entries.all { region ->
                stored.entries(region).slotIdentities() ==
                    scrollerRegion(region, revision).slotIdentities()
            }
        }
        if (!isUnseeded && !holdsASeed) return

        val seeded = ControlRegion.entries.fold(stored) { layout, region ->
            layout.withEntries(region, scrollerRegion(region, SCROLLER_SEED_REVISION))
        }
        source.set(seeded)
    }

    /**
     * AM (A_A_A_SAVED_IS_NOT_ARRANGED): what each slot of a row IS, which is the
     * only part of it that says whether the row is still a seed.
     *
     * A stored layout is not written in the same vocabulary the seeds are.
     * Saving any slot - a reorder, a pick in the editor, anything that reaches
     * EntriesPreference.set - reads the layout back through applyButtonOptions
     * and writes THAT, so every native default returns to the store as the
     * CustomButton holding its Lua row's id, with its double tap and long press
     * taken from the row's Lua rather than from the seed. Nothing is wrong with
     * the stored layout; resolution is idempotent, so it keeps working. But a
     * seed check comparing stored bindings to seeded ones compares the two
     * vocabularies and concludes the row was arranged - which is why a row
     * nobody had touched could not be corrected, and why the loop button needed
     * a second key to be placed at all.
     *
     * So the comparison is on the slots' identities: the order of the row and
     * what sits in each position, asked of the model. The per-input bindings
     * are the Lua row's business and vary without the row having been arranged.
     */
    private fun List<ControlBinding>.slotIdentities(): List<ControlAction> =
        map { ControlAction.identity(it.button ?: it.tap) }

    /**
     * One region of the scroller's seed, at a given revision.
     *
     * The earlier revisions are kept because [ensureScrollerSeeded] has to
     * recognise them: a row holding one of them is a row nobody has touched,
     * and telling that apart from an arrangement is the whole of what makes a
     * later correction safe to apply.
     */
    private fun scrollerRegion(region: ControlRegion, revision: Int): List<ControlBinding> = when (revision) {
        // The rows as first shipped: two controls, no grid, no media buttons.
        1 -> when (region) {
            ControlRegion.TopBar -> listOf(
                ControlBinding(tap = ControlAction.ToggleLoop),
                ControlBinding(tap = ControlAction.VideoQuality, longPress = ControlAction.VideoQuality),
            )
            ControlRegion.Middle -> emptyList()
            ControlRegion.Bottom -> listOf(
                ControlBinding(tap = ControlAction.Mute),
                ControlBinding(tap = ControlAction.AspectRatio),
            )
        }
        // Position for position with the player, mute still in aspect ratio's slot.
        2 -> when (region) {
            ControlRegion.TopBar -> scrollerRegion(region, 3)
            ControlRegion.Middle -> emptyList()
            ControlRegion.Bottom -> listOf(
                ControlAction.None,
                ControlAction.CycleRotation,
                ControlAction.None,
                ControlAction.None,
                ControlAction.None,
                ControlAction.Mute,
            ).map { ControlBinding(tap = it) }
        }
        3 -> when (region) {
            // Position for position with the player's rows, blanks where a card
            // cannot answer the control that sits there. A row drops a blank to
            // zero width unless it is being edited, so what a viewer sees is only
            // the controls that work - and what someone arranging these rows sees
            // is the same grid as the player's, with the gaps where the player's
            // own controls are.
            ControlRegion.TopBar -> listOf(
                // Auto-play's place, blank until revision 4.
                ControlBinding(tap = ControlAction.None),
                // AM (A_A_LOOP_IS_A_BUTTON_NOT_A_PROPERTY): a clip looping is
                // the feed's whole idea of what happens when one runs out.
                ControlBinding(tap = ControlAction.ToggleLoop),
                // Subtitle and audio tracks: one clip, one of each.
                ControlBinding(tap = ControlAction.None),
                ControlBinding(tap = ControlAction.None),
                ControlBinding(
                    tap = ControlAction.VideoQuality,
                    longPress = ControlAction.VideoQuality,
                ),
            )
            // AM (A_A_SEED_IS_NOT_A_ONE_SHOT): the feed steps between cards, and
            // the dispatcher has always turned these two into that step - this
            // surface simply never had them bound, so there was nothing to
            // dispatch. No source step on the double tap: a card has one source.
            ControlRegion.Middle -> listOf(
                ControlBinding(tap = ControlAction.PreviousEpisode),
                ControlBinding(tap = ControlAction.NextEpisode),
            )
            ControlRegion.Bottom -> listOf(
                // AM (SCROLLER_MUTE): a card starts muted, so this is the one
                // control the feed has always needed and the player never did.
                //
                // AM (A_A_SIDE_IS_NOT_AN_INDEX): the row splits by index parity -
                // even to the left half, odd to the right, the right half counting
                // outward from the centre - so these two indices are the two ends
                // of the row, and mute is asked for on the right one.
                //
                // That costs rotation its position-for-position slot: its own is
                // index 1, which is the side mute is wanted on, and the two cannot
                // both be odd. The grid holds for the row's length and for every
                // blank; where it conflicts with which side a control sits on, the
                // side wins, because the side is the thing a thumb reaches for.
                ControlBinding(tap = ControlAction.CycleRotation),
                ControlBinding(tap = ControlAction.Mute),
                // Speed, chapters, picture-in-picture and aspect ratio: a
                // session's, or a ratio a card was given.
                ControlBinding(tap = ControlAction.None),
                ControlBinding(tap = ControlAction.None),
                ControlBinding(tap = ControlAction.None),
                ControlBinding(tap = ControlAction.None),
            )
        }
        // AM (A_FEED_CAN_MOVE_ON): auto-play in its own place - an expanded
        // card is followed by the next one in the feed.
        else -> when (region) {
            ControlRegion.TopBar ->
                listOf(ControlBinding(tap = ControlAction.ToggleAutoPlay)) + scrollerRegion(region, 3).drop(1)
            ControlRegion.Middle, ControlRegion.Bottom -> scrollerRegion(region, 3)
        }
    }
    // <-- AM (SCROLLER_CONTROLS_SURFACE)

    @Synchronized
    private fun ensureButtonOptionsMigrated() {
        if (optionsMigrated.get()) return

        val options = defaultButtonOptions().toMutableMap()
        val seen = mutableSetOf<ControlAction>()
        rawLayout(ControlSurface.Player).get().regions.values.flatten().forEach { entry ->
            val button = entry.button ?: entry.tap
            if (button != ControlAction.None && seen.add(button)) {
                options[button] = ControlBinding(
                    tap = button,
                    doubleTap = entry.doubleTap,
                    longPress = entry.longPress,
                )
            }
        }
        storedButtonOptions.set(options)
        optionsMigrated.set(true)
    }

    private fun applyButtonOptions(
        layout: ControlLayout,
        options: Map<ControlAction, ControlBinding>,
        customButtons: List<CustomButton> = emptyList(),
        resolveNativeButtons: Boolean = false,
    ): ControlLayout {
        val customBindings = customButtons.associate { button ->
            val identity = ControlAction.CustomButton(button.id, icon = button.icon)
            identity to ControlBinding(
                tap = identity,
                doubleTap = ControlAction.CustomButton(button.id, ControlInput.DoubleTap, button.icon)
                    .takeIf { button.doubleTapContent.isNotBlank() },
                longPress = ControlAction.CustomButton(button.id, ControlInput.LongPress, button.icon)
                    .takeIf { button.longPressContent.isNotBlank() },
                button = identity,
            )
        }
        return layout.copy(
            regions = layout.regions.mapValues { (_, entries) ->
                entries.map { entry ->
                    val originalButton = entry.button ?: entry.tap
                    val nativeButtonId = ControlAction.nativeButtonId(originalButton)
                        .takeIf { resolveNativeButtons }
                    val originalCustomId = (originalButton as? ControlAction.CustomButton)?.id
                    val customId = nativeButtonId ?: originalCustomId
                    val customButton = customButtons.firstOrNull { it.id == customId }
                    val button = if (customId != null) {
                        ControlAction.CustomButton(customId, icon = customButton?.icon)
                    } else {
                        originalButton
                    }
                    val option = if (customId != null) customBindings[button] else options[button]
                    when {
                        option != null -> entry.copy(
                            tap = option.tap,
                            doubleTap = option.doubleTap,
                            longPress = option.longPress,
                            button = button,
                        )
                        // A deleted seeded button must not silently fall back to its old
                        // native action. Keep its stable identity so restoring/recreating
                        // the row can resolve the slot again.
                        nativeButtonId != null -> entry.copy(
                            tap = ControlAction.None,
                            doubleTap = null,
                            longPress = null,
                            button = button,
                        )
                        else -> entry
                    }
                }
            },
        )
    }

    private inner class LayoutPreference(
        private val source: Preference<ControlLayout>,
    ) : Preference<ControlLayout> {
        override fun key(): String = source.key()

        override fun get(): ControlLayout {
            ensureButtonOptionsMigrated()
            // AM (A_A_LOOP_IS_A_BUTTON_NOT_A_PROPERTY)
            ensureLoopButtonPlaced()
            // AM (SCROLLER_CONTROLS_SURFACE)
            ensureScrollerSeeded()
            return applyButtonOptions(source.get(), storedButtonOptions.get())
        }

        override fun set(value: ControlLayout) = source.set(value)

        override fun isSet(): Boolean = source.isSet()

        override fun delete() = source.delete()

        override fun defaultValue(): ControlLayout = applyButtonOptions(
            source.defaultValue(),
            defaultButtonOptions(),
        )

        override fun changes(): Flow<ControlLayout> = combine(
            source.changes(),
            storedButtonOptions.changes(),
            customButtonRepository.subscribeAll(),
        ) { layout, options, customButtons ->
            applyButtonOptions(layout, options, customButtons, resolveNativeButtons = true)
        }

        override fun stateIn(scope: CoroutineScope): StateFlow<ControlLayout> =
            changes().stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, get())
    }

    private inner class ButtonOptionsPreference : Preference<Map<ControlAction, ControlBinding>> {
        override fun key(): String = storedButtonOptions.key()

        override fun get(): Map<ControlAction, ControlBinding> {
            ensureButtonOptionsMigrated()
            return defaultButtonOptions() + storedButtonOptions.get()
        }

        override fun set(value: Map<ControlAction, ControlBinding>) {
            storedButtonOptions.set(value)
            optionsMigrated.set(true)
        }

        override fun isSet(): Boolean = storedButtonOptions.isSet()

        override fun delete() {
            storedButtonOptions.delete()
            optionsMigrated.set(true)
        }

        override fun defaultValue(): Map<ControlAction, ControlBinding> = defaultButtonOptions()

        override fun changes(): Flow<Map<ControlAction, ControlBinding>> = storedButtonOptions.changes()
            .map { defaultButtonOptions() + it }

        override fun stateIn(scope: CoroutineScope): StateFlow<Map<ControlAction, ControlBinding>> =
            changes().stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, get())
    }

    /**
     * A view of one binding within a surface's layout, so a settings row can read and
     * write a single action without knowing the record it lives in.
     */
    fun action(
        surface: ControlSurface,
        anchor: ControlAnchor,
        input: ControlInput,
    ): Preference<ControlAction> = ActionPreference(layout(surface), anchor, input)

    /** A view of one region's ordered entries, for the editor and the settings dialog. */
    fun entries(
        surface: ControlSurface,
        region: ControlRegion,
    ): Preference<List<ControlBinding>> = EntriesPreference(layout(surface), region)

    private class EntriesPreference(
        private val source: Preference<ControlLayout>,
        private val region: ControlRegion,
    ) : Preference<List<ControlBinding>> {

        override fun key(): String = "${source.key()}.${region.key}"

        override fun get(): List<ControlBinding> = source.get().entries(region)

        override fun set(value: List<ControlBinding>) {
            source.set(source.get().withEntries(region, value.withoutFixedControls(region)))
        }

        override fun isSet(): Boolean = source.isSet()

        override fun delete() {
            source.set(source.get().withEntries(region, emptyList()))
        }

        override fun defaultValue(): List<ControlBinding> = source.defaultValue().entries(region)

        override fun changes(): Flow<List<ControlBinding>> = source.changes().map { it.entries(region) }

        override fun stateIn(scope: CoroutineScope): StateFlow<List<ControlBinding>> =
            changes().stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, get())
    }

    private class ActionPreference(
        private val source: Preference<ControlLayout>,
        private val anchor: ControlAnchor,
        private val input: ControlInput,
    ) : Preference<ControlAction> {

        override fun key(): String = "${source.key()}.${anchor.key}.${input.key}"

        override fun get(): ControlAction = source.get().action(anchor, input)

        override fun set(value: ControlAction) {
            source.set(source.get().withAction(anchor, input, value))
        }

        override fun isSet(): Boolean = source.isSet()

        override fun delete() {
            source.set(source.get().withAction(anchor, input, null))
        }

        override fun defaultValue(): ControlAction = source.defaultValue().action(anchor, input)

        override fun changes(): Flow<ControlAction> = source.changes().map { it.action(anchor, input) }

        override fun stateIn(scope: CoroutineScope): StateFlow<ControlAction> =
            changes().stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, get())
    }

    /**
     * The layout implied by the pre-[ControlBindingPreferences] keys.
     *
     * Direction is resolved here rather than at dispatch: the old `Seek` and `Switch`
     * meant backward on the left and forward on the right, which is knowledge the slot
     * used to carry and the action now does.
     */
    private fun legacyLayout(surface: ControlSurface): ControlLayout {
        if (surface == ControlSurface.DummyPip) return ControlLayout()

        fun legacy(key: String, default: SingleActionGesture) =
            preferenceStore.getEnum(key, default).get()

        val left = legacy("pref_left_double_tap", SingleActionGesture.Seek)
        val center = legacy("pref_center_double_tap", SingleActionGesture.PlayPause)
        val right = legacy("pref_right_double_tap", SingleActionGesture.Seek)
        val longPress = legacy("pref_long_press", SingleActionGesture.Screenshot)

        var layout = ControlLayout()
            .withAction(
                ControlAnchor.ScreenLeft,
                ControlInput.DoubleTap,
                left.toAction(CustomKeyCodes.DoubleTapLeft, forward = false),
            )
            .withAction(
                ControlAnchor.ScreenCenter,
                ControlInput.DoubleTap,
                center.toAction(CustomKeyCodes.DoubleTapCenter, forward = null),
            )
            .withAction(
                ControlAnchor.ScreenRight,
                ControlInput.DoubleTap,
                right.toAction(CustomKeyCodes.DoubleTapRight, forward = true),
            )
            .withAction(
                ControlAnchor.ScreenCenter,
                ControlInput.LongPress,
                // The old long press ran the primary custom button rather than sending a
                // keypress, so Custom maps to the button and not to a CustomKey.
                when (longPress) {
                    SingleActionGesture.Custom -> ControlAction.PrimaryCustomButton
                    else -> longPress.toAction(null, forward = null)
                },
            )

        if (surface == ControlSurface.Player) {
            // An empty legacy position becomes an entry bound to None rather than being
            // compacted away: the old row spaced its halves by index, so dropping the gap
            // would silently move everyone's buttons.
            val bottom = preferenceStore
                .getEnumSlots(
                    "pref_bottom_player_buttons",
                    // AM (ROTATION_IS_THREE_STATES): rotation absorbed lock's slot.
                    // Rotation cycles auto/landscape/portrait, and the touch lock
                    // rides the long press of rotation's own row - a slot's own
                    // longPress is replaced by its row's when the layout resolves,
                    // so the row is the only place that binding can live.
                    listOf(
                        BottomPlayerButton.Rotation,
                        BottomPlayerButton.Speed,
                        BottomPlayerButton.Chapters,
                        BottomPlayerButton.PictureInPicture,
                        BottomPlayerButton.AspectRatio,
                    ),
                )
                .get()
                .map { ControlBinding(tap = it.toAction()) }

            layout = layout.withEntries(ControlRegion.Bottom, bottom)

            val previousAction = legacy("pref_media_previous", SingleActionGesture.Switch)
                .toAction(CustomKeyCodes.MediaPrevious, forward = false)
            val playPauseAction = legacy("pref_media_playpause", SingleActionGesture.PlayPause)
                .toAction(CustomKeyCodes.MediaPlay, forward = null)
            val nextAction = legacy("pref_media_next", SingleActionGesture.Switch)
                .toAction(CustomKeyCodes.MediaNext, forward = true)

            // Play/pause is a fixed centre control, not a stored reorderable position.
            layout = layout.withEntries(
                ControlRegion.Middle,
                listOf(
                    ControlBinding(
                        tap = previousAction,
                        doubleTap = ControlAction.PreviousSource,
                    ),
                    ControlBinding(
                        tap = nextAction,
                        doubleTap = ControlAction.NextSource,
                    ),
                ),
            )

            // The top bar's cluster, in the order it was hard-coded in. The secondary
            // gestures that used to be built into each button are explicit bindings
            // now, so a slot has one answer for what it does rather than two.
            layout = layout.withEntries(
                ControlRegion.TopBar,
                listOf(
                    ControlBinding(tap = ControlAction.ToggleAutoPlay),
                    // AM (A_A_LOOP_IS_A_BUTTON_NOT_A_PROPERTY): beside auto-play,
                    // the other question about what happens when playback runs out.
                    ControlBinding(tap = ControlAction.ToggleLoop),
                    ControlBinding(
                        tap = ControlAction.SubtitleTracks,
                        longPress = ControlAction.SubtitleSettings,
                    ),
                    ControlBinding(
                        tap = ControlAction.AudioTracks,
                        longPress = ControlAction.AudioDelay,
                    ),
                    ControlBinding(
                        tap = ControlAction.VideoQuality,
                        longPress = ControlAction.VideoQuality,
                    ),
                ),
            )

            // The session's own three buttons. Same starting actions as the row's, but
            // a separate record: a lock screen is not the player, and the two stop
            // being the same thing the moment either is edited.
            layout = layout
                .withAction(ControlAnchor.MediaPrevious, ControlInput.Tap, previousAction)
                .withAction(ControlAnchor.MediaPlayPause, ControlInput.Tap, playPauseAction)
                .withAction(ControlAnchor.MediaNext, ControlInput.Tap, nextAction)
        }

        // AM (SCROLLER_CONTROLS_SURFACE) -->
        // The expanded card's rows, which are its own rather than the player's.
        //
        // This surface existed for the feed's gestures and had no regions, so an
        // expanded card drew the PLAYER's rows - and then every control in them
        // that a card cannot answer had to be explained away one at a time:
        // track sheets with no tracks behind them, an auto-play switch for a
        // session that does not exist, an overflow with nothing in it. A layout
        // is the thing that says which controls a surface has. These are the
        // ones a card can answer, and nothing else is bound, so nothing else
        // needs a reason.
        //
        // Not seeded from any legacy key: there was no earlier version of this
        // row to inherit from. The rows themselves are [scrollerRegion], which
        // is also what an install already holding an earlier seed is brought up
        // to - see [ensureScrollerSeeded].
        if (surface == ControlSurface.Scroller) {
            layout = ControlRegion.entries.fold(layout) { result, region ->
                result.withEntries(region, scrollerRegion(region, SCROLLER_SEED_REVISION))
            }
        }
        // <-- AM (SCROLLER_CONTROLS_SURFACE)

        return layout
    }

    private fun BottomPlayerButton?.toAction(): ControlAction = when (this) {
        null -> ControlAction.None
        BottomPlayerButton.Lock -> ControlAction.Lock
        BottomPlayerButton.Rotation -> ControlAction.CycleRotation
        BottomPlayerButton.Speed -> ControlAction.PlaybackSpeed
        BottomPlayerButton.Chapters -> ControlAction.Chapters
        BottomPlayerButton.PictureInPicture -> ControlAction.PictureInPicture
        BottomPlayerButton.AspectRatio -> ControlAction.AspectRatio
        BottomPlayerButton.Screenshot -> ControlAction.Screenshot
        BottomPlayerButton.Cast -> ControlAction.Cast
    }

    /**
     * [forward] is the direction the slot used to imply: null for a centre slot, where
     * the old handlers did nothing at all for Seek and Switch.
     */
    private fun SingleActionGesture.toAction(
        customKey: CustomKeyCodes?,
        forward: Boolean?,
    ): ControlAction = when (this) {
        SingleActionGesture.None -> ControlAction.None
        SingleActionGesture.PlayPause -> ControlAction.PlayPause
        SingleActionGesture.Screenshot -> ControlAction.Screenshot
        SingleActionGesture.Seek -> when (forward) {
            true -> ControlAction.SeekForward
            false -> ControlAction.SeekBackward
            null -> ControlAction.None
        }
        SingleActionGesture.Switch -> when (forward) {
            true -> ControlAction.NextEpisode
            false -> ControlAction.PreviousEpisode
            null -> ControlAction.None
        }
        SingleActionGesture.Custom -> customKey
            ?.let { ControlAction.CustomKey(it.keyCode) }
            ?: ControlAction.None
    }
}

private fun defaultButtonOptions(): Map<ControlAction, ControlBinding> = ControlAction.selectable
    .filterNot { it == ControlAction.None }
    .associateWith { action ->
        ControlBinding(
            tap = action,
            doubleTap = when (action) {
                ControlAction.PreviousEpisode -> ControlAction.PreviousSource
                ControlAction.NextEpisode -> ControlAction.NextSource
                else -> null
            },
            longPress = when (action) {
                // AM (HOLD_PIP_FOR_AUTO_PIP)
                ControlAction.PictureInPicture -> ControlAction.ToggleAutoPip
                ControlAction.SubtitleTracks -> ControlAction.SubtitleSettings
                ControlAction.AudioTracks -> ControlAction.AudioDelay
                ControlAction.VideoQuality -> ControlAction.VideoQuality
                else -> null
            },
        )
    }

private fun ControlLayout.withoutFixedRegionControls(): ControlLayout =
    ControlRegion.entries.fold(this) { result, region ->
        result.withEntries(region, result.entries(region).withoutFixedControls(region))
    }

private fun List<ControlBinding>.withoutFixedControls(region: ControlRegion) = filterNot { entry ->
    when (region) {
        ControlRegion.TopBar -> (entry.button ?: entry.tap) == ControlAction.Overflow
        ControlRegion.Middle -> (entry.button ?: entry.tap) == ControlAction.PlayPause
        ControlRegion.Bottom -> false
    }
}
// <-- AM (CONTROL_BINDINGS)
