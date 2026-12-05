package tv.jellybeam.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import tv.jellybeam.JellybeamTheme
import tv.jellybeam.TvDesign
import tv.jellybeam.ui.cards.focusRing
import tv.jellybeam.ui.common.tvControlLift
import tv.jellybeam.ui.focus.focusKey

private val SLIDER_SHAPE = RoundedCornerShape(TvDesign.ControlRadius)

/** Each D-pad press or tick advances one preset even when adjacent sizes differ by many MiB. */
@Composable
internal fun DiscreteSizeSlider(
    label: String,
    description: String,
    key: String,
    options: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
    valueLabel: String,
) {
    val index = options.indexOf(selected).coerceAtLeast(0)
    var keyStep by remember(index) { mutableIntStateOf(index) }
    val memory = LocalSettingsFocusMemory.current
    val pane = LocalSettingsPaneEntryKey.current
    val rail = LocalSettingsRailEntry.current
    var focused by remember { mutableStateOf(false) }
    val select by rememberUpdatedState(onSelect)
    val selectedStep by rememberUpdatedState(index)
    val trackInactive = if (focused) JellybeamTheme.HairlineStrong else JellybeamTheme.Hairline
    val activeColor = if (focused) JellybeamTheme.Panna else JellybeamTheme.Panna2
    val thumbColor = JellybeamTheme.Panna
    ChipFieldRow(label, description, key) {
        Row(
            Modifier.fillMaxWidth()
                .let { if (memory != null) it.focusKey(memory, key) else it }
                .paneEntry(pane, key)
                .onFocusChanged { focused = it.isFocused }
                .focusProperties { if (rail != null) left = rail }
                .onPreviewKeyEvent { event ->
                    val direction = when (event.key) {
                        Key.DirectionLeft -> -1
                        Key.DirectionRight -> 1
                        else -> return@onPreviewKeyEvent false
                    }
                    if (direction == -1 && keyStep == 0) return@onPreviewKeyEvent false
                    if (event.type == KeyEventType.KeyDown) {
                        val next = (keyStep + direction).coerceIn(options.indices)
                        if (next != keyStep) {
                            keyStep = next
                            select(options[next])
                        }
                    }
                    true
                }
                .semantics(mergeDescendants = true) {
                    contentDescription = label
                    stateDescription = valueLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..options.lastIndex.toFloat(), options.size - 2)
                    setProgress { v ->
                        val next = v.roundToInt().coerceIn(options.indices)
                        if (next != index) select(options[next])
                        next != index
                    }
                }
                .focusable()
                .tvControlLift(focused, SLIDER_SHAPE)
                .background(if (focused) JellybeamTheme.GlassSelected else JellybeamTheme.GlassSurface, SLIDER_SHAPE)
                .border(1.dp, if (focused) TvDesign.FocusRingColor else JellybeamTheme.GlassBorder, SLIDER_SHAPE)
                .focusRing(focused, cornerRadius = TvDesign.ControlRadius, color = TvDesign.FocusRingColor)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Canvas(
                Modifier.weight(1f).height(32.dp).pointerInput(options) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val inset = 6.dp.toPx()
                        val span = (size.width - 2 * inset).coerceAtLeast(1f)
                        var lastStep = selectedStep
                        fun selectAt(x: Float) {
                            val step = (((x - inset) / span).coerceIn(0f, 1f) * options.lastIndex).roundToInt()
                            if (step != lastStep) {
                                lastStep = step
                                select(options[step])
                            }
                        }
                        selectAt(down.position.x)
                        down.consume()
                        do {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            selectAt(change.position.x)
                            change.consume()
                        } while (change.pressed)
                    }
                },
            ) {
                val inset = 7.dp.toPx()
                val start = Offset(inset, center.y)
                val end = Offset((size.width - inset).coerceAtLeast(inset), center.y)
                fun tick(i: Int) = Offset(start.x + (end.x - start.x) * i / options.lastIndex, center.y)
                drawLine(trackInactive, start, end, 3.dp.toPx(), StrokeCap.Round)
                drawLine(activeColor, start, tick(index), 3.dp.toPx(), StrokeCap.Round)
                for (i in options.indices) drawCircle(if (i <= index) activeColor else JellybeamTheme.Grigio, 1.5.dp.toPx(), tick(i))
                drawCircle(thumbColor, inset, tick(index))
            }
            BasicText(
                text = valueLabel,
                modifier = Modifier.widthIn(min = 76.dp),
                maxLines = 1,
                style = rowLabelStyle(if (focused) JellybeamTheme.Panna else JellybeamTheme.Panna2).copy(textAlign = TextAlign.End),
            )
        }
    }
}
