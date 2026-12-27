package io.github.dragjon.eigentone.dsp

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Bounded least-squares fitting of AutoEq's eight peaking filters with shelves. */
internal object AutoEqOptimizer {
    private const val MAX_TIME_MS = 1200L
    private const val PEAKING_BANDS = 8

    private const val PEAKING_MIN_FC = 20.0
    private const val PEAKING_MAX_FC = 10000.0
    private const val PEAKING_MIN_Q = 0.18248
    private const val PEAKING_MAX_Q = 6.0
    private const val PEAKING_GAIN = 20.0
    private const val SHELF_GAIN = 20.0
    private const val SHARPNESS_OFFSET = -0.09503189270199464
    private const val SHARPNESS_SLOPE = 20.575128011847003

    private enum class Kind { LOW_SHELF, PEAKING, HIGH_SHELF }
    private enum class Field { FC, Q, GAIN }

    private class MutableFilter(val kind: Kind, var fc: Double, var q: Double, var gain: Double = 0.0)
    private class Variable(val filter: MutableFilter, val field: Field, val low: Double, val high: Double)

    fun fit(frequency: DoubleArray, target: DoubleArray, sampleRate: Double): AutoEqFitResult {
        val evaluator = FilterResponse(frequency, sampleRate)
        val filters = listOf(
            MutableFilter(Kind.LOW_SHELF, fc = 105.0, q = 0.7),
            MutableFilter(Kind.HIGH_SHELF, fc = 10000.0, q = 0.7),
        ) + List(PEAKING_BANDS) {
            MutableFilter(Kind.PEAKING, fc = sqrt(PEAKING_MIN_FC * PEAKING_MAX_FC), q = sqrt(2.0))
        }

        // AutoEq initialises fixed shelves first, then peaking filters from the largest remaining peak.
        val remaining = target.copyOf()
        val initOrder = listOf(filters[1], filters[0]) + filters.drop(2)
        for (filter in initOrder) {
            when (filter.kind) {
                Kind.PEAKING -> initializePeaking(filter, remaining, frequency)
                Kind.LOW_SHELF, Kind.HIGH_SHELF -> initializeShelf(filter, remaining, evaluator)
            }
            val response = evaluator.mag(filter)
            for (i in remaining.indices) remaining[i] -= response[i]
        }

        val variables = filters.flatMap { filter ->
            when (filter.kind) {
                Kind.PEAKING -> listOf(
                    Variable(filter, Field.FC, log10(PEAKING_MIN_FC), log10(PEAKING_MAX_FC)),
                    Variable(filter, Field.Q, PEAKING_MIN_Q, PEAKING_MAX_Q),
                    Variable(filter, Field.GAIN, -PEAKING_GAIN, PEAKING_GAIN),
                )
                Kind.LOW_SHELF, Kind.HIGH_SHELF -> listOf(Variable(filter, Field.GAIN, -SHELF_GAIN, SHELF_GAIN))
            }
        }
        val lossGrid = LossGrid(frequency, target)

        fun apply(values: DoubleArray) {
            for ((i, variable) in variables.withIndex()) {
                when (variable.field) {
                    Field.FC -> variable.filter.fc = 10.0.pow(values[i])
                    Field.Q -> variable.filter.q = values[i]
                    Field.GAIN -> variable.filter.gain = values[i]
                }
            }
        }

        fun lossAt(values: DoubleArray): Double {
            apply(values)
            return lossGrid.loss(evaluator, filters)
        }

        fun gradientAt(values: DoubleArray): DoubleArray {
            val base = lossAt(values)
            val gradient = DoubleArray(values.size)
            for (i in values.indices) {
                val variable = variables[i]
                val original = values[i]
                val step = 1e-4 * max(1.0, abs(original))
                val high = min(variable.high, original + step)
                val low = max(variable.low, original - step)
                values[i] = high
                val highLoss = if (high != original) lossAt(values) else base
                values[i] = low
                val lowLoss = if (low != original) lossAt(values) else base
                values[i] = original
                gradient[i] = when {
                    high != original && low != original -> (highLoss - lowLoss) / (high - low)
                    high != original -> (highLoss - base) / (high - original)
                    low != original -> (base - lowLoss) / (original - low)
                    else -> 0.0
                }
            }
            apply(values)
            return gradient
        }

        val lows = DoubleArray(variables.size) { variables[it].low }
        val highs = DoubleArray(variables.size) { variables[it].high }
        var position = DoubleArray(variables.size) { i ->
            val variable = variables[i]
            when (variable.field) {
                Field.FC -> log10(variable.filter.fc)
                Field.Q -> variable.filter.q
                Field.GAIN -> variable.filter.gain
            }.coerceIn(variable.low, variable.high)
        }
        var currentLoss = lossAt(position)
        var gradient = gradientAt(position)
        var bestPosition = position.copyOf()
        var bestLoss = currentLoss
        val sHistory = ArrayList<DoubleArray>()
        val yHistory = ArrayList<DoubleArray>()
        val historyLimit = 8
        val started = System.nanoTime()
        var stale = 0

        for (iteration in 0 until 250) {
            if ((System.nanoTime() - started) / 1_000_000 > MAX_TIME_MS) break
            val projected = DoubleArray(gradient.size) { i ->
                if ((position[i] <= lows[i] + 1e-12 && gradient[i] > 0.0) ||
                    (position[i] >= highs[i] - 1e-12 && gradient[i] < 0.0)
                ) 0.0 else gradient[i]
            }
            if (projected.maxOfOrNull { abs(it) } ?: 0.0 < 1e-5) break
            val direction = lbfgsDirection(projected, sHistory, yHistory)
            var directionalGradient = 0.0
            for (i in projected.indices) directionalGradient += projected[i] * direction[i]
            if (directionalGradient >= 0.0) {
                for (i in direction.indices) direction[i] = -projected[i]
                directionalGradient = projected.sumOf { it * it } * -1.0
            }
            var alpha = 1.0
            val candidate = DoubleArray(position.size)
            var accepted = false
            var candidateLoss = currentLoss
            for (attempt in 0 until 30) {
                var change = 0.0
                for (i in position.indices) {
                    candidate[i] = (position[i] + alpha * direction[i]).coerceIn(lows[i], highs[i])
                    change += projected[i] * (candidate[i] - position[i])
                }
                if (change >= 0.0) break
                candidateLoss = lossAt(candidate)
                if (candidateLoss <= currentLoss + 1e-4 * change) {
                    accepted = true
                    break
                }
                alpha *= 0.5
            }
            if (!accepted) break
            val nextGradient = gradientAt(candidate)
            val s = DoubleArray(position.size) { candidate[it] - position[it] }
            val y = DoubleArray(position.size) { nextGradient[it] - gradient[it] }
            var dotSY = 0.0
            for (i in s.indices) dotSY += s[i] * y[i]
            if (dotSY > 1e-12) {
                sHistory.add(s)
                yHistory.add(y)
                if (sHistory.size > historyLimit) {
                    sHistory.removeAt(0)
                    yHistory.removeAt(0)
                }
            }
            if (currentLoss - candidateLoss < 1e-7) stale++ else stale = 0
            position = candidate
            currentLoss = candidateLoss
            gradient = nextGradient
            if (currentLoss < bestLoss) {
                bestLoss = currentLoss
                bestPosition = position.copyOf()
            }
            if (stale >= 12) break
        }
        apply(bestPosition)

        val ordered = filters.sortedWith(
            compareBy<MutableFilter> {
                when (it.kind) {
                    Kind.LOW_SHELF -> 0
                    Kind.PEAKING -> 1
                    Kind.HIGH_SHELF -> 2
                }
            }.thenBy { it.fc },
        )
        val resultFilters = ordered.mapIndexed { index, filter ->
            Filter(
                id = index + 1,
                type = when (filter.kind) {
                    Kind.LOW_SHELF -> FilterType.LOW_SHELF
                    Kind.PEAKING -> FilterType.BELL
                    Kind.HIGH_SHELF -> FilterType.HIGH_SHELF
                },
                freq = filter.fc,
                gainDb = filter.gain,
                q = filter.q,
            )
        }
        val peak = evaluator.sum(evaluator.responses(ordered)).maxOrNull() ?: 0.0
        return AutoEqFitResult(-peak - 0.1, resultFilters, bestLoss)
    }

