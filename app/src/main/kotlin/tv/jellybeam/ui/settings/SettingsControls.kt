package tv.jellybeam.ui.settings

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.selection.selectable
import tv.jellybeam.TvDesign
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.jellybeam.AccentScheme
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.ui.common.PILL_SHAPE
import tv.jellybeam.ui.common.tvControlLift
import tv.jellybeam.ui.focus.FocusMemory
import tv.jellybeam.ui.focus.focusKey

/** docs/15-focus-and-selection.md §5's shared focus-memory holder, threaded to every row/chip in
 * this package without a per-call-site parameter. Provided once in [SettingsScreen]; `null`
 * outside that provider skips [focusKey] registration.
 */
internal val LocalSettingsFocusMemory = compositionLocalOf<FocusMemory?> { null }

/**
 * The active section's rail row (docs/15-focus-and-selection.md §2): the first chip of a row
 * returns Left here itself, because the pane's spatial search could otherwise pick a control that
 * happens to sit left of it (Discover's Connect) before the pane's own exit applies.
 */
internal val LocalSettingsRailEntry = compositionLocalOf<FocusRequester?> { null }

/** A row's namespace segment (docs/15-focus-and-selection.md §5 key scheme,
 * "<section>/<rowId>"), provided by [ChipFieldRow] so each [SettingsChip] only names its own
 * value (see [combineChipKey]). `null` outside a [ChipFieldRow] means pass the full key through.
 */
internal val LocalSettingsRowKey = compositionLocalOf<String?> { null }

/** One pane row/chip that can carry the pane entry (see [SettingsPaneEntryTarget]). */
internal data class PaneEntryRow(val key: String, val canClaim: Boolean)

/** docs/15-focus-and-selection.md §3: the recorded last-focused row wins if it is composed, else
 * none (a stale key never falls back to a different row); with nothing recorded, the first row
 * that [PaneEntryRow.canClaim] (chips claim only when selected).
 */
internal fun resolvePaneEntryKey(recorded: String?, rows: List<PaneEntryRow>): String? =
    if (recorded != null) recorded.takeIf { r -> rows.any { it.key == r } } else rows.firstOrNull { it.canClaim }?.key

/** docs/15-focus-and-selection.md §3 "Section switch inside Settings": the one row/chip that owns
 * initial focus when the pane's `focusProperties { enter }` fires. One instance per section, so a
 * focus move never invalidates readers: [recordedKey] is read only when `enter` resolves, and each
 * row registers its own requester outside composition.
 */
internal class SettingsPaneEntryTarget(private val recordedKey: () -> String?) {
    private class Slot(val row: PaneEntryRow, val requester: FocusRequester)

    private val slots = LinkedHashMap<String, Slot>()

    fun register(row: PaneEntryRow, requester: FocusRequester) {
        slots[row.key] = Slot(row, requester)
    }

    fun unregister(key: String, requester: FocusRequester) {
        if (slots[key]?.requester === requester) slots.remove(key)
    }

    /** The attached requester `enter` should hand focus to, or null to leave it to the default. */
    fun resolve(): FocusRequester? {
        val key = resolvePaneEntryKey(recordedKey(), slots.values.map { it.row }) ?: return null
        return slots[key]?.requester
    }
}

/** Registers this row/chip as a pane-entry candidate under its own requester, so the pane's
 * `enter` can pick it by key without any composition-time read of the recorded key.
 * [canClaim] gates only the nothing-recorded case (chips claim only when selected). */
@Composable
internal fun Modifier.paneEntry(
    target: SettingsPaneEntryTarget?,
    rowKey: String,
    canClaim: Boolean = true,
    requester: FocusRequester = remember { FocusRequester() },
): Modifier {
    DisposableEffect(target, rowKey, canClaim) {
        target?.register(PaneEntryRow(rowKey, canClaim), requester)
        onDispose { target?.unregister(rowKey, requester) }
    }
    return if (target != null) focusRequester(requester) else this
}

// Static: the target is stable per section, and a section switch recomposes the whole pane anyway.
internal val LocalSettingsPaneEntryKey = staticCompositionLocalOf<SettingsPaneEntryTarget?> { null }

