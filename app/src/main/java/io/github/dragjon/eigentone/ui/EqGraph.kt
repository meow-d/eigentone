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
    curveFilters: List<Filter>,
    rightCurveFilters: List<Filter>? = null,
    ghostFilters: List<Filter>? = null,
    earMarkers: EarCorrection? = null,
    spectrum: () -> FloatArray?,
    selectedId: Int?,
    focus: (id: Int) -> Float = { if (it == selectedId) 1f else 0f },
    dimmed: Boolean,
    onSelect: (Int) -> Unit,
    onDeselect: () -> Unit = {},
    onDrag: (id: Int, freq: Double, gainDb: Double) -> Unit,
    onDragEnd: () -> Unit,
    onDragQ: (id: Int, q: Double) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    heightDp: Int = 260,
    height: (() -> androidx.compose.ui.unit.Dp)? = null,
    rangeDb: Double = RANGE_DB,
    morphKey: Any? = null,
    legendInsetDp: Int = 0,
    overlay: List<Filter>? = null,
    editingRoom: Boolean = false,
) {
    val currentFilters by rememberUpdatedState(filters)
    val currentSelected by rememberUpdatedState(selectedId)
    val dragQ by rememberUpdatedState(onDragQ)
    val deselect by rememberUpdatedState(onDeselect)
    val editing = filters.firstOrNull { it.id == selectedId }
    val editingType = editing?.let { filterTypeLabel(it.type) }.orEmpty()
    val editingText = editing?.let { f ->
        buildList {
            if (editingType.isNotEmpty()) add(editingType)
            add(formatGraphHz(f.freq))
            if (f.type.hasGain) add(signedDb(f.gainDb))
            if (f.qEditable) add(String.format(Locale.US, "Q %.2f", f.q))
        }.joinToString("  ")
    }.orEmpty()
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val labelStyle = ChartLabel.copy(color = Palette.TextDim)
    val leftColour = when {
        dimmed -> Palette.TextDim
        rightCurveFilters != null -> Palette.LeftEar
        else -> Palette.Text
    }
    val curveColour = if (dimmed) Palette.TextDim else Palette.Text
    val fillColour = when {
        dimmed -> Palette.TextDim
        rightCurveFilters != null -> Palette.LeftEar
        else -> Palette.Accent
    }
    val selectedColour = if (dimmed) Palette.TextDim else Palette.Accent
    val ghostColour = if (dimmed) Palette.TextDim.copy(alpha = 0.35f) else Palette.Accent.copy(alpha = 0.2f)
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
    val nodeColour = if (dimmed) Palette.TextDim else Palette.Accent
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
            .pointerInput(editingRoom, rangeDb) {
                val touchRadius = 32.dp.toPx()
                val handleGrab = HANDLE_GRAB_DP.dp.toPx()
                val edgeX = EDGE_PAD_X_DP.dp.toPx()
                val edgeY = EDGE_PAD_Y_DP.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    val padX = if (editingRoom) PLOT_PAD_X_DP.dp.toPx() else 0f
                    val padY = if (editingRoom) PLOT_PAD_Y_DP.dp.toPx() else 0f
                    val plotW = (w - 2 * padX).coerceAtLeast(1f)
                    val plotH = (h - 2 * padY).coerceAtLeast(1f)
                    fun gx(freq: Double) = padX + xOf(freq, plotW)
                    fun gy(db: Double) = padY + yOf(db, plotH, rangeDb)
                    fun freqOf(x: Float) = freqAt((x - padX).coerceIn(0f, plotW), plotW)
                    fun dbOf(y: Float) = (rangeDb - ((y - padY) / plotH).toDouble() * 2 * rangeDb).coerceIn(-Eq.MAX_GAIN, Eq.MAX_GAIN)
                    val selected = currentFilters.firstOrNull { it.id == currentSelected }
                    val geom = selected?.let {
                        filterGeometry(
                            it, padX, padY, plotW, plotH, w, h, rangeDb,
                            edgeX, edgeY, FREQ_HANDLE_OFFSET_DP.dp.toPx(), GAIN_HANDLE_OFFSET_DP.dp.toPx(),
                            Q_BASE_DP.dp.toPx(), Q_TRAVEL_DP.dp.toPx(),
                        )
                    }
                    val onQ = geom?.q != null && (down.position - geom.q).getDistance() <= handleGrab
                    val onGain = geom?.gain != null && (down.position - geom.gain).getDistance() <= handleGrab
                    val onFreq = geom != null && (down.position - geom.freq).getDistance() <= handleGrab
                    if (selected != null && geom != null && onQ) {
                        down.consume()
                        var moved = false
                        val startQ = qNorm(selected.q)
                        val travel = Q_TRAVEL_DP.dp.toPx()
                        val qSide = if (geom.node.x <= w / 2f) 1f else -1f
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!moved && (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) moved = true
                            if (moved && change.position != change.previousPosition) {
                                val t = (startQ + (change.position.x - down.position.x) * qSide / travel).coerceIn(0.0, 1.0)
                                dragQ(selected.id, qFromNorm(t))
                            }
                            change.consume()
                            if (!change.pressed) break
                        }
                        if (moved) onDragEnd()
                        return@awaitEachGesture
                    }
                    if (selected != null && geom != null && onGain) {
                        down.consume()
                        var moved = false
                        val startGain = selected.gainDb
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!moved && (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) moved = true
                            if (moved && change.position != change.previousPosition) {
                                val dy = change.position.y - down.position.y
                                val gain = (startGain - (dy / plotH).toDouble() * 2 * rangeDb).coerceIn(-Eq.MAX_GAIN, Eq.MAX_GAIN)
                                onDrag(selected.id, selected.freq, gain)
                            }
                            change.consume()
                            if (!change.pressed) break
                        }
                        if (moved) onDragEnd()
                        return@awaitEachGesture
                    }
                    if (selected != null && geom != null && onFreq) {
                        down.consume()
                        var moved = false
                        val startLog = Eq.logPosition(selected.freq)
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!moved && (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) moved = true
                            if (moved && change.position != change.previousPosition) {
                                val dx = change.position.x - down.position.x
                                val freq = Eq.logFreq((startLog + (dx / plotW).toDouble()).coerceIn(0.0, 1.0))
                                onDrag(selected.id, freq, selected.gainDb)
                            }
                            change.consume()
                            if (!change.pressed) break
                        }
                        if (moved) onDragEnd()
                        return@awaitEachGesture
                    }
                    val distances = currentFilters.map { f ->
                        val fx = gx(f.freq)
                        val fy = gy(if (f.type.hasGain) f.gainDb else 0.0)
                        f to hypot(fx - down.position.x, fy - down.position.y)
                    }
                    val onActive = distances.firstOrNull { (f, d) -> f.id == currentSelected && d <= ACTIVE_GRAB_DP.dp.toPx() }
                    val hit = (onActive ?: distances.filter { it.second <= touchRadius }.minByOrNull { it.second })?.first
                    if (hit == null) {
                        var moved = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if ((change.position - down.position).getDistance() >= viewConfiguration.touchSlop) moved = true
                            if (!change.pressed) break
                        }
                        if (!moved) deselect()
                        return@awaitEachGesture
                    }
                    down.consume()
                    onSelect(hit.id)
                    var moved = false
                    val offX = gx(hit.freq) - down.position.x
                    val offY = gy(if (hit.type.hasGain) hit.gainDb else 0.0) - down.position.y
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!moved && (change.position - down.position).getDistance() >= viewConfiguration.touchSlop) moved = true
                        if (moved && change.position != change.previousPosition) {
                            onDrag(hit.id, freqOf(change.position.x + offX), dbOf(change.position.y + offY))
                        }
                        change.consume()
                        if (!change.pressed) break
                    }
                    if (moved) onDragEnd()
                }
            },
    ) {
        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
            val w = size.width
            val h = size.height
            val padX = if (editingRoom) PLOT_PAD_X_DP.dp.toPx() else 0f
            val padY = if (editingRoom) PLOT_PAD_Y_DP.dp.toPx() else 0f
            val plotW = (w - 2 * padX).coerceAtLeast(1f)
            val plotH = (h - 2 * padY).coerceAtLeast(1f)
            val bands = spectrum() ?: return@Canvas
            val barWidth = plotW / bands.size
            bands.forEachIndexed { i, level ->
                if (level > 0f) {
                    val barHeight = level * plotH
                    drawRect(
                        Palette.TextDim.copy(alpha = 0.22f),
                        topLeft = Offset(padX + i * barWidth, padY + plotH - barHeight),
                        size = Size(barWidth * 0.8f, barHeight),
                    )
                }
            }
        }
        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
            val w = size.width
            val h = size.height
            val padX = if (editingRoom) PLOT_PAD_X_DP.dp.toPx() else 0f
            val padY = if (editingRoom) PLOT_PAD_Y_DP.dp.toPx() else 0f
            val plotW = (w - 2 * padX).coerceAtLeast(1f)
            val plotH = (h - 2 * padY).coerceAtLeast(1f)
            filters.forEach { f ->
                val shown = if (f.enabled) focus(f.id) else 0f
                if (shown <= 0f) return@forEach
                val points = ownCurves.getOrPut(f.id) {
                    DoubleArray(CURVE_POINTS + 1) { i -> Eq.filterDb(f, Eq.logFreq(i.toDouble() / CURVE_POINTS)) }
                }
                val single = Path()
                points.forEachIndexed { i, db ->
                    val x = padX + plotW * i / CURVE_POINTS
                    val y = padY + yOf(db, plotH, rangeDb)
                    if (i == 0) single.moveTo(x, y) else single.lineTo(x, y)
                }
                drawPath(single, selectedColour, alpha = shown, style = Stroke(width = 1.25.dp.toPx()))
            }
        }
        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
            val w = size.width
            val h = size.height
            val padX = if (editingRoom) PLOT_PAD_X_DP.dp.toPx() else 0f
            val padY = if (editingRoom) PLOT_PAD_Y_DP.dp.toPx() else 0f
            val plotW = (w - 2 * padX).coerceAtLeast(1f)
            val plotH = (h - 2 * padY).coerceAtLeast(1f)
            fun gx(freq: Double) = padX + xOf(freq, plotW)
            fun gy(db: Double) = padY + yOf(db, plotH, rangeDb)
            val plotRight = padX + plotW
            val plotBottom = padY + plotH
            GRID_FREQS.forEach { freq ->
                val x = gx(freq.toDouble())
                drawLine(if (freq in MAJOR_FREQS) Palette.Track else Palette.Line, Offset(x, padY), Offset(x, plotBottom), strokeWidth = 1f)
            }
            val gridDb = GRID_DB.filter { kotlin.math.abs(it) < rangeDb }
            gridDb.forEach { db ->
                val y = gy(db.toDouble())
                drawLine(
                    if (db == 0) Palette.Outline else Palette.Line,
                    Offset(padX, y), Offset(plotRight, y), strokeWidth = 1f,
                )
            }
            val zeroY = gy(0.0)
            val curvePath = Path()
            val fill = Path().apply { moveTo(padX, zeroY) }
            shownCurve.forEachIndexed { i, db ->
                val x = padX + plotW * i / CURVE_POINTS
                val y = gy(db)
                if (i == 0) curvePath.moveTo(x, y) else curvePath.lineTo(x, y)
                fill.lineTo(x, y)
            }
            fill.lineTo(plotRight, zeroY)
            fill.close()
            ghost?.let { points ->
                val saved = Path()
                points.forEachIndexed { i, db ->
                    val x = padX + plotW * i / CURVE_POINTS
                    val y = gy(db)
                    if (i == 0) saved.moveTo(x, y) else saved.lineTo(x, y)
                }
                drawPath(saved, ghostColour, style = Stroke(width = 1.5.dp.toPx()))
            }
            if (rightCurve == null) drawPath(fill, fillColour.copy(alpha = FILL_EVEN_ALPHA))
            overlayCurve?.let { points ->
                val other = Path()
                points.forEachIndexed { i, db ->
                    val x = padX + plotW * i / CURVE_POINTS
                    val y = gy(db)
                    if (i == 0) other.moveTo(x, y) else other.lineTo(x, y)
                }
                val dash = 5.dp.toPx()
                drawPath(other, Palette.Text, style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash * 0.7f))))
            }
            drawPath(curvePath, curveColour, style = Stroke(width = 2.5.dp.toPx()))
            if (rightCurve != null) shownRight.let { points ->
                val right = Path()
                points.forEachIndexed { i, db ->
                    val x = padX + plotW * i / CURVE_POINTS
                    val y = gy(db)
                    if (i == 0) right.moveTo(x, y) else right.lineTo(x, y)
                }
                val dash = 6.dp.toPx()
                drawPath(right, rightColour, style = Stroke(width = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
            }
            earMarkers?.let { ears ->
                val mark = 5.dp.toPx()
                val stroke = 2.dp.toPx()
                ears.left.forEach { point ->
                    val c = Offset(gx(point.hz), gy(point.db))
                    drawLine(Palette.LeftEar, Offset(c.x - mark, c.y - mark), Offset(c.x + mark, c.y + mark), stroke)
                    drawLine(Palette.LeftEar, Offset(c.x - mark, c.y + mark), Offset(c.x + mark, c.y - mark), stroke)
                }
                ears.right.forEach { point ->
                    drawCircle(Palette.RightEar, mark, Offset(gx(point.hz), gy(point.db)), style = Stroke(stroke))
                }
            }
            fun label(text: String, x: Float, y: Float, style: TextStyle = labelStyle) {
                val measured = measurer.measure(text, style)
                val pad = 3.dp.toPx()
                val left = x.coerceIn(padX, (plotRight - measured.size.width - pad * 2).coerceAtLeast(padX))
                val top = y.coerceIn(padY, (plotBottom - measured.size.height - pad).coerceAtLeast(padY))
                drawRoundRect(
                    Palette.Surface.copy(alpha = 0.85f),
                    topLeft = Offset(left, top),
                    size = Size(measured.size.width + pad * 2, measured.size.height + pad),
                    cornerRadius = CornerRadius(pad),
                )
                drawText(measured, topLeft = Offset(left + pad, top + pad / 2))
            }
            LABEL_FREQS.forEach { freq ->
                label(if (freq >= 1000) (freq / 1000).toString() + " kHz" else freq.toString() + " Hz", gx(freq.toDouble()) + 2f, plotBottom)
            }
            gridDb.filter { it != 0 }.forEach { db ->
                label(if (db > 0) "+$db" else "$db", padX + 4f, gy(db.toDouble()) + 2f)
            }
            if (ghost != null) label(appText(R.string.ui_saved_2), padX + plotW * 0.42f, padY)
            if (rightCurve != null) {
                val rightStyle = labelStyle.copy(color = rightColour)
                val rightLabel = measurer.measure(appText(R.string.ui_right_ear), rightStyle).size.width + 8.dp.toPx()
                val mark = 4.dp.toPx()
                val stroke = 1.5.dp.toPx()
                val markY = padY + 12.dp.toPx()
                val inset = legendInsetDp.dp.toPx()
                val leftX = padX + 10.dp.toPx() + inset
                drawLine(leftColour, Offset(leftX - mark, markY - mark), Offset(leftX + mark, markY + mark), stroke)
                drawLine(leftColour, Offset(leftX - mark, markY + mark), Offset(leftX + mark, markY - mark), stroke)
                label(appText(R.string.ui_left_ear), padX + 18.dp.toPx() + inset, padY, labelStyle.copy(color = leftColour))
                label(appText(R.string.ui_right_ear), plotRight - rightLabel - 18.dp.toPx(), padY, rightStyle)
                drawCircle(rightColour, mark, Offset(plotRight - 10.dp.toPx(), markY), style = Stroke(stroke))
            }
        }
        Canvas(Modifier.matchParentSize().graphicsLayer {}) {
            val w = size.width
            val h = size.height
            val padX = if (editingRoom) PLOT_PAD_X_DP.dp.toPx() else 0f
            val padY = if (editingRoom) PLOT_PAD_Y_DP.dp.toPx() else 0f
            val plotW = (w - 2 * padX).coerceAtLeast(1f)
            val plotH = (h - 2 * padY).coerceAtLeast(1f)
            val geom = editing?.let {
                filterGeometry(
                    it, padX, padY, plotW, plotH, w, h, rangeDb,
                    EDGE_PAD_X_DP.dp.toPx(), EDGE_PAD_Y_DP.dp.toPx(),
                    FREQ_HANDLE_OFFSET_DP.dp.toPx(), GAIN_HANDLE_OFFSET_DP.dp.toPx(),
                    Q_BASE_DP.dp.toPx(), Q_TRAVEL_DP.dp.toPx(),
                )
            }
            if (editing != null && geom != null) {
                val stem = Palette.Accent.copy(alpha = if (editing.enabled) 0.5f else 0.28f)
                drawLine(stem, geom.node, geom.freq, strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
                geom.gain?.let { drawLine(stem, geom.node, it, strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round) }
                geom.q?.let { drawLine(stem, geom.node, it, strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round) }
            }
            filters.map { it to focus(it.id) }.sortedBy { it.second }.forEach { (f, shown) ->
                val center = Offset(padX + xOf(f.freq, plotW), padY + yOf(if (f.type.hasGain) f.gainDb else 0.0, plotH, rangeDb))
                val radius = (6 + 3 * shown).dp.toPx()
                when {
                    !f.enabled -> drawCircle(Palette.TextDim, radius, center, style = Stroke(1.5.dp.toPx()))
                    else -> {
                        if (shown > 0f) drawCircle(nodeColour.copy(alpha = 0.25f * shown), radius * 2f, center)
                        if (shown < 1f) {
                            drawCircle(Palette.Surface, radius, center)
                            drawCircle(nodeColour, radius, center, style = Stroke(2.dp.toPx()))
                        }
                        if (shown > 0f) drawCircle(nodeColour.copy(alpha = shown), radius, center)
                    }
                }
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
                fun horizontalPill(center: Offset) {
                    val pw = FREQ_HANDLE_W_DP.dp.toPx()
                    val ph = FREQ_HANDLE_H_DP.dp.toPx()
                    drawRoundRect(handleColour, Offset(center.x - pw / 2, center.y - ph / 2), Size(pw, ph), CornerRadius(ph / 2))
                    val aw = 4.5.dp.toPx()
                    val ah = 3.dp.toPx()
                    val stroke = 1.5.dp.toPx()
                    drawLine(ink, Offset(center.x - aw, center.y), Offset(center.x + aw, center.y), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(ink, Offset(center.x - aw, center.y), Offset(center.x - aw + 3.dp.toPx(), center.y - ah), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(ink, Offset(center.x - aw, center.y), Offset(center.x - aw + 3.dp.toPx(), center.y + ah), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(ink, Offset(center.x + aw, center.y), Offset(center.x + aw - 3.dp.toPx(), center.y - ah), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(ink, Offset(center.x + aw, center.y), Offset(center.x + aw - 3.dp.toPx(), center.y + ah), strokeWidth = stroke, cap = StrokeCap.Round)
                }
                fun verticalPill(center: Offset) {
                    val pw = GAIN_HANDLE_W_DP.dp.toPx()
                    val ph = GAIN_HANDLE_H_DP.dp.toPx()
                    drawRoundRect(handleColour, Offset(center.x - pw / 2, center.y - ph / 2), Size(pw, ph), CornerRadius(pw / 2))
                    val aw = 4.5.dp.toPx()
                    val ah = 3.dp.toPx()
                    val stroke = 1.5.dp.toPx()
                    drawLine(ink, Offset(center.x, center.y - aw), Offset(center.x, center.y + aw), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(ink, Offset(center.x, center.y - aw), Offset(center.x - ah, center.y - aw + 3.dp.toPx()), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(ink, Offset(center.x, center.y - aw), Offset(center.x + ah, center.y - aw + 3.dp.toPx()), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(ink, Offset(center.x, center.y + aw), Offset(center.x - ah, center.y + aw - 3.dp.toPx()), strokeWidth = stroke, cap = StrokeCap.Round)
                    drawLine(ink, Offset(center.x, center.y + aw), Offset(center.x + ah, center.y + aw - 3.dp.toPx()), strokeWidth = stroke, cap = StrokeCap.Round)
                }
                horizontalPill(geom.freq)
                geom.gain?.let { verticalPill(it) }
                geom.q?.let { q ->
                    val qw = Q_HANDLE_W_DP.dp.toPx()
                    val qh = Q_HANDLE_H_DP.dp.toPx()
                    drawRoundRect(handleColour, Offset(q.x - qw / 2, q.y - qh / 2), Size(qw, qh), CornerRadius(qh / 2))
                    val qText = measurer.measure("Q", Readout.copy(fontSize = 9.sp, lineHeight = 12.sp, color = ink))
                    drawText(qText, topLeft = Offset(q.x - qText.size.width / 2f, q.y - qText.size.height / 2f))
                }
                if (editingText.isNotEmpty()) {
                    val style = Readout.copy(fontSize = 11.sp, lineHeight = 14.sp, color = Palette.Text)
                    val measured = measurer.measure(editingText, style)
                    val padH = 6.dp.toPx()
                    val padV = 4.dp.toPx()
                    val chipW = measured.size.width + padH * 2
                    val chipH = measured.size.height + padV * 2
                    val margin = 3.dp.toPx()
                    val gap = 6.dp.toPx()
                    val left = (geom.node.x - chipW / 2).coerceIn(margin, (w - chipW - margin).coerceAtLeast(margin))
                    val above = (geom.gain ?: geom.node).y - (if (geom.gain != null) GAIN_HANDLE_H_DP.dp.toPx() / 2 else 0f) - gap - chipH
                    val below = geom.freq.y + FREQ_HANDLE_H_DP.dp.toPx() / 2 + gap
                    val wanted = if (above >= margin) above else below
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

private val Filter.qEditable: Boolean get() = !(type.hasSlope && Eq.slopeOf(this) == 6)

private data class FilterGeometry(
    val node: Offset,
    val freq: Offset,
    val gain: Offset?,
    val q: Offset?,
)

private fun filterGeometry(
    f: Filter,
    plotLeft: Float,
    plotTop: Float,
    plotW: Float,
    plotH: Float,
    canvasW: Float,
    canvasH: Float,
    rangeDb: Double,
    edgeX: Float,
    edgeY: Float,
    freqOffset: Float,
    gainOffset: Float,
    qBase: Float,
    qTravel: Float,
): FilterGeometry {
    val node = Offset(
        plotLeft + xOf(f.freq, plotW),
        plotTop + yOf(if (f.type.hasGain) f.gainDb else 0.0, plotH, rangeDb),
    )
    val freq = Offset(
        node.x.coerceIn(edgeX, (canvasW - edgeX).coerceAtLeast(edgeX)),
        (node.y + freqOffset).coerceIn(edgeY, (canvasH - edgeY).coerceAtLeast(edgeY)),
    )
    val gain = if (f.type.hasGain) {
        Offset(
            node.x.coerceIn(edgeX, (canvasW - edgeX).coerceAtLeast(edgeX)),
            (node.y - gainOffset).coerceIn(edgeY, (canvasH - edgeY).coerceAtLeast(edgeY)),
        )
    } else {
        null
    }
    val q = if (!f.qEditable) {
        null
    } else {
        val side = if (node.x <= canvasW / 2f) 1f else -1f
        val offset = qBase + qNorm(f.q).toFloat() * qTravel
        Offset(
            (node.x + side * offset).coerceIn(edgeX, (canvasW - edgeX).coerceAtLeast(edgeX)),
            node.y.coerceIn(edgeY, (canvasH - edgeY).coerceAtLeast(edgeY)),
        )
    }
    return FilterGeometry(node, freq, gain, q)
}

private const val PLOT_PAD_X_DP = 14f
private const val PLOT_PAD_Y_DP = 52f
private const val EDGE_PAD_X_DP = 14f
private const val EDGE_PAD_Y_DP = 14f
private const val FREQ_HANDLE_OFFSET_DP = 46f
private const val GAIN_HANDLE_OFFSET_DP = 46f
private const val Q_BASE_DP = 30f
private const val Q_TRAVEL_DP = 56f
private const val HANDLE_GRAB_DP = 24f
private const val FREQ_HANDLE_W_DP = 28f
private const val FREQ_HANDLE_H_DP = 16f
private const val GAIN_HANDLE_W_DP = 16f
private const val GAIN_HANDLE_H_DP = 28f
private const val Q_HANDLE_W_DP = 24f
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
