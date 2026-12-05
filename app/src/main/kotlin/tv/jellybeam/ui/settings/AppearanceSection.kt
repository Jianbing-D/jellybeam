package tv.jellybeam.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.jellybeam.AccentScheme
import tv.jellybeam.AccentSchemes
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.LocalAccent
import tv.jellybeam.R
import tv.jellybeam.TvDesign
import tv.jellybeam.accentSchemeFor
import tv.jellybeam.i18n.uppercaseUi
import tv.jellybeam.ui.common.Pill
import tv.jellybeam.ui.common.PillMetrics
import tv.jellybeam.ui.common.UiSounds
import tv.jellybeam.ui.focus.focusKey
import tv.jellybeam.ui.nav.LocalHomeNavRequester
import tv.jellybeam.ui.theme.JellybeamHeaderLockup

/** Swatch columns per row (docs/09): lights fill the first row, each deep sits under its light partner. */
internal const val ACCENT_COLUMNS = 6

internal enum class AccentDir { Left, Right, Up, Down }

/** Where a D-pad press from a swatch goes: another swatch, nowhere (an edge consumes it), or back to the rail. */
internal sealed interface AccentStep {
    data class To(val index: Int) : AccentStep
    data object Stay : AccentStep
    data object Rail : AccentStep
}

/** The grid's one navigation rule: no wrap, columns kept on Up/Down, Left from the first column leaves to the rail. */
internal fun accentStep(index: Int, dir: AccentDir, count: Int = AccentSchemes.size): AccentStep {
    val col = index % ACCENT_COLUMNS
    val lastRow = (count - 1) / ACCENT_COLUMNS
    return when (dir) {
        AccentDir.Left -> if (col == 0) AccentStep.Rail else AccentStep.To(index - 1)
        AccentDir.Right -> if (col == ACCENT_COLUMNS - 1 || index + 1 >= count) AccentStep.Stay else AccentStep.To(index + 1)
        AccentDir.Up -> if (index < ACCENT_COLUMNS) AccentStep.Stay else AccentStep.To(index - ACCENT_COLUMNS)
        AccentDir.Down -> if (index / ACCENT_COLUMNS >= lastRow) AccentStep.Stay else AccentStep.To(index + ACCENT_COLUMNS)
    }
}

/** The preview card, rail dot and "Use" hint follow the focused swatch; with none focused they show what is in use. */
internal fun accentPreviewScheme(focused: AccentScheme?, inUse: AccentScheme): AccentScheme = focused ?: inUse

private fun stepRequester(step: AccentStep, swatches: List<FocusRequester>, rail: FocusRequester?): FocusRequester = when (step) {
    is AccentStep.To -> swatches[step.index]
    AccentStep.Stay -> FocusRequester.Cancel
    AccentStep.Rail -> rail ?: FocusRequester.Default
}

private val GRID_SHAPE = RoundedCornerShape(TvDesign.PanelRadius)

/**
 * Appearance section (docs/09): the accent picker. [focusedScheme] is hoisted to [SettingsScreen] so the rail dot can
 * follow it; browsing never writes, only [onApply] does.
 */
@Composable
internal fun AppearanceSectionContent(
    storedKey: String?,
    focusedScheme: AccentScheme?,
    onFocusedScheme: (AccentScheme?) -> Unit,
    onApply: (String) -> Unit,
) {
    val inUse = accentSchemeFor(storedKey)
    val shown = accentPreviewScheme(focusedScheme, inUse)
    val context = LocalContext.current
    val soundsEnabled by UiSounds.enabled.collectAsState()
    val entry = LocalSettingsPaneEntryKey.current
    val rail = LocalSettingsRailEntry.current
    val topNavigation = LocalHomeNavRequester.current
    val swatches = remember { List(AccentSchemes.size) { FocusRequester() } }
    val soundsToggleRequester = remember { FocusRequester() }
    val onFocusedSchemeNow by rememberUpdatedState(onFocusedScheme)
    var gridFocused by remember { mutableStateOf(false) }

    // Leaving the section any way ends a preview the rail dot would otherwise keep showing.
    DisposableEffect(Unit) { onDispose { onFocusedSchemeNow(null) } }
    // Back without OK abandons the preview by sending focus to the rail, which clears it (no write).
    BackHandler(enabled = gridFocused && rail != null) { rail?.requestFocus() }

    Column(verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap)) {
        SectionHeader(stringResource(R.string.settings_appearance_accent_label), Modifier)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { state ->
                    gridFocused = state.hasFocus
                    if (!state.hasFocus) onFocusedSchemeNow(null)
                }
                .focusGroup()
                .background(JellybeamTheme.GlassSurface, GRID_SHAPE)
                .border(1.dp, JellybeamTheme.GlassBorder, GRID_SHAPE)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(TvDesign.RowGap),
        ) {
            for (row in 0 until AccentSchemes.size / ACCENT_COLUMNS) {
                SectionHeader(
                    stringResource(if (row == 0) R.string.settings_appearance_light else R.string.settings_appearance_deep),
                    Modifier,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    for (col in 0 until ACCENT_COLUMNS) {
                        val index = row * ACCENT_COLUMNS + col
                        val scheme = AccentSchemes[index]
                        AccentSwatch(
                            scheme = scheme,
                            inUse = scheme.key == inUse.key,
                            onFocused = { onFocusedSchemeNow(scheme) },
                            onApply = { onApply(scheme.key) },
                            modifier = Modifier
                                .weight(1f)
                                .paneEntry(entry, "appearance/${scheme.key}", canClaim = scheme.key == inUse.key, requester = swatches[index])
                                .focusProperties {
                                    left = stepRequester(accentStep(index, AccentDir.Left), swatches, rail)
                                    right = stepRequester(accentStep(index, AccentDir.Right), swatches, rail)
                                    up = if (row == 0) {
                                        topNavigation ?: FocusRequester.Cancel
                                    } else {
                                        stepRequester(accentStep(index, AccentDir.Up), swatches, rail)
                                    }
                                    down = when (val step = accentStep(index, AccentDir.Down)) {
                                        AccentStep.Stay -> soundsToggleRequester
                                        else -> stepRequester(step, swatches, rail)
                                    }
                                },
                        )
                    }
                }
            }
        }

        CompositionLocalProvider(LocalAccent provides shown) { AccentPreviewCard() }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            KeyHint(stringResource(R.string.settings_appearance_hint_ok), stringResource(R.string.settings_appearance_hint_use, shown.name))
            KeyHint(stringResource(R.string.settings_appearance_hint_back), stringResource(R.string.settings_appearance_hint_keep, inUse.name))
        }

        ToggleRow(
            label = stringResource(R.string.settings_appearance_sounds_title),
            description = stringResource(R.string.settings_appearance_sounds_desc),
            value = soundsEnabled,
            onToggle = { UiSounds.setEnabled(context, !soundsEnabled) },
            key = "appearance/navigation_sounds",
            modifier = Modifier
                .focusRequester(soundsToggleRequester)
                .focusProperties {
                    left = rail ?: FocusRequester.Default
                },
        )
    }
}

