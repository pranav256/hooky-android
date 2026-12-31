package dev.pivocut.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class TimelineWindow(val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(1L)
}

internal data class TimelineCaptionBlock(
    val index: Int,
    val cue: CaptionCueUi,
    val startFraction: Float,
    val endFraction: Float,
    val insideClip: Boolean,
)

internal fun computeTimelineWindow(
    clipStartMs: Long,
    clipEndMs: Long,
    sourceDurationMs: Long,
    fullSource: Boolean,
): TimelineWindow {
    val safeSource = sourceDurationMs.coerceAtLeast(1L)
    val safeStart = clipStartMs.coerceIn(0L, safeSource - 1L)
    val safeEnd = clipEndMs.coerceIn(safeStart + 1L, safeSource)
    val clipDuration = safeEnd - safeStart
    if (fullSource || safeSource <= clipDuration + clipDuration / 2L) {
        return TimelineWindow(0L, safeSource)
    }
    val padding = (clipDuration * 0.35).toLong().coerceAtLeast(3_000L)
    val windowStart = (safeStart - padding).coerceAtLeast(0L)
    val windowEnd = (safeEnd + padding).coerceAtMost(safeSource)
    return TimelineWindow(windowStart, maxOf(windowStart + 1L, windowEnd))
}

internal fun timeToFraction(timeMs: Long, window: TimelineWindow): Float =
    ((timeMs - window.startMs).toDouble() / window.durationMs.toDouble()).toFloat().coerceIn(0f, 1f)

internal fun fractionToTime(fraction: Float, window: TimelineWindow): Long {
    val clamped = fraction.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    return (window.startMs + (clamped.toDouble() * window.durationMs.toDouble()).roundToLong())
        .coerceIn(window.startMs, window.endMs)
}

internal fun dragDeltaToMs(dragPx: Float, trackWidthPx: Float, window: TimelineWindow): Long {
    if (!dragPx.isFinite() || !trackWidthPx.isFinite() || trackWidthPx <= 0f) return 0L
    return ((dragPx.toDouble() / trackWidthPx.toDouble()) * window.durationMs.toDouble()).roundToLong()
}

internal fun dragClipStart(
    currentStartMs: Long,
    currentEndMs: Long,
    deltaMs: Long,
    minDurationMs: Long = 100L,
): Long {
    val maxStart = (currentEndMs - minDurationMs.coerceAtLeast(1L)).coerceAtLeast(0L)
    val candidate = when {
        deltaMs > 0L && currentStartMs > Long.MAX_VALUE - deltaMs -> maxStart
        deltaMs < 0L && currentStartMs < -deltaMs -> 0L
        else -> currentStartMs + deltaMs
    }
    return candidate.coerceIn(0L, maxStart)
}

internal fun dragClipEnd(
    currentStartMs: Long,
    currentEndMs: Long,
    deltaMs: Long,
    sourceDurationMs: Long,
    minDurationMs: Long = 100L,
): Long {
    val safeSource = sourceDurationMs.coerceAtLeast(1L)
    val minEnd = (currentStartMs + minDurationMs.coerceAtLeast(1L)).coerceAtMost(safeSource)
    val candidate = when {
        deltaMs > 0L && currentEndMs > Long.MAX_VALUE - deltaMs -> safeSource
        deltaMs < 0L && currentEndMs < -deltaMs -> minEnd
        else -> currentEndMs + deltaMs
    }
    return candidate.coerceIn(minEnd, safeSource)
}

internal fun clampPlayheadRelativeMs(relativeMs: Long, clipStartMs: Long, clipEndMs: Long): Long {
    val clipDuration = (clipEndMs - clipStartMs).coerceAtLeast(0L)
    return relativeMs.coerceIn(0L, clipDuration)
}

internal fun seekPlayheadInClip(currentRelativeMs: Long, deltaMs: Long, clipDurationMs: Long): Long =
    shiftClipTime(currentRelativeMs, deltaMs, 0L, clipDurationMs.coerceAtLeast(0L))