/** docs/15-focus-and-selection.md §2: D-pad entry into a [ChipFieldRow] lands on its selected
 * chip, not the spatially nearest one. [attachedCount] tracks whether any chip currently carries
 * [requester], so an unattached requester is never handed to the focus system.
 */
internal class SettingsSelectedChipTarget {
    val requester = FocusRequester()
    var attachedCount: Int = 0
}

internal val LocalSettingsSelectedChip = compositionLocalOf<SettingsSelectedChipTarget?> { null }

/** §5 key scheme for a chip inside a [ChipFieldRow]: the row's key (from [LocalSettingsRowKey],
 * `null` when none) plus this chip's value segment.
 */
internal fun combineChipKey(rowKey: String?, chipKey: String): String =
    if (rowKey != null) "$rowKey/$chipKey" else chipKey

internal val ROW_HEIGHT = 52.dp
internal val ROW_GAP = TvDesign.RowGap
private val RowShape = RoundedCornerShape(TvDesign.ControlRadius)

// Minimum heights let descriptions grow without moving the row when focus changes.
internal val SETTINGS_ROW_HEIGHT = 72.dp
internal val SETTINGS_CHIP_ROW_HEIGHT = 96.dp

/** docs/27 §4: a description wraps (the row grows) rather than cutting a translation short; French Quality needs three. */
internal const val SETTINGS_DESCRIPTION_MAX_LINES = 3

/** Disabled-row dim, shared by [ToggleRow]'s `enabled` gate and `StillWatchingGroup`'s contextual
 * dim.
 */
internal const val SETTINGS_DISABLED_ALPHA = 0.7f

/** A contextual override dims the row at rest without muting an editable focus target. */
@Composable
internal fun Modifier.settingsContextDimmed(dimmed: Boolean): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.hasFocus }
        .graphicsLayer { alpha = if (dimmed && !focused) SETTINGS_DISABLED_ALPHA else 1f }
}

@Composable
internal fun settingsDescriptionStyle() = settingsDescriptionStyle(JellybeamTheme.Panna2)

internal fun settingsDescriptionStyle(ink: Color) = TextStyle(
    fontFamily = JellybeamTheme.Archivo,
    color = ink,
    fontSize = TvDesign.Caption,
)

/** Selected glass describes state; lifted Panna describes the remote's current target. */
@Composable
internal fun Modifier.settingsControlSurface(isFocused: Boolean, selected: Boolean = false): Modifier {
    val fill = when {
        isFocused -> JellybeamTheme.Panna
        selected -> JellybeamTheme.GlassSelected
        else -> JellybeamTheme.GlassSurface
    }
    return tvControlLift(isFocused, RowShape)
        .background(fill, RowShape)
        .then(if (isFocused) Modifier else Modifier.border(1.dp, JellybeamTheme.GlassBorder, RowShape))
}

/** Whole-row focus/click target: a plain label row, or the shell every other row builds on.
 * [height] is a minimum, [ROW_HEIGHT] by default; [ToggleRow] uses [SETTINGS_ROW_HEIGHT].
 */
@Composable
internal fun RowCard(
    isFocused: Boolean,
    modifier: Modifier = Modifier,
    height: Dp = ROW_HEIGHT,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = height)
            .settingsControlSurface(isFocused)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

// 16sp: matches NavDrawerHost's row-label size, and every other row label on this screen.
@Composable
internal fun rowLabelStyle() = rowLabelStyle(JellybeamTheme.Panna)

internal fun rowLabelStyle(ink: Color) = TextStyle(
    fontFamily = JellybeamTheme.Archivo,
    fontWeight = FontWeight.SemiBold,
    color = ink,
    fontSize = TvDesign.Body,
)

/** A quieter heading for a group of related settings. */
@Composable
internal fun SectionHeader(text: String, modifier: Modifier = Modifier.padding(top = 12.dp, bottom = 2.dp, start = 4.dp)) {
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(
            fontFamily = JellybeamTheme.Archivo,
            fontWeight = FontWeight.SemiBold,
            color = JellybeamTheme.Panna2,
            fontSize = TvDesign.Body,
            letterSpacing = 0.sp,
        ),
    )
}