private val SWATCH_HEIGHT = 72.dp

@Composable
private fun AccentSwatch(
    scheme: AccentScheme,
    inUse: Boolean,
    onFocused: () -> Unit,
    onApply: () -> Unit,
    modifier: Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val memory = LocalSettingsFocusMemory.current
    val ink = if (focused) JellybeamTheme.Notte else JellybeamTheme.Panna
    Box(
        modifier = modifier
            .let { if (memory != null) it.focusKey(memory, "appearance/${scheme.key}") else it }
            .onFocusChanged { state ->
                focused = state.isFocused
                if (state.isFocused) onFocused()
            }
            .height(SWATCH_HEIGHT)
            .settingsControlSurface(focused, selected = inUse)
            .semantics { selected = inUse }
            .clickable(indication = null, interactionSource = null, role = Role.RadioButton, onClick = onApply)
            .padding(horizontal = 3.dp, vertical = 6.dp),
    ) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Box(Modifier.size(18.dp).background(scheme.accent, CircleShape).border(1.dp, scheme.accentSheen, CircleShape))
            BasicText(
                text = scheme.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontFamily = JellybeamTheme.Archivo,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                ),
            )
        }
        if (inUse) {
            Canvas(Modifier.align(Alignment.TopEnd).padding(end = 3.dp).size(12.dp)) {
                val check = Path().apply {
                    moveTo(size.width * 0.28f, size.height * 0.52f)
                    lineTo(size.width * 0.44f, size.height * 0.68f)
                    lineTo(size.width * 0.74f, size.height * 0.34f)
                }
                drawPath(check, ink, style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** Static sample of the accent in use (logo, fills, primary pill, thin bar); [LocalAccent] is overridden around it. */
@Composable
private fun AccentPreviewCard() {
    val accent = LocalAccent.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(JellybeamTheme.GlassSurface, GRID_SHAPE)
            .border(1.dp, JellybeamTheme.GlassBorder, GRID_SHAPE)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionHeader(stringResource(R.string.settings_appearance_preview), Modifier)
        // The real Home header (docs/brand.md §6.1) on its own ground, so the sample cannot drift from it.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(JellybeamTheme.Notte, RoundedCornerShape(5.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            JellybeamHeaderLockup()
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f).background(accent.accent, RoundedCornerShape(5.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = stringResource(R.string.settings_appearance_sample_title),
                    style = TextStyle(fontFamily = JellybeamTheme.Archivo, fontWeight = FontWeight.Bold, color = accent.onAccent, fontSize = TvDesign.Caption),
                )
                BasicText(
                    text = stringResource(R.string.settings_appearance_sample_count).uppercaseUi(),
                    style = TextStyle(fontFamily = JellybeamTheme.MartianMono, color = accent.onAccent, fontSize = 12.sp),
                )
            }
            // The accent decorates the preview; it doesn't replace the app's focus color.
            Pill(
                label = stringResource(R.string.settings_appearance_sample_start),
                focused = true,
                metrics = PillMetrics(36.dp, 16.dp, 0.dp, 0.dp, TvDesign.Caption),
            )
            // Thin bars use ink (docs/brand.md), not the fill colour.
            Box(Modifier.width(100.dp).height(4.dp).background(JellybeamTheme.Hairline, RoundedCornerShape(2.dp))) {
                Box(Modifier.fillMaxWidth(0.62f).height(4.dp).background(accent.accentInk, RoundedCornerShape(2.dp)))
            }
        }
    }
}

@Composable
private fun KeyHint(key: String, action: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        BasicText(key, style = TextStyle(fontFamily = JellybeamTheme.Archivo, fontWeight = FontWeight.Bold, color = JellybeamTheme.Panna, fontSize = TvDesign.Caption))
        BasicText(action, style = TextStyle(fontFamily = JellybeamTheme.Archivo, color = JellybeamTheme.Grigio, fontSize = TvDesign.Caption))
    }
}
