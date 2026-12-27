package io.github.dragjon.eigentone.ui


import io.github.dragjon.eigentone.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import java.util.Locale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.dragjon.eigentone.data.EarCorrection
import io.github.dragjon.eigentone.data.Processing
import io.github.dragjon.eigentone.dsp.Eq
import io.github.dragjon.eigentone.dsp.Filter
import kotlin.math.hypot
import kotlin.math.pow

private const val RANGE_DB = 18.0
private const val GHOST_MIN_DIFFERENCE_DB = 0.05
private const val CURVE_POINTS = 300
/** Every step of each decade, as on a published response chart. */
private val GRID_FREQS = listOf(20, 30, 40, 50, 60, 70, 80, 90, 100, 200, 300, 400, 500, 600, 700, 800, 900, 1000, 2000, 3000, 4000, 5000, 6000, 7000, 8000, 9000, 10000, 20000)
private val MAJOR_FREQS = setOf(100, 1000, 10000)
private val LABEL_FREQS = setOf(100, 1000, 10000)
private val GRID_DB = listOf(-12, -6, 0, 6, 12)

private fun xOf(freq: Double, width: Float) = (Eq.logPosition(freq) * width).toFloat()
private fun yOf(db: Double, height: Float, range: Double = RANGE_DB) =
    ((range - db.coerceIn(-range, range)) / (2 * range) * height).toFloat()

private fun freqAt(x: Float, width: Float) =
    Eq.logFreq((x / width).toDouble().coerceIn(0.0, 1.0))

private fun dbAt(y: Float, height: Float) =
    (RANGE_DB - y / height * 2 * RANGE_DB).coerceIn(-Eq.MAX_GAIN, Eq.MAX_GAIN)

/**
 * The filter curve with draggable nodes. Sliders below the graph offer the same control, which is
 * what makes this usable with a screen reader.
 */