// -- Toggle switch -----------------------------------------------------------

private val TOGGLE_TRACK_WIDTH = 44.dp
private val TOGGLE_TRACK_HEIGHT = 24.dp
private val TOGGLE_KNOB_SIZE = 18.dp
private val TOGGLE_KNOB_PAD = 3.dp
private const val TOGGLE_ANIM_MS = 150

/** Presentational switch; [ToggleRow] owns the focus and action. */
@Composable
internal fun ToggleSwitch(isOn: Boolean, modifier: Modifier = Modifier) =
    ToggleSwitch(isOn = isOn, focused = false, modifier = modifier)

@Composable
internal fun ToggleSwitch(isOn: Boolean, focused: Boolean, modifier: Modifier = Modifier) {
    val progress by animateFloatAsState(
        targetValue = if (isOn) 1f else 0f,
        animationSpec = tween(TOGGLE_ANIM_MS),
        label = "toggleTrackProgress",
    )
    val knobOffset by animateDpAsState(
        targetValue = if (isOn) TOGGLE_TRACK_WIDTH - TOGGLE_KNOB_SIZE - TOGGLE_KNOB_PAD else TOGGLE_KNOB_PAD,
        animationSpec = tween(TOGGLE_ANIM_MS),
        label = "toggleKnobOffset",
    )
    val trackColor = if (focused) {
        lerp(JellybeamTheme.Notte.copy(alpha = 0.25f), JellybeamTheme.Notte, progress)
    } else {
        lerp(JellybeamTheme.Hairline, JellybeamTheme.Panna, progress)
    }
    val knobColor = if (focused) JellybeamTheme.Panna else lerp(JellybeamTheme.Panna, JellybeamTheme.Notte, progress)

    Box(
        modifier = modifier
            .size(TOGGLE_TRACK_WIDTH, TOGGLE_TRACK_HEIGHT)
            .background(trackColor, RoundedCornerShape(50)),
    ) {
        Box(
            modifier = Modifier
                // Lambda overload reads [knobOffset] at layout/draw time instead of recomposing.
                .offset { IntOffset(knobOffset.roundToPx(), TOGGLE_KNOB_PAD.roundToPx()) }
                .size(TOGGLE_KNOB_SIZE)
                .background(knobColor, CircleShape),
        )
    }
}

/**
 * A boolean row -- flips [value] on Enter/Select. [key] is the docs/15-focus-and-selection.md §5
 * stable key ("<section>/<rowId>"), registered via [focusKey]; when this row is the pane's entry
 * point (§3) it also carries [LocalSettingsPaneEntryKey]. [enabled] = false dims at rest and
 * no-ops [onToggle], but the row stays focusable.
 */
@Composable
internal fun ToggleRow(
    label: String,
    description: String,
    value: Boolean,
    onToggle: () -> Unit,
    key: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val memory = LocalSettingsFocusMemory.current
    val entryTarget = LocalSettingsPaneEntryKey.current

    RowCard(
        isFocused = isFocused,
        height = SETTINGS_ROW_HEIGHT,
        modifier = modifier
            .let { if (!enabled && !isFocused) it.alpha(SETTINGS_DISABLED_ALPHA) else it }
            .let { if (memory != null) it.focusKey(memory, key) else it }
            .let { it.paneEntry(entryTarget, key) }
            .semantics { toggleableState = ToggleableState(value); role = Role.Switch; if (!enabled) disabled() }
            .clickable(interactionSource = interactionSource, indication = null, onClick = { if (enabled) onToggle() }),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = rowLabelStyle(if (isFocused) JellybeamTheme.Notte else JellybeamTheme.Panna),
            )
            BasicText(
                text = description,
                maxLines = SETTINGS_DESCRIPTION_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                style = settingsDescriptionStyle(if (isFocused) JellybeamTheme.SurfacePanel else JellybeamTheme.Panna2),
            )
        }
        ToggleSwitch(isOn = value, focused = isFocused)
    }
}

/**
 * An action row -- [ToggleRow]'s shape without the switch, for a plain click target instead of a
 * boolean ("Report a problem"/"Clear log", docs/21-user-reporting.md §6). Disabled rows remain
 * focusable so their explanation is reachable.
 */