    private fun initializePeaking(filter: MutableFilter, remaining: DoubleArray, frequency: DoubleArray) {
        val positive = AutoEqCurve.peakShapes(DoubleArray(remaining.size) { max(remaining[it], 0.0) })
        val negative = AutoEqCurve.peakShapes(DoubleArray(remaining.size) { max(-remaining[it], 0.0) })
        val minIndex = frequency.indexOfFirst { it >= PEAKING_MIN_FC }.let { if (it < 0) frequency.size - 1 else it }
        val maxIndex = frequency.indexOfLast { it <= PEAKING_MAX_FC }.let { if (it < 0) 0 else it }
        val candidates = (positive + negative).filter { it.index in minIndex..maxIndex }
        if (candidates.isEmpty()) {
            filter.fc = frequency[(minIndex + maxIndex) / 2].coerceIn(PEAKING_MIN_FC, PEAKING_MAX_FC)
            filter.q = sqrt(2.0)
            filter.gain = 0.0
            return
        }
        val chosen = candidates.maxByOrNull { it.width * it.height }!!
        filter.fc = frequency[chosen.index].coerceIn(PEAKING_MIN_FC, PEAKING_MAX_FC)
        val bandwidth = log2(frequency[1] / frequency[0]) * chosen.width
        filter.q = (sqrt(2.0.pow(bandwidth)) / (2.0.pow(bandwidth) - 1.0)).coerceIn(PEAKING_MIN_Q, PEAKING_MAX_Q)
        filter.gain = (if (remaining[chosen.index] > 0.0) chosen.height else -chosen.height)
            .coerceIn(-PEAKING_GAIN, PEAKING_GAIN)
    }