internal fun visibleCaptionBlocks(
    cues: List<CaptionCueUi>,
    window: TimelineWindow,
    clipStartMs: Long,
    clipEndMs: Long,
): List<TimelineCaptionBlock> = cues.mapIndexedNotNull { index, cue ->
    if (cue.endMs <= window.startMs || cue.startMs >= window.endMs || cue.endMs <= cue.startMs) {
        null
    } else {
        val clippedStart = maxOf(cue.startMs, window.startMs)
        val clippedEnd = minOf(cue.endMs, window.endMs)
        TimelineCaptionBlock(
            index = index,
            cue = cue,
            startFraction = timeToFraction(clippedStart, window),
            endFraction = timeToFraction(clippedEnd, window),
            insideClip = cue.endMs > clipStartMs && cue.startMs < clipEndMs,
        )
    }
}

internal fun activeCaptionIndexAt(cues: List<CaptionCueUi>, sourceTimeMs: Long): Int? =
    cues.indexOfLast { it.text.isNotBlank() && sourceTimeMs >= it.startMs && sourceTimeMs < it.endMs }
        .takeIf { it >= 0 }

@Composable
internal fun EditorTimeline(
    sourceDurationMs: Long,
    clipStartMs: Long,
    clipEndMs: Long,
    playheadRelativeMs: Long,
    cues: List<CaptionCueUi>,
    selectedCaptionIndex: Int?,
    trimEnabled: Boolean,
    onSeekRelative: (Long) -> Unit,
    onTrimLive: (Long, Long) -> Unit,
    onTrimFinished: () -> Unit,
    onTrimCommit: (Long, Long) -> Unit,
    onSelectCaption: (Int, Long) -> Unit,
) {
    val safeSource = sourceDurationMs.coerceAtLeast(1L)
    val safeStart = clipStartMs.coerceIn(0L, safeSource - 1L)
    val safeEnd = clipEndMs.coerceIn(safeStart + 1L, safeSource)
    val clipDurationMs = (safeEnd - safeStart).coerceAtLeast(1L)
    val clampedPlayhead = clampPlayheadRelativeMs(playheadRelativeMs, safeStart, safeEnd)
    val playheadSourceMs = (safeStart + clampedPlayhead).coerceIn(safeStart, safeEnd)

    var fullSource by remember { mutableStateOf(false) }
    var frozenWindow by remember { mutableStateOf<TimelineWindow?>(null) }
    val computedWindow = remember(safeStart, safeEnd, safeSource, fullSource) {
        computeTimelineWindow(safeStart, safeEnd, safeSource, fullSource)
    }
    val window = frozenWindow ?: computedWindow
    val canZoomToggle = safeSource > clipDurationMs + clipDurationMs / 2L

    val latestStart by rememberUpdatedState(safeStart)
    val latestEnd by rememberUpdatedState(safeEnd)
    val latestWindow by rememberUpdatedState(window)
    val latestOnSeek by rememberUpdatedState(onSeekRelative)
    val latestOnTrimLive by rememberUpdatedState(onTrimLive)
    val latestOnTrimFinished by rememberUpdatedState(onTrimFinished)
    val latestOnTrimCommit by rememberUpdatedState(onTrimCommit)

    val blocks = remember(cues, window, safeStart, safeEnd) {
        visibleCaptionBlocks(cues, window, safeStart, safeEnd)
    }
    val activeCueIndex = remember(cues, playheadSourceMs) {
        activeCaptionIndexAt(cues, playheadSourceMs)
    }
    val highlightedCueIndex = activeCueIndex ?: selectedCaptionIndex

    val startFraction = timeToFraction(safeStart, window)
    val endFraction = timeToFraction(safeEnd, window)
    val playheadFraction = timeToFraction(playheadSourceMs, window)

    val accentColor = AnalogColors.Accent
    val inkColor = AnalogColors.Ink
    val paperColor = AnalogColors.Paper
    val warmColor = AnalogColors.Warm
    val ruleColor = AnalogColors.Rule
    val mutedColor = AnalogColors.Muted

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = AnalogColors.Card,
        border = BorderStroke(1.dp, AnalogColors.Rule.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "${formatClipTime(clampedPlayhead)} / ${formatClipTime(clipDurationMs)}",
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = FontFamily.Monospace,
                        color = AnalogColors.Ink,
                    )
                    Text(
                        "Source ${formatClipTime(playheadSourceMs)} · Window ${formatClipTime(window.startMs)} to ${formatClipTime(window.endMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = AnalogColors.Muted,
                    )
                }
                if (canZoomToggle) {
                    TextButton(
                        onClick = { fullSource = !fullSource },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(if (fullSource) "Clip view" else "Full video")
                    }
                }
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp),
            ) {
                val density = LocalDensity.current
                val trackWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
                val handleTouchPx = with(density) { 48.dp.toPx() }
                var startRemainderPx by remember { mutableStateOf(0f) }
                var endRemainderPx by remember { mutableStateOf(0f) }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(12.dp))
                        .background(paperColor)
                        .pointerInput(safeStart, safeEnd, window) {
                            detectTapGestures { offset ->
                                val tappedMs = fractionToTime(offset.x / size.width.toFloat(), latestWindow)
                                val clampedRel = (tappedMs - latestStart).coerceIn(0L, latestEnd - latestStart)
                                latestOnSeek(clampedRel)
                            }
                        }
                        .pointerInput(safeStart, safeEnd, window) {
                            detectHorizontalDragGestures(
                                onDragStart = { offset ->
                                    val tappedMs = fractionToTime(offset.x / size.width.toFloat(), latestWindow)
                                    val clampedRel = (tappedMs - latestStart).coerceIn(0L, latestEnd - latestStart)
                                    latestOnSeek(clampedRel)
                                },
                                onHorizontalDrag = { change, _ ->
                                    change.consume()
                                    val draggedMs = fractionToTime(change.position.x / size.width.toFloat(), latestWindow)
                                    val clampedRel = (draggedMs - latestStart).coerceIn(0L, latestEnd - latestStart)
                                    latestOnSeek(clampedRel)
                                },
                            )
                        },
                ) {
                    val clipLeft = startFraction * size.width
                    val clipRight = endFraction * size.width
                    val clipTrackTop = 8.dp.toPx()
                    val clipTrackHeight = 36.dp.toPx()
                    val captionTrackTop = 52.dp.toPx()
                    val captionTrackHeight = 28.dp.toPx()

                    // Ruler ticks
                    val tickCount = 8
                    for (i in 1 until tickCount) {
                        val x = size.width * i / tickCount.toFloat()
                        drawLine(
                            color = ruleColor.copy(alpha = 0.35f),
                            start = Offset(x, 0f),
                            end = Offset(x, 6.dp.toPx()),
                            strokeWidth = 1.dp.toPx(),
                        )
                    }

                    // Active clip bar
                    drawRoundRect(
                        color = accentColor.copy(alpha = 0.20f),
                        topLeft = Offset(clipLeft, clipTrackTop),
                        size = Size((clipRight - clipLeft).coerceAtLeast(2f), clipTrackHeight),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    )
                    drawLine(
                        color = accentColor,
                        start = Offset(clipLeft, clipTrackTop),
                        end = Offset(clipRight, clipTrackTop),
                        strokeWidth = 2.dp.toPx(),
                    )
                    drawLine(
                        color = accentColor,
                        start = Offset(clipLeft, clipTrackTop + clipTrackHeight),
                        end = Offset(clipRight, clipTrackTop + clipTrackHeight),
                        strokeWidth = 2.dp.toPx(),
                    )

                    // Caption blocks lane
                    drawRoundRect(
                        color = warmColor.copy(alpha = 0.32f),
                        topLeft = Offset(0f, captionTrackTop),
                        size = Size(size.width, captionTrackHeight),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    )
                    blocks.forEach { block ->
                        val left = block.startFraction * size.width
                        val right = block.endFraction * size.width
                        val active = block.index == highlightedCueIndex
                        val blockColor = when {
                            active -> accentColor
                            block.insideClip -> warmColor
                            else -> mutedColor.copy(alpha = 0.28f)
                        }
                        drawRoundRect(
                            color = blockColor,
                            topLeft = Offset(left, captionTrackTop + 2.dp.toPx()),
                            size = Size((right - left).coerceAtLeast(3.dp.toPx()), captionTrackHeight - 4.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                        )
                    }

                    // Playhead needle
                    val playheadX = playheadFraction * size.width
                    drawLine(
                        color = inkColor,
                        start = Offset(playheadX, 2.dp.toPx()),
                        end = Offset(playheadX, size.height - 2.dp.toPx()),
                        strokeWidth = 2.dp.toPx(),
                    )
                    drawCircle(
                        color = inkColor,
                        radius = 4.5.dp.toPx(),
                        center = Offset(playheadX, 6.dp.toPx()),
                    )
                }

                // Draggable & accessible start handle
                val startOffsetPx = (startFraction * trackWidthPx - handleTouchPx / 2f)
                    .roundToInt()
                    .coerceIn(0, (trackWidthPx - handleTouchPx).roundToInt().coerceAtLeast(0))
                Box(
                    modifier = Modifier
                        .offset { IntOffset(startOffsetPx, 0) }
                        .width(48.dp)
                        .height(50.dp)
                        .semantics {
                            contentDescription = "Clip start handle"
                            stateDescription = formatClipTime(safeStart)
                            if (trimEnabled) {
                                customActions = listOf(
                                    CustomAccessibilityAction("Move start 0.1 seconds earlier") {
                                        val next = dragClipStart(latestStart, latestEnd, -100L)
                                        if (next != latestStart) { latestOnTrimCommit(next, latestEnd); true } else false
                                    },
                                    CustomAccessibilityAction("Move start 0.1 seconds later") {
                                        val next = dragClipStart(latestStart, latestEnd, 100L)
                                        if (next != latestStart) { latestOnTrimCommit(next, latestEnd); true } else false
                                    },
                                    CustomAccessibilityAction("Move start 1 second earlier") {
                                        val next = dragClipStart(latestStart, latestEnd, -1_000L)
                                        if (next != latestStart) { latestOnTrimCommit(next, latestEnd); true } else false
                                    },
                                    CustomAccessibilityAction("Move start 1 second later") {
                                        val next = dragClipStart(latestStart, latestEnd, 1_000L)
                                        if (next != latestStart) { latestOnTrimCommit(next, latestEnd); true } else false
                                    },
                                )
                            }
                        }
                        .pointerInput(trimEnabled) {
                            if (!trimEnabled) return@pointerInput
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    frozenWindow = latestWindow
                                    startRemainderPx = 0f
                                },
                                onDragEnd = {
                                    frozenWindow = null
                                    latestOnTrimFinished()
                                },
                                onDragCancel = {
                                    frozenWindow = null
                                    latestOnTrimFinished()
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    val activeWin = frozenWindow ?: latestWindow
                                    val totalPx = startRemainderPx + dragAmount
                                    val deltaMs = dragDeltaToMs(totalPx, trackWidthPx, activeWin)
                                    if (deltaMs != 0L) {
                                        startRemainderPx = 0f
                                        val nextStart = dragClipStart(latestStart, latestEnd, deltaMs)
                                        latestOnTrimLive(nextStart, latestEnd)
                                    } else {
                                        startRemainderPx = totalPx
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(10.dp)
                            .height(34.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (trimEnabled) accentColor else ruleColor),
                    )
                }

                // Draggable & accessible end handle
                val endOffsetPx = (endFraction * trackWidthPx - handleTouchPx / 2f)
                    .roundToInt()
                    .coerceIn(0, (trackWidthPx - handleTouchPx).roundToInt().coerceAtLeast(0))
                Box(
                    modifier = Modifier
                        .offset { IntOffset(endOffsetPx, 0) }
                        .width(48.dp)
                        .height(50.dp)
                        .semantics {
                            contentDescription = "Clip end handle"
                            stateDescription = formatClipTime(safeEnd)
                            if (trimEnabled) {
                                customActions = listOf(
                                    CustomAccessibilityAction("Move end 0.1 seconds earlier") {
                                        val next = dragClipEnd(latestStart, latestEnd, -100L, safeSource)
                                        if (next != latestEnd) { latestOnTrimCommit(latestStart, next); true } else false
                                    },
                                    CustomAccessibilityAction("Move end 0.1 seconds later") {
                                        val next = dragClipEnd(latestStart, latestEnd, 100L, safeSource)
                                        if (next != latestEnd) { latestOnTrimCommit(latestStart, next); true } else false
                                    },
                                    CustomAccessibilityAction("Move end 1 second earlier") {
                                        val next = dragClipEnd(latestStart, latestEnd, -1_000L, safeSource)
                                        if (next != latestEnd) { latestOnTrimCommit(latestStart, next); true } else false
                                    },
                                    CustomAccessibilityAction("Move end 1 second later") {
                                        val next = dragClipEnd(latestStart, latestEnd, 1_000L, safeSource)
                                        if (next != latestEnd) { latestOnTrimCommit(latestStart, next); true } else false
                                    },
                                )
                            }
                        }
                        .pointerInput(trimEnabled, safeSource) {
                            if (!trimEnabled) return@pointerInput
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    frozenWindow = latestWindow
                                    endRemainderPx = 0f
                                },
                                onDragEnd = {
                                    frozenWindow = null
                                    latestOnTrimFinished()
                                },
                                onDragCancel = {
                                    frozenWindow = null
                                    latestOnTrimFinished()
                                },
                                onHorizontalDrag = { _, dragAmount ->
                                    val activeWin = frozenWindow ?: latestWindow
                                    val totalPx = endRemainderPx + dragAmount
                                    val deltaMs = dragDeltaToMs(totalPx, trackWidthPx, activeWin)
                                    if (deltaMs != 0L) {
                                        endRemainderPx = 0f
                                        val nextEnd = dragClipEnd(latestStart, latestEnd, deltaMs, safeSource)
                                        latestOnTrimLive(latestStart, nextEnd)
                                    } else {
                                        endRemainderPx = totalPx
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(10.dp)
                            .height(34.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (trimEnabled) accentColor else ruleColor),
                    )
                }
            }

            // Accessible playhead scrubber for keyboard and TalkBack users
            Slider(
                value = clampedPlayhead.toFloat(),
                onValueChange = { value ->
                    onSeekRelative(value.roundToLong().coerceIn(0L, clipDurationMs))
                },
                valueRange = 0f..clipDurationMs.toFloat(),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        contentDescription = "Timeline playhead"
                        stateDescription = "${formatClipTime(clampedPlayhead)} of ${formatClipTime(clipDurationMs)}"
                    },
            )

            // Fine seek steps
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    -1_000L to "« 1s",
                    -100L to "‹ 0.1s",
                    100L to "0.1s ›",
                    1_000L to "1s »",
                ).forEach { (delta, label) ->
                    TextButton(
                        onClick = { onSeekRelative(seekPlayheadInClip(clampedPlayhead, delta, clipDurationMs)) },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .semantics {
                                contentDescription = if (delta < 0L) "Seek back ${-delta / 1000.0} seconds"
                                else "Seek forward ${delta / 1000.0} seconds"
                            },
                    ) { Text(label, maxLines = 1) }
                }
            }

            if (trimEnabled) {
                val canTrimStart = playheadSourceMs in (safeStart + 1L) until safeEnd
                val canTrimEnd = playheadSourceMs in (safeStart + 1L) until safeEnd
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = { onTrimCommit(playheadSourceMs, safeEnd) },
                        enabled = canTrimStart,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = "Set clip start to playhead" },
                    ) { Text("Start at playhead") }
                    TextButton(
                        onClick = { onTrimCommit(safeStart, playheadSourceMs) },
                        enabled = canTrimEnd,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = "Set clip end to playhead" },
                    ) { Text("End at playhead") }
                }
            }

            if (cues.isNotEmpty()) {
                activeCueIndex?.let { index ->
                    cues.getOrNull(index)?.let { activeCue ->
                        Text(
                            "Caption ${index + 1}: ${activeCue.text.replace('\n', ' ')}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AnalogColors.Ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    itemsIndexed(cues) { index, cue ->
                        val isHighlighted = index == highlightedCueIndex
                        val relTarget = (cue.startMs - safeStart).coerceIn(0L, clipDurationMs)
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isHighlighted) AnalogColors.Accent else AnalogColors.Warm,
                            border = BorderStroke(
                                1.dp,
                                if (isHighlighted) AnalogColors.Accent else AnalogColors.Rule.copy(alpha = 0.5f),
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectCaption(index, relTarget) }
                                .semantics {
                                    selected = isHighlighted
                                    contentDescription = "Jump to caption ${index + 1}, ${formatClipTime(cue.startMs)}: ${cue.text.take(40)}"
                                },
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    "#${index + 1} · ${formatClipTime(cue.startMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isHighlighted) AnalogColors.OnAccent else AnalogColors.Ink,
                                )
                                Text(
                                    cue.text.replace('\n', ' '),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isHighlighted) AnalogColors.OnAccent else AnalogColors.Muted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 150.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