@Composable
internal fun ActionRow(
    label: String,
    description: String,
    onClick: () -> Unit,
    key: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val memory = LocalSettingsFocusMemory.current
    val entryTarget = LocalSettingsPaneEntryKey.current

    RowCard(
        isFocused = isFocused,
        height = SETTINGS_ROW_HEIGHT,
        modifier = modifier
            .let { if (!enabled && !isFocused) it.alpha(SETTINGS_DISABLED_ALPHA) else it }
            .let { if (memory != null) it.focusKey(memory, key) else it }
            .let { it.paneEntry(entryTarget, key) }
            .semantics { if (!enabled) disabled() }
            .clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = { if (enabled) onClick() }),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = rowLabelStyle(if (isFocused) JellybeamTheme.Notte else JellybeamTheme.Panna),
            )
            BasicText(
                text = description,
                maxLines = SETTINGS_DESCRIPTION_MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                style = settingsDescriptionStyle(if (isFocused) JellybeamTheme.SurfacePanel else JellybeamTheme.Panna2),
            )
        }
    }
}

// -- Chip button --------------------------------------------------------------

private val CHIP_HEIGHT = 36.dp
internal val CHIP_GAP = 10.dp
private val CHIP_HPADDING = 15.dp

/**
 * One segmented chip: stronger glass when selected, lifted Panna when focused. [key] combines with the enclosing
 * [ChipFieldRow]'s row key via [combineChipKey] (or is used as-is outside one) to form the full
 * docs/15-focus-and-selection.md §5 key; defaults to [label]. Also used outside this focus
 * scheme, where [LocalSettingsFocusMemory] is `null` and registration is skipped. [swatch] draws
 * a colour dot before the label for colour pickers.
 */
@Composable
internal fun SettingsChip(
    label: String,
    selected: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    key: String = label,
    focusRequester: FocusRequester? = null,
    swatch: Color? = null,
    /** Where Left goes from this chip when it is the first of its row; `null` leaves the spatial search. */
    leftTarget: FocusRequester? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val memory = LocalSettingsFocusMemory.current
    val entryTarget = LocalSettingsPaneEntryKey.current
    val selectedChip = LocalSettingsSelectedChip.current
    val fullKey = combineChipKey(LocalSettingsRowKey.current, key)
    DisposableEffect(selected, selectedChip) {
        if (selected && selectedChip != null) selectedChip.attachedCount++
        onDispose { if (selected && selectedChip != null) selectedChip.attachedCount-- }
    }

    val fill = when {
        isFocused -> JellybeamTheme.Panna
        selected -> JellybeamTheme.GlassSelected
        else -> JellybeamTheme.GlassSurface
    }
    val ink = when {
        isFocused -> JellybeamTheme.Notte
        selected -> JellybeamTheme.Panna
        else -> JellybeamTheme.Panna2
    }
    Row(
        modifier = modifier
            .heightIn(min = CHIP_HEIGHT)
            .tvControlLift(isFocused, PILL_SHAPE)
            .background(fill, PILL_SHAPE)
            .then(if (isFocused) Modifier else Modifier.border(1.dp, JellybeamTheme.GlassBorder, PILL_SHAPE))
            .let { if (memory != null) it.focusKey(memory, fullKey) else it }
            .paneEntry(entryTarget, fullKey, canClaim = selected)
            .let { if (selected && selectedChip != null) it.focusRequester(selectedChip.requester) else it }
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .let { if (leftTarget != null) it.focusProperties { left = leftTarget } else it }
            .let {
                if (selectedChip != null) it.selectable(
                    selected = selected, role = Role.RadioButton, interactionSource = interactionSource,
                    indication = null, onClick = onSelect,
                )
                else it.clickable(interactionSource = interactionSource, indication = null, role = Role.Button, onClick = onSelect)
            }
            .padding(horizontal = CHIP_HPADDING, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (swatch != null) {
            Box(Modifier.size(CHIP_SWATCH_SIZE).background(swatch, CircleShape).border(1.dp, JellybeamTheme.Hairline, CircleShape))
        }
        BasicText(
            text = if (selected && selectedChip != null) "✓  $label" else label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = rowLabelStyle(ink).copy(fontSize = TvDesign.Caption),
        )
    }
}

private val CHIP_SWATCH_SIZE = 10.dp

/**
 * Titles and descriptions sit above the choices so long lists can use the full pane width.
 * Relocation follows individual targets, since a wrapped group can be taller than the viewport.
 */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
internal fun ChipFieldRow(label: String, description: String, key: String, modifier: Modifier = Modifier, chips: @Composable () -> Unit) {
    val selectedChip = remember { SettingsSelectedChipTarget() }
    val memory = LocalSettingsFocusMemory.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = SETTINGS_CHIP_ROW_HEIGHT)
            .focusProperties {
                // §2 group entry lands on the selected chip unless restoring an exact key.
                enter = {
                    if (selectedChip.attachedCount > 0 && memory?.frozen != true) selectedChip.requester else FocusRequester.Default
                }
            }
            .focusGroup()
            .settingsControlSurface(isFocused = false)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(text = label, style = rowLabelStyle())
            BasicText(text = description, style = settingsDescriptionStyle())
        }
        CompositionLocalProvider(
            LocalSettingsRowKey provides key,
            LocalSettingsSelectedChip provides selectedChip,
            content = chips,
        )
    }
}