@Composable
fun EqGraph(
    filters: List<Filter>,
    /** The full processing curve: the preset's filters plus tone dials and loudness. */
    curveFilters: List<Filter>,
    /** The right ear's curve while each ear differs, when [curveFilters] is then the left ear's. */
    rightCurveFilters: List<Filter>? = null,
    /** The preset as saved, drawn faintly behind the current sound while it's being edited. */
    ghostFilters: List<Filter>? = null,
    /** Measured points to mark as on an audiogram: an X for the left ear and an O for the right. */
    earMarkers: EarCorrection? = null,
    /** Read while drawing, so spectrum frames redraw the canvas without recomposing the screen. */
    spectrum: () -> FloatArray?,
    selectedId: Int?,
    /** How chosen a filter looks, from 0 to 1, read only while drawing so it can follow a swipe between filters. */
    focus: (id: Int) -> Float = { if (it == selectedId) 1f else 0f },
    dimmed: Boolean,
    onSelect: (Int) -> Unit,
    onDrag: (id: Int, freq: Double, gainDb: Double) -> Unit,
    onDragEnd: () -> Unit,
    onDragQ: (id: Int, q: Double) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    heightDp: Int = 260,
    /** An animated height, read only while laying out, so a resize doesn't rebuild the graph every frame. */
    height: (() -> androidx.compose.ui.unit.Dp)? = null,
    rangeDb: Double = RANGE_DB,
    /** When this changes, such as the preset, the curves glide to their new shape. */
    morphKey: Any? = null,
    /** Room kept clear at the top left, such as for an info button over the graph, which the ear legend moves past. */
    legendInsetDp: Int = 0,
    /** Another sound's curve to compare with, drawn dashed in plain text colour so it can't be taken for an ear. */
    overlay: List<Filter>? = null,
) {
    val currentFilters by rememberUpdatedState(filters)
    val currentSelected by rememberUpdatedState(selectedId)
    val dragQ by rememberUpdatedState(onDragQ)
    val editing = filters.firstOrNull { it.id == selectedId }
    val editingType = editing?.let { filterTypeLabel(it.type) }.orEmpty()
    val editingText = editing?.let { f ->
        buildList {
            if (editingType.isNotEmpty()) add(editingType)
            add(formatGraphHz(f.freq))
            if (f.type.hasGain) add(signedDb(f.gainDb))
            if (!(f.type.hasSlope && Eq.slopeOf(f) == 6)) add(String.format(Locale.US, "Q %.2f", f.q))
        }.joinToString("  ")
    }.orEmpty()
    // Room for every label, as the default of 8 laid each one out again on every draw.
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val labelStyle = ChartLabel.copy(color = Palette.TextDim)
    val accent = when {
        dimmed -> Palette.TextDim
        rightCurveFilters != null -> Palette.LeftEar
        // The sound itself, in the second accent, so it stands out from the controls (user decision).
        else -> Palette.Accent
    }
    // Curves only change when filters do, so spectrum redraws don't recalculate them.
    val curve = remember(curveFilters) {
        DoubleArray(CURVE_POINTS + 1) { i -> Eq.curveDb(curveFilters, Eq.logFreq(i.toDouble() / CURVE_POINTS)) }
    }
    val rightCurve = remember(rightCurveFilters) {
        rightCurveFilters?.let { right ->
            DoubleArray(CURVE_POINTS + 1) { i -> Eq.curveDb(right, Eq.logFreq(i.toDouble() / CURVE_POINTS)) }
        }
    }
    val shownCurve = rememberMorphed(curve, morphKey)
    val shownRight = rememberMorphed(rightCurve ?: curve, morphKey)
    val rightColour = if (dimmed) Palette.TextDim else Palette.RightEar
    // The curve's handles, in its accent, so they read as part of it (user decision).
    val nodeColour = if (dimmed) Palette.TextDim else Palette.Accent
    // Some edits don't change the curve, such as the compressor, and then there's nothing to show.
    val ghost = remember(ghostFilters, curve, rightCurve) {
        ghostFilters?.let { saved ->
            DoubleArray(CURVE_POINTS + 1) { i -> Eq.curveDb(saved, Eq.logFreq(i.toDouble() / CURVE_POINTS)) }
        }?.takeIf { saved ->
            saved.indices.any { i ->
                kotlin.math.abs(saved[i] - curve[i]) > GHOST_MIN_DIFFERENCE_DB ||
                    (rightCurve != null && kotlin.math.abs(saved[i] - rightCurve[i]) > GHOST_MIN_DIFFERENCE_DB)
            }
        }
    }
    val overlayCurve = remember(overlay) {
        overlay?.let { other -> DoubleArray(CURVE_POINTS + 1) { i -> Eq.curveDb(other, Eq.logFreq(i.toDouble() / CURVE_POINTS)) } }
    }
    // Each filter's own curve, worked out the first time it's drawn.
    val ownCurves = remember(filters) { HashMap<Int, DoubleArray>() }

    androidx.compose.foundation.layout.Box(
        modifier
            .fillMaxWidth()
            .then(if (height == null) Modifier.height(heightDp.dp) else Modifier.then(AnimatedHeight(height)))
            .semantics {
                contentDescription = if (rightCurveFilters == null) {
                    appText(R.string.ui_equaliser_curve_use_the_filter_controls)
                } else {
                    appText(R.string.ui_equaliser_curves_with_a_separate_curve)
                }
            }
            .pointerInput(Unit) {
                val touchRadius = 32.dp.toPx()
                val edgePad = EDGE_PAD_DP.dp.toPx()
                val moveOffset = MOVE_OFFSET_DP.dp.toPx()
                val qBase = Q_BASE_DP.dp.toPx()
                val qTravel = Q_TRAVEL_DP.dp.toPx()
                val handleGrab = HANDLE_GRAB_DP.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    val selected = currentFilters.firstOrNull { it.id == currentSelected }
                    val geom = selected?.let { filterGeometry(it, w, h, edgePad, moveOffset, qBase, qTravel) }
                    val onQ = geom?.q != null && (down.position - geom.q).getDistance() <= handleGrab
                    val onMove = geom != null && (down.position - geom.move).getDistance() <= handleGrab
                    if (selected != null && geom != null && onQ) {
                        down.consume()
                        var moved = false
                        val startQ = qNorm(selected.q)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!moved && (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) moved = true
                            if (moved && change.position != change.previousPosition) {
                                val t = (startQ + (change.position.x - down.position.x) / qTravel).coerceIn(0.0, 1.0)
                                dragQ(selected.id, qFromNorm(t))
                            }
                            change.consume()
                            if (!change.pressed) break
                        }
                        if (moved) onDragEnd()
                        return@awaitEachGesture
                    }
                    if (selected != null && geom != null && onMove) {
                        down.consume()
                        var moved = false
                        val startLog = Eq.logPosition(selected.freq)
                        val startGain = selected.gainDb
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!moved && (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) moved = true
                            if (moved && change.position != change.previousPosition) {
                                val dx = change.position.x - down.position.x
                                val dy = change.position.y - down.position.y
                                val freq = Eq.logFreq((startLog + (dx / w).toDouble()).coerceIn(0.0, 1.0))
                                val gain = if (selected.type.hasGain) {
                                    (startGain - (dy / h).toDouble() * 2 * rangeDb).coerceIn(-Eq.MAX_GAIN, Eq.MAX_GAIN)
                                } else {
                                    startGain
                                }
                                onDrag(selected.id, freq, gain)
                            }
                            change.consume()
                            if (!change.pressed) break
                        }
                        if (moved) onDragEnd()
                        return@awaitEachGesture
                    }
                    val distances = currentFilters.map { f ->
                        val fx = xOf(f.freq, w)
                        val fy = yOf(if (f.type.hasGain) f.gainDb else 0.0, h)
                        f to hypot(fx - down.position.x, fy - down.position.y)
                    }
                    // A touch on the active knob's own dot takes it, even over another knob beneath. Its halo lets a
                    // touch through to a knob nearer the touch, so a knob just under the halo can still be picked
                    // (user decision, replacing the halo taking every touch).
                    val onActive = distances.firstOrNull { (f, d) -> f.id == currentSelected && d <= ACTIVE_GRAB_DP.dp.toPx() }
                    val hit = (onActive ?: distances.filter { it.second <= touchRadius }.minByOrNull { it.second })
                        ?.first
                        ?: return@awaitEachGesture

                    down.consume()
                    onSelect(hit.id)
                    var moved = false
                    // Where on the point the finger landed, so it moves by as much as the finger does. Without this a
                    // touch beside a point threw it to the finger, and a tap to choose one could change the sound.
                    val offX = xOf(hit.freq, w) - down.position.x
                    val offY = yOf(if (hit.type.hasGain) hit.gainDb else 0.0, h) - down.position.y
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        // Apply before checking for lift: on a slow frame the final move and the
                        // lift arrive together, and skipping it would lose the end of the drag.
                        if (!moved && (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) moved = true
                        if (moved && change.position != change.previousPosition) {
                            onDrag(hit.id, freqAt(change.position.x + offX, w), dbAt(change.position.y + offY, h))
                        }
                        change.consume()
                        if (!change.pressed) break
                    }
                    if (moved) onDragEnd()
                }
            },
    ) {
        // On a layer of its own, so the spectrum moving doesn't redraw the grid, curves and labels over it, about 20
        // times a second.
        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
            val w = size.width
            val h = size.height
            val bands = spectrum() ?: return@Canvas
            val barWidth = w / bands.size
            // Quiet grey, so the spectrum reads as one moving shape behind the curve rather than competing with it.
            bands.forEachIndexed { i, level ->
                if (level > 0f) {
                    val barHeight = level * h
                    drawRect(
                        Palette.TextDim.copy(alpha = 0.22f),
                        topLeft = Offset(i * barWidth, h - barHeight),
                        size = Size(barWidth * 0.8f, barHeight),
                    )
                }
            }
        }
        // The chosen filter's own curve, and the points further down, have layers of their own too, so a swipe between
        // filters redraws only those.
        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
            filters.forEach { f ->
                val shown = if (f.enabled) focus(f.id) else 0f
                if (shown <= 0f) return@forEach
                val points = ownCurves.getOrPut(f.id) {
                    DoubleArray(CURVE_POINTS + 1) { i -> Eq.filterDb(f, Eq.logFreq(i.toDouble() / CURVE_POINTS)) }
                }
                val single = Path()
                points.forEachIndexed { i, db ->
                    val x = size.width * i / CURVE_POINTS
                    val y = yOf(db, size.height)
                    if (i == 0) single.moveTo(x, y) else single.lineTo(x, y)
                }
                drawPath(single, Palette.TextDim, alpha = shown, style = Stroke(width = 1.5.dp.toPx()))
            }
        }
        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
        val w = size.width
        val h = size.height

        GRID_FREQS.forEach { freq ->
            val x = xOf(freq.toDouble(), w)
            val major = freq in MAJOR_FREQS
            drawLine(if (major) Palette.Track else Palette.Line, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
        }
        val gridDb = GRID_DB.filter { kotlin.math.abs(it) < rangeDb }
        gridDb.forEach { db ->
            val y = yOf(db.toDouble(), h, rangeDb)
            drawLine(
                if (db == 0) Palette.Outline else Palette.Line,
                Offset(0f, y), Offset(w, y), strokeWidth = 1f,
            )
        }

        val zeroY = yOf(0.0, h, rangeDb)
        val curvePath = Path()
        val fill = Path().apply { moveTo(0f, zeroY) }
        shownCurve.forEachIndexed { i, db ->
            val x = w * i / CURVE_POINTS
            val y = yOf(db, h, rangeDb)
            if (i == 0) curvePath.moveTo(x, y) else curvePath.lineTo(x, y)
            fill.lineTo(x, y)
        }
        fill.lineTo(w, zeroY)
        fill.close()

        ghost?.let { points ->
            val saved = Path()
            points.forEachIndexed { i, db ->
                val x = w * i / CURVE_POINTS
                val y = yOf(db, h, rangeDb)
                if (i == 0) saved.moveTo(x, y) else saved.lineTo(x, y)
            }
            drawPath(saved, Palette.Outline, style = Stroke(width = 1.5.dp.toPx()))
        }

        // An even, see-through fill between the curve and 0 dB (user decision), so how much the EQ changes
        // reads at a glance while the spectrum shows through. Left out when the ears differ, to keep their colours apart.
        if (rightCurve == null) drawPath(fill, accent.copy(alpha = FILL_EVEN_ALPHA))
        overlayCurve?.let { points ->
            val other = Path()
            points.forEachIndexed { i, db ->
                val x = w * i / CURVE_POINTS
                val y = yOf(db, h, rangeDb)
                if (i == 0) other.moveTo(x, y) else other.lineTo(x, y)
            }
            val dash = 5.dp.toPx()
            drawPath(other, Palette.Text, style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash * 0.7f))))
        }
        drawPath(curvePath, accent, style = Stroke(width = 2.dp.toPx()))

        if (rightCurve != null) shownRight.let { points ->
            val right = Path()
            points.forEachIndexed { i, db ->
                val x = w * i / CURVE_POINTS
                val y = yOf(db, h, rangeDb)
                if (i == 0) right.moveTo(x, y) else right.lineTo(x, y)
            }
            val dash = 6.dp.toPx()
            drawPath(
                right,
                rightColour,
                style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))),
            )
        }

        earMarkers?.let { ears ->
            val mark = 5.dp.toPx()
            val stroke = 2.dp.toPx()
            ears.left.forEach { point ->
                val c = Offset(xOf(point.hz, w), yOf(point.db, h, rangeDb))
                drawLine(Palette.LeftEar, Offset(c.x - mark, c.y - mark), Offset(c.x + mark, c.y + mark), stroke)
                drawLine(Palette.LeftEar, Offset(c.x - mark, c.y + mark), Offset(c.x + mark, c.y - mark), stroke)
            }
            ears.right.forEach { point ->
                drawCircle(Palette.RightEar, mark, Offset(xOf(point.hz, w), yOf(point.db, h, rangeDb)), style = Stroke(stroke))
            }
        }

        // Labels go over the curve on a backing, so the curve can never make them unreadable.
        fun label(text: String, x: Float, y: Float, style: TextStyle = labelStyle) {
            val measured = measurer.measure(text, style)
            val pad = 3.dp.toPx()
            val left = x.coerceIn(0f, w - measured.size.width - pad * 2)
            val top = y.coerceIn(0f, h - measured.size.height - pad)
            drawRoundRect(
                Palette.Surface.copy(alpha = 0.85f),
                topLeft = Offset(left, top),
                size = Size(measured.size.width + pad * 2, measured.size.height + pad),
                cornerRadius = CornerRadius(pad),
            )
            drawText(measured, topLeft = Offset(left + pad, top + pad / 2))
        }
        LABEL_FREQS.forEach { freq ->
            label(if (freq >= 1000) "${freq / 1000} kHz" else "$freq Hz", xOf(freq.toDouble(), w) + 2f, h)
        }
        gridDb.filter { it != 0 }.forEach { db ->
            label(if (db > 0) "+$db" else "$db", 4f, yOf(db.toDouble(), h, rangeDb) + 2f)
        }
        if (ghost != null) label(appText(R.string.ui_saved_2), w * 0.42f, 4f)
        if (rightCurve != null) {
            val rightStyle = labelStyle.copy(color = rightColour)
            val rightLabel = measurer.measure(appText(R.string.ui_right_ear), rightStyle).size.width + 8.dp.toPx()
            val mark = 4.dp.toPx()
            val stroke = 1.5.dp.toPx()
            val markY = 12.dp.toPx()
            val inset = legendInsetDp.dp.toPx()
            val leftX = 10.dp.toPx() + inset
            drawLine(accent, Offset(leftX - mark, markY - mark), Offset(leftX + mark, markY + mark), stroke)
            drawLine(accent, Offset(leftX - mark, markY + mark), Offset(leftX + mark, markY - mark), stroke)
            label(appText(R.string.ui_left_ear), 18.dp.toPx() + inset, 4f, labelStyle.copy(color = accent))
            label(appText(R.string.ui_right_ear), w - rightLabel - 18.dp.toPx(), 4f, rightStyle)
            drawCircle(rightColour, mark, Offset(w - 10.dp.toPx(), markY), style = Stroke(stroke))
        }

        }
        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
        val w = size.width
        val h = size.height
        val geom = editing?.let {
            filterGeometry(
                it, w, h, EDGE_PAD_DP.dp.toPx(), MOVE_OFFSET_DP.dp.toPx(),
                Q_BASE_DP.dp.toPx(), Q_TRAVEL_DP.dp.toPx(),
            )
        }
        if (editing != null && geom != null) {
            val stem = Palette.Accent.copy(alpha = if (editing.enabled) 0.55f else 0.3f)
            drawLine(stem, geom.node, geom.move, strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
            geom.q?.let { drawLine(stem, geom.node, it, strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round) }
        }
        // The active knob last, so it's always on top of the others, the curve and the labels (user decision).
        filters.map { it to focus(it.id) }.sortedBy { it.second }.forEach { (f, shown) ->
            val center = Offset(xOf(f.freq, w), yOf(if (f.type.hasGain) f.gainDb else 0.0, h))
            val radius = (6 + 3 * shown).dp.toPx()
            when {
                !f.enabled -> drawCircle(Palette.TextDim, radius, center, style = Stroke(1.5.dp.toPx()))
                // Fills in, and grows its halo, as it becomes the active one.
                else -> {
                    if (shown > 0f) drawCircle(nodeColour.copy(alpha = 0.25f * shown), radius * 2f, center)
                    if (shown < 1f) {
                        drawCircle(Palette.Background, radius, center)
                        drawCircle(nodeColour, radius, center, style = Stroke(2.dp.toPx()))
                    }
                    if (shown > 0f) drawCircle(nodeColour.copy(alpha = shown), radius, center)
                }
            }
            // A filter on one channel only says which, beside its node.
            if (f.channel != io.github.dragjon.eigentone.dsp.FilterChannel.BOTH) {
                val side = measurer.measure(
                    appText(if (f.channel == io.github.dragjon.eigentone.dsp.FilterChannel.LEFT) R.string.ui_channel_left_short else R.string.ui_channel_right_short),
                    labelStyle.copy(color = nodeColour),
                )
                drawText(side, topLeft = Offset(center.x + radius + 2.dp.toPx(), center.y - radius - side.size.height / 2))
            }
        }
        if (editing != null && geom != null) {
            val handleColour = if (editing.enabled) Palette.Accent else Palette.Accent.copy(alpha = 0.6f)
            val ink = Palette.OnAccent
            val moveRadius = MOVE_HANDLE_RADIUS_DP.dp.toPx()
            drawCircle(handleColour, moveRadius, geom.move)
            val dot = 1.3.dp.toPx()
            val dotOff = 2.7.dp.toPx()
            for (dx in listOf(-dotOff, dotOff)) {
                for (dy in listOf(-dotOff, dotOff)) drawCircle(ink, dot, geom.move + Offset(dx, dy))
            }
            geom.q?.let { q ->
                val qw = Q_HANDLE_W_DP.dp.toPx()
                val qh = Q_HANDLE_H_DP.dp.toPx()
                drawRoundRect(
                    handleColour,
                    topLeft = Offset(q.x - qw / 2, q.y - qh / 2),
                    size = Size(qw, qh),
                    cornerRadius = CornerRadius(qh / 2),
                )
                val aw = 4.5.dp.toPx()
                val ah = 3.dp.toPx()
                val stroke = 1.5.dp.toPx()
                drawLine(ink, Offset(q.x - aw, q.y), Offset(q.x + aw, q.y), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(ink, Offset(q.x - aw, q.y), Offset(q.x - aw + 3.dp.toPx(), q.y - ah), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(ink, Offset(q.x - aw, q.y), Offset(q.x - aw + 3.dp.toPx(), q.y + ah), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(ink, Offset(q.x + aw, q.y), Offset(q.x + aw - 3.dp.toPx(), q.y - ah), strokeWidth = stroke, cap = StrokeCap.Round)
                drawLine(ink, Offset(q.x + aw, q.y), Offset(q.x + aw - 3.dp.toPx(), q.y + ah), strokeWidth = stroke, cap = StrokeCap.Round)
            }
            if (editingText.isNotEmpty()) {
                val style = Readout.copy(fontSize = 11.sp, lineHeight = 14.sp, color = Palette.Text)
                val measured = measurer.measure(editingText, style)
                val padH = 6.dp.toPx()
                val padV = 4.dp.toPx()
                val chipW = measured.size.width + padH * 2
                val chipH = measured.size.height + padV * 2
                val margin = 3.dp.toPx()
                val gap = 8.dp.toPx()
                val left = (geom.node.x - chipW / 2).coerceIn(margin, (w - chipW - margin).coerceAtLeast(margin))
                val wanted = if (geom.node.y - chipH - gap >= margin) geom.node.y - chipH - gap else geom.move.y + MOVE_HANDLE_RADIUS_DP.dp.toPx() + gap
                val top = wanted.coerceIn(margin, (h - chipH - margin).coerceAtLeast(margin))
                drawText(measured, topLeft = Offset(left + padH, top + padV))
            }
        }
        }
    }
}


@Composable
private fun filterTypeLabel(type: io.github.dragjon.eigentone.dsp.FilterType): String = stringResource(
    when (type) {
        io.github.dragjon.eigentone.dsp.FilterType.BELL -> R.string.ui_bell
        io.github.dragjon.eigentone.dsp.FilterType.LOW_SHELF -> R.string.ui_low_shelf
        io.github.dragjon.eigentone.dsp.FilterType.HIGH_SHELF -> R.string.ui_high_shelf
        io.github.dragjon.eigentone.dsp.FilterType.TILT -> R.string.ui_tilt
        io.github.dragjon.eigentone.dsp.FilterType.HIGH_PASS -> R.string.ui_high_pass
        io.github.dragjon.eigentone.dsp.FilterType.LOW_PASS -> R.string.ui_low_pass
        io.github.dragjon.eigentone.dsp.FilterType.NOTCH -> R.string.ui_notch
        io.github.dragjon.eigentone.dsp.FilterType.BAND_PASS -> R.string.ui_band_pass
        io.github.dragjon.eigentone.dsp.FilterType.CURVE -> R.string.ui_bell
    },
)

private fun formatGraphHz(hz: Double): String =
    if (hz >= 1000) String.format(Locale.US, "%.2f kHz", hz / 1000) else String.format(Locale.US, "%.0f Hz", hz)

private fun qNorm(q: Double): Double =
    (kotlin.math.ln(q.coerceIn(Eq.MIN_Q, Eq.MAX_Q) / Eq.MIN_Q) / kotlin.math.ln(Eq.MAX_Q / Eq.MIN_Q))

private fun qFromNorm(t: Double): Double = Eq.MIN_Q * (Eq.MAX_Q / Eq.MIN_Q).pow(t)

private data class FilterGeometry(val node: Offset, val move: Offset, val q: Offset?)

private fun filterGeometry(
    f: Filter,
    w: Float,
    h: Float,
    edgePad: Float,
    moveOffset: Float,
    qBase: Float,
    qTravel: Float,
): FilterGeometry {
    val node = Offset(xOf(f.freq, w), yOf(if (f.type.hasGain) f.gainDb else 0.0, h))
    val move = Offset(
        node.x.coerceIn(edgePad, (w - edgePad).coerceAtLeast(edgePad)),
        (node.y + moveOffset).coerceIn(edgePad, (h - edgePad).coerceAtLeast(edgePad)),
    )
    val qEditable = !(f.type.hasSlope && Eq.slopeOf(f) == 6)
    val q = if (!qEditable) {
        null
    } else {
        val side = if (node.x <= w / 2f) 1f else -1f
        val offset = qBase + qNorm(f.q).toFloat() * qTravel
        Offset(
            (node.x + side * offset).coerceIn(edgePad, (w - edgePad).coerceAtLeast(edgePad)),
            node.y.coerceIn(edgePad, (h - edgePad).coerceAtLeast(edgePad)),
        )
    }
    return FilterGeometry(node, move, q)
}

private const val EDGE_PAD_DP = 20f
private const val MOVE_OFFSET_DP = 36f
private const val Q_BASE_DP = 28f
private const val Q_TRAVEL_DP = 64f
private const val HANDLE_GRAB_DP = 22f
private const val MOVE_HANDLE_RADIUS_DP = 10f
private const val Q_HANDLE_W_DP = 28f
private const val Q_HANDLE_H_DP = 16f

/** What ear correction changes, on its own. Zoomed in, because these changes are small next to a whole sound. */
@Composable
fun EarCurvesGraph(ears: EarCorrection, modifier: Modifier = Modifier, rangeDb: Double = EAR_GRAPH_RANGE_DB, markers: Boolean = false) {
    val (left, right) = remember(ears) { Processing.earCurves(emptyList(), ears) }
    EqGraph(
        filters = emptyList(),
        curveFilters = left,
        rightCurveFilters = right,
        spectrum = { null },
        selectedId = null,
        dimmed = !ears.enabled,
        onSelect = {},
        onDrag = { _, _, _ -> },
        onDragEnd = {},
        modifier = modifier,
        heightDp = 130,
        rangeDb = rangeDb,
        earMarkers = if (markers) ears else null,
    )
}

private const val EAR_GRAPH_RANGE_DB = 8.0

/** How strong the wash under the main curve is at the graph's top and bottom edges. */
private const val FILL_EVEN_ALPHA = 0.18f

/**
 * A height that changes while animating, read only while measuring, so a resize relays out and redraws the
 * graph rather than rebuilding it every frame. It reports that height as its natural size too, so a panel
 * that sizes itself to the graph follows it.
 */
private class AnimatedHeight(val height: () -> androidx.compose.ui.unit.Dp) : androidx.compose.ui.layout.LayoutModifier {
    override fun androidx.compose.ui.layout.MeasureScope.measure(
        measurable: androidx.compose.ui.layout.Measurable,
        constraints: androidx.compose.ui.unit.Constraints,
    ): androidx.compose.ui.layout.MeasureResult {
        val px = height().roundToPx().coerceIn(constraints.minHeight, constraints.maxHeight)
        val placeable = measurable.measure(constraints.copy(minHeight = px, maxHeight = px))
        return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    override fun androidx.compose.ui.layout.IntrinsicMeasureScope.minIntrinsicHeight(
        measurable: androidx.compose.ui.layout.IntrinsicMeasurable,
        width: Int,
    ): Int = height().roundToPx()

    override fun androidx.compose.ui.layout.IntrinsicMeasureScope.maxIntrinsicHeight(
        measurable: androidx.compose.ui.layout.IntrinsicMeasurable,
        width: Int,
    ): Int = height().roundToPx()
}

/** How far from the active knob's centre a touch takes it over any other: its dot, 9 dp, and a little more. */
private const val ACTIVE_GRAB_DP = 11