    private fun initializeShelf(filter: MutableFilter, remaining: DoubleArray, evaluator: FilterResponse) {
        val response = evaluator.mag(filter.kind, filter.fc, filter.q, 1.0)
        var dot = 0.0
        var sum = 0.0
        for (i in remaining.indices) {
            dot += remaining[i] * response[i]
            sum += response[i]
        }
        filter.gain = if (abs(sum) > 1e-12) (dot / sum).coerceIn(-SHELF_GAIN, SHELF_GAIN) else 0.0
    }

    private class LossGrid(private val frequency: DoubleArray, private val target: DoubleArray) {
        private val minIndex = nearestIndex(20.0)
        private val maxIndex = nearestIndex(20_000.0).coerceAtLeast(minIndex + 1).coerceAtMost(frequency.size)
        private val index10k = nearestIndex(10_000.0)
        private val targetAbove = if (index10k < frequency.size) target.copyOfRange(index10k, frequency.size).average() else 0.0

        fun loss(evaluator: FilterResponse, filters: List<MutableFilter>): Double {
            val responses = evaluator.responses(filters)
            val response = evaluator.sum(responses)
            val responseAbove = if (index10k < frequency.size) {
                response.copyOfRange(index10k, frequency.size).average()
            } else {
                0.0
            }
            var sum = 0.0
            for (i in minIndex until maxIndex) {
                val difference = if (i >= index10k) targetAbove - responseAbove else target[i] - response[i]
                sum += difference * difference
            }
            var lossSquared = sum / (maxIndex - minIndex).coerceAtLeast(1)
            for ((index, filter) in filters.withIndex()) {
                if (filter.kind != Kind.PEAKING) continue
                // AutoEq's polynomial estimate of gain at an 18 dB/octave slope.
                val gainLimit = SHARPNESS_OFFSET + SHARPNESS_SLOPE / filter.q
                if (abs(gainLimit) < 1e-12) continue
                val x = filter.gain / gainLimit - 1.0
                val coefficient = 1.0 / (1.0 + exp(-x * 100.0))
                var square = 0.0
                for (value in responses[index]) square += value * value
                lossSquared += (square / responses[index].size) * coefficient * coefficient
            }
            return sqrt(lossSquared)
        }