/**
 * A [ChipFieldRow] of one [SettingsChip] per entry in [options], [selected] filled. [chipKey]
 * defaults to the lowercase enum name or `toString()`; [selectedFocusRequester] lands on the
 * selected chip.
 */
@Composable
internal fun <T> PresetChipRow(
    label: String,
    description: String,
    key: String,
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    chipLabel: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    chipKey: (T) -> String = { (it as? Enum<*>)?.name?.lowercase() ?: it.toString() },
    swatch: ((T) -> Color)? = null,
    selectedFocusRequester: FocusRequester? = null,
) {
    val railEntry = LocalSettingsRailEntry.current
    ChipFieldRow(label = label, description = description, key = key, modifier = modifier) {
        // Wrapping avoids horizontal scrolling even for the full audio/subtitle language list.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(CHIP_GAP), verticalArrangement = Arrangement.spacedBy(CHIP_GAP)) {
            options.forEachIndexed { index, option ->
                val isSelected = option == selected
                SettingsChip(
                    label = chipLabel(option),
                    selected = isSelected,
                    onSelect = { onSelect(option) },
                    key = chipKey(option),
                    focusRequester = if (isSelected) selectedFocusRequester else null,
                    swatch = swatch?.invoke(option),
                    leftTarget = if (index == 0) railEntry else null,
                )
            }
        }
    }
}

/** Quiet explanatory copy used below settings groups; it is never a focus target. */
@Composable
internal fun SettingsNoteRow(text: String) {
    BasicText(
        text = text,
        modifier = Modifier.padding(top = 4.dp),
        style = settingsDescriptionStyle(),
    )
}

// -- Section rail -------------------------------------------------------------

internal val RAIL_WIDTH = 192.dp
private val RAIL_ROW_HEIGHT = 44.dp

/**
 * The current category stays on selected glass when focus moves into the pane.
 */
@Composable
internal fun SettingsRailRow(
    label: String,
    isActive: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    /** The Appearance row's dot follows the focused swatch (docs/09); every other row passes `null`. */
    dotAccent: AccentScheme? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val ink = if (isFocused) JellybeamTheme.Notte else if (isActive) JellybeamTheme.Panna else JellybeamTheme.Panna2

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = RAIL_ROW_HEIGHT)
            .then(if (isActive || isFocused) Modifier.settingsControlSurface(isFocused, selected = isActive) else Modifier)
            .selectable(isActive, interactionSource = interactionSource, indication = null, onClick = onSelect)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(
                    if (!isActive) Color.Transparent else if (isFocused) ink else dotAccent?.accentInk ?: ink,
                    CircleShape,
                ),
        )
        BasicText(
            text = label,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontFamily = JellybeamTheme.Archivo,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                color = ink,
                fontSize = TvDesign.Body,
            ),
        )
    }
}