        private fun nearestIndex(value: Double): Int {
            var best = 0
            var distance = Double.MAX_VALUE
            for (i in frequency.indices) {
                val d = abs(frequency[i] - value)
                if (d < distance) {
                    distance = d
                    best = i
                }
            }
            return best
        }
    }

    private fun lbfgsDirection(gradient: DoubleArray, sHistory: List<DoubleArray>, yHistory: List<DoubleArray>): DoubleArray {
        val q = gradient.copyOf()
        val count = sHistory.size
        val alphas = DoubleArray(count)
        for (k in count - 1 downTo 0) {
            val s = sHistory[k]
            val y = yHistory[k]
            var dot = 0.0
            var sy = 0.0
            for (i in q.indices) {
                dot += s[i] * q[i]
                sy += s[i] * y[i]
            }
            val alpha = if (abs(sy) > 1e-18) dot / sy else 0.0
            alphas[k] = alpha
            for (i in q.indices) q[i] -= alpha * y[i]
        }
        var gamma = 1.0
        if (count > 0) {
            val s = sHistory.last()
            val y = yHistory.last()
            var sy = 0.0
            var yy = 0.0
            for (i in s.indices) {
                sy += s[i] * y[i]
                yy += y[i] * y[i]
            }
            gamma = if (yy > 1e-18) sy / yy else 1.0
        }
        for (i in q.indices) q[i] *= gamma
        for (k in 0 until count) {
            val s = sHistory[k]
            val y = yHistory[k]
            var dot = 0.0
            var sy = 0.0
            for (i in q.indices) {
                dot += y[i] * q[i]
                sy += s[i] * y[i]
            }
            val beta = if (abs(sy) > 1e-18) dot / sy else 0.0
            val coefficient = alphas[k] - beta
            for (i in q.indices) q[i] += coefficient * s[i]
        }
        return DoubleArray(q.size) { -q[it] }
    }

    private class FilterResponse(private val frequency: DoubleArray, private val sampleRate: Double) {
        private val cosW = DoubleArray(frequency.size) { cos(2.0 * Math.PI * frequency[it] / sampleRate) }
        private val cos2W = DoubleArray(frequency.size) { cos(4.0 * Math.PI * frequency[it] / sampleRate) }

        fun mag(filter: MutableFilter): DoubleArray = mag(filter.kind, filter.fc, filter.q, filter.gain)

        fun mag(kind: Kind, fc: Double, q: Double, gain: Double): DoubleArray {
            val biquad = Eq.biquad(
                Filter(id = 0, type = when (kind) {
                    Kind.LOW_SHELF -> FilterType.LOW_SHELF
                    Kind.PEAKING -> FilterType.BELL
                    Kind.HIGH_SHELF -> FilterType.HIGH_SHELF
                }, freq = fc, gainDb = gain, q = q),
                sampleRate,
                q,
            )
            val b0 = biquad.b0
            val b1 = biquad.b1
            val b2 = biquad.b2
            val a1 = biquad.a1
            val a2 = biquad.a2
            val bSum = b0 * b0 + b1 * b1 + b2 * b2
            val aSum = 1.0 + a1 * a1 + a2 * a2
            val bCross = 2.0 * (b0 * b1 + b1 * b2)
            val aCross = 2.0 * (a1 + a1 * a2)
            val bEnd = 2.0 * b0 * b2
            val aEnd = 2.0 * a2
            return DoubleArray(frequency.size) { index ->
                val numerator = bSum + bCross * cosW[index] + bEnd * cos2W[index]
                val denominator = aSum + aCross * cosW[index] + aEnd * cos2W[index]
                10.0 * log10(max(numerator, 1e-30) / max(denominator, 1e-30))
            }
        }

        fun responses(filters: List<MutableFilter>): List<DoubleArray> = filters.map(::mag)

        fun sum(responses: List<DoubleArray>): DoubleArray {
            val total = DoubleArray(frequency.size)
            for (response in responses) {
                for (i in total.indices) total[i] += response[i]
            }
            return total
        }
    }
}
