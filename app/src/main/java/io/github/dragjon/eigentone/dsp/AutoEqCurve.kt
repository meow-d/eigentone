package io.github.dragjon.eigentone.dsp

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Curve maths for [AutoEqFit], ported from jaakkopasanen/AutoEq (MIT). */
internal object AutoEqCurve {
    data class PeakShape(val index: Int, val width: Double, val height: Double)

    private class SlopeResult(val curve: DoubleArray)

    fun generateFrequencies(minHz: Double, maxHz: Double, step: Double): DoubleArray {
        val values = ArrayList<Double>()
        var hz = minHz
        while (hz <= maxHz) {
            values.add(hz)
            hz *= step
        }
        return values.toDoubleArray()
    }

    fun interpolate(points: List<Pair<Double, Double>>, outFrequency: DoubleArray): DoubleArray {
        val clean = points
            .filter { it.first > 0.0 && it.first.isFinite() && it.second.isFinite() }
            .sortedBy { it.first }
            .fold(ArrayList<Pair<Double, Double>>()) { acc, point ->
                if (acc.isNotEmpty() && acc.last().first == point.first) acc[acc.lastIndex] = point else acc.add(point)
                acc
            }
        require(clean.size >= 2) { "Curve needs at least two different frequencies" }
        val frequency = DoubleArray(clean.size) { clean[it].first }
        val levels = DoubleArray(clean.size) { clean[it].second }
        return interpolateArrays(frequency, levels, outFrequency)
    }

    fun interpolateArrays(frequency: DoubleArray, levels: DoubleArray, outFrequency: DoubleArray): DoubleArray {
        val size = frequency.size
        return DoubleArray(outFrequency.size) { index ->
            val hz = outFrequency[index]
            when {
                hz <= frequency[0] -> levels[0]
                hz >= frequency[size - 1] -> levels[size - 1]
                else -> {
                    var low = 0
                    var high = size - 1
                    while (high - low > 1) {
                        val middle = (low + high) / 2
                        if (frequency[middle] <= hz) low = middle else high = middle
                    }
                    val logLow = ln(frequency[low])
                    val logHigh = ln(frequency[high])
                    val t = ((ln(hz) - logLow) / (logHigh - logLow)).coerceIn(0.0, 1.0)
                    levels[low] + t * (levels[high] - levels[low])
                }
            }
        }
    }

    fun center(levels: DoubleArray, frequency: DoubleArray) {
        val reference = interpolateArrays(frequency, levels, doubleArrayOf(1000.0))[0]
        for (i in levels.indices) levels[i] -= reference
    }

    fun meanRange(values: DoubleArray, frequency: DoubleArray, low: Double, high: Double): Double {
        var sum = 0.0
        var count = 0
        for (i in values.indices) {
            if (frequency[i] in low..high) {
                sum += values[i]
                count++
            }
        }
        return if (count == 0) 0.0 else sum / count
    }

    fun equalize(
        frequency: DoubleArray,
        error: DoubleArray,
        maxGain: Double,
        maxSlope: Double,
        trebleLower: Double,
        trebleUpper: Double,
        trebleGainK: Double,
    ): DoubleArray {
        val smoothed = smoothen(frequency, error, 1.0 / 12.0, 2.0, trebleLower, trebleUpper)
        val y = DoubleArray(smoothed.size) { -smoothed[it] }
        val peaks = findPeaks(y, 1.0)
        val dips = findPeaks(DoubleArray(y.size) { -y[it] }, 1.0)
        if (peaks.isEmpty() && dips.isEmpty()) return y

        val freeMask = protectionMask(y, peaks, dips)
        val rtlStart = findRtlStart(y, peaks, dips)
        val limitedLtr = limitedLtrSlope(frequency, y, maxSlope, 0, peaks, freeMask)
        val limitedRtl = limitedRtlSlope(frequency, y, maxSlope, rtlStart, peaks, freeMask)
        val gainK = logFSigmoid(frequency, trebleLower, trebleUpper, 1.0, trebleGainK)
        val combined = DoubleArray(y.size) { index ->
            min(min(limitedLtr[index], limitedRtl[index]) * gainK[index], maxGain)
        }
        return smoothen(frequency, combined, 0.2, 0.2, trebleLower, trebleUpper)
    }

    fun peakShapes(values: DoubleArray): List<PeakShape> {
        val result = ArrayList<PeakShape>()
        for (i in 1 until values.size - 1) {
            if (values[i] <= values[i - 1] || values[i] <= values[i + 1] || values[i] <= 0.0) continue
            val (leftMin, rightMin) = baseMinima(values, i)
            val prominence = max(0.0, values[i] - max(leftMin, rightMin))
            val half = values[i] - 0.5 * prominence
            var left = i.toDouble()
            var right = i.toDouble()
            var k = i
            while (k > 0 && values[k - 1] > half) k--
            if (k > 0 && values[k] > half) {
                val span = values[k] - values[k - 1]
                left = (k - 1) + if (span > 0.0) (half - values[k - 1]) / span else 0.5
            }
            k = i
            while (k < values.size - 1 && values[k + 1] > half) k++
            if (k < values.size - 1 && values[k] > half) {
                val span = values[k] - values[k + 1]
                right = k + if (span > 0.0) (values[k] - half) / span else 0.5
            }
            result.add(PeakShape(i, max(0.0, right - left), values[i]))
        }
        return result
    }

    private fun baseMinima(values: DoubleArray, index: Int): Pair<Double, Double> {
        var leftMin = values[index]
        var left = index - 1
        while (left >= 0 && values[left] <= values[index]) {
            leftMin = min(leftMin, values[left])
            left--
        }
        var rightMin = values[index]
        var right = index + 1
        while (right < values.size && values[right] <= values[index]) {
            rightMin = min(rightMin, values[right])
            right++
        }
        return leftMin to rightMin
    }

    private fun findPeaks(values: DoubleArray, minimumProminence: Double): IntArray {
        val peaks = ArrayList<Int>()
        for (i in 1 until values.size - 1) {
            if (values[i] <= values[i - 1] || values[i] <= values[i + 1]) continue
            val (leftMin, rightMin) = baseMinima(values, i)
            if (values[i] - max(leftMin, rightMin) >= minimumProminence) peaks.add(i)
        }
        return peaks.toIntArray()
    }

    private fun protectionMask(y: DoubleArray, peaks: IntArray, dips: IntArray): BooleanArray {
        var dipIndices = dips.toList()
        if (y.isEmpty()) return BooleanArray(0)
        if (peaks.isNotEmpty() && (dips.isEmpty() || peaks.last() > dips.last())) {
            val start = peaks.last()
            var minIndex = start
            for (i in start until y.size) if (y[i] < y[minIndex]) minIndex = i
            dipIndices = dipIndices + minIndex
        } else {
            dipIndices = dipIndices + (-1)
        }
        val dipLevels = dipIndices.map { index -> if (index >= 0) y[index] else y.minOrNull() ?: 0.0 }
        val mask = BooleanArray(y.size)
        if (dipIndices.size < 3) return mask
        for (i in 1 until dipIndices.size - 1) {
            val dipIndex = dipIndices[i]
            val targetLeft = dipLevels[i - 1]
            val targetRight = dipLevels[i + 1]
            var leftIndex = 0
            for (j in dipIndex - 1 downTo 0) {
                if (y[j] >= targetLeft) {
                    leftIndex = j + 1
                    break
                }
            }
            var rightIndex = y.size - 1
            for (j in dipIndex until y.size) {
                if (y[j] >= targetRight) {
                    rightIndex = j - 1
                    break
                }
            }
            if (leftIndex <= rightIndex) for (j in leftIndex..rightIndex) mask[j] = true
        }
        return mask
    }

    private fun findRtlStart(y: DoubleArray, peaks: IntArray, dips: IntArray): Int {
        if (peaks.isNotEmpty() && (dips.isEmpty() || peaks.last() > dips.last())) {
            val start = peaks.last()
            val threshold = if (dips.isNotEmpty()) y[dips.last()] else max(y[0], y[y.lastIndex])
            for (i in start until y.size) if (y[i] <= threshold) return i
            return y.size - 1
        }
        return if (dips.isNotEmpty()) dips.last() else 0
    }

    private fun limitedLtrSlope(
        x: DoubleArray,
        y: DoubleArray,
        maxSlope: Double,
        startIndex: Int,
        peaks: IntArray,
        limitFreeMask: BooleanArray?,
    ): DoubleArray {
        val size = x.size
        val limited = DoubleArray(size)
        val clipped = BooleanArray(size)
        val regions = ArrayList<MutableList<Int>>()
        for (i in 0 until size) {
            if (i <= startIndex) {
                limited[i] = y[i]
                clipped[i] = false
                continue
            }
            val slope = logLogGradient(x[i], x[i - 1], y[i], limited[i - 1])
            if (slope > maxSlope && (limitFreeMask == null || !limitFreeMask[i])) {
                if (!clipped[i - 1]) regions.add(mutableListOf(i))
                clipped[i] = true
                val octaves = log2(x[i] / x[i - 1])
                limited[i] = limited[i - 1] + maxSlope * octaves
            } else {
                limited[i] = y[i]
                if (clipped[i - 1]) {
                    val region = regions.last()
                    region.add(i + 1)
                    val regionStart = region[0]
                    val touchesPeak = peaks.any { it >= regionStart && it < i }
                    if (!touchesPeak) {
                        for (j in regionStart until i) {
                            limited[j] = y[j]
                            clipped[j] = false
                        }
                        regions.removeAt(regions.lastIndex)
                    }
                }
                clipped[i] = false
            }
        }
        return limited
    }

    private fun limitedRtlSlope(
        x: DoubleArray,
        y: DoubleArray,
        maxSlope: Double,
        startIndex: Int,
        peaks: IntArray,
        limitFreeMask: BooleanArray?,
    ): DoubleArray {
        val size = x.size
        val reversedY = DoubleArray(size) { y[size - 1 - it] }
        val reversedMask = limitFreeMask?.let { mask -> BooleanArray(size) { mask[size - 1 - it] } }
        val reversedPeaks = peaks.map { size - it - 1 }.toIntArray()
        val limited = limitedLtrSlope(
            x, reversedY, maxSlope, size - startIndex - 1, reversedPeaks, reversedMask,
        )
        return DoubleArray(size) { limited[size - 1 - it] }
    }

    private fun logLogGradient(f0: Double, f1: Double, g0: Double, g1: Double): Double =
        (g1 - g0) / (ln(f1 / f0) / ln(2.0))

    private fun logFSigmoid(frequency: DoubleArray, lower: Double, upper: Double, normal: Double, treble: Double): DoubleArray {
        val center = sqrt(upper / lower) * lower
        val halfRange = log10(upper) - log10(center)
        val centerLog = log10(center)
        return DoubleArray(frequency.size) { index ->
            val x = (log10(frequency[index]) - centerLog) / (halfRange / 4.0)
            val a = if (x >= 0.0) 1.0 / (1.0 + exp(-x)) else {
                val e = exp(x)
                e / (1.0 + e)
            }
            a * (treble - normal) + normal
        }
    }

    private fun smoothen(
        frequency: DoubleArray,
        data: DoubleArray,
        windowSizeOctaves: Double,
        trebleWindowOctaves: Double,
        trebleLower: Double,
        trebleUpper: Double,
    ): DoubleArray {
        val normal = savgolFilter(data, smoothingWindowSize(frequency, windowSizeOctaves))
        val treble = savgolFilter(data, smoothingWindowSize(frequency, trebleWindowOctaves))
        val weight = logFSigmoid(frequency, trebleLower, trebleUpper, 0.0, 1.0)
        return DoubleArray(data.size) { normal[it] * (1.0 - weight[it]) + treble[it] * weight[it] }
    }

    private fun smoothingWindowSize(frequency: DoubleArray, octaves: Double): Int {
        if (frequency.size < 3 || octaves <= 0.0) return 1
        var sum = 0.0
        for (i in 1 until frequency.size) sum += ln(frequency[i] / frequency[i - 1])
        val step = exp(sum / (frequency.size - 1))
        var n = (ln(2.0.pow(octaves)) / ln(step)).roundToInt()
        if (n % 2 == 0) n += 1
        n = n.coerceAtLeast(3)
        if (n > frequency.size) {
            n = frequency.size
            if (n % 2 == 0) n -= 1
        }
        return n
    }

    private fun savgolFilter(data: DoubleArray, windowLength: Int, polyOrder: Int = 2): DoubleArray {
        val size = data.size
        var window = windowLength
        if (size < polyOrder + 2 || window <= polyOrder) return data.copyOf()
        if (window > size) window = size
        if (window % 2 == 0) window -= 1
        if (window <= polyOrder) return data.copyOf()
        val half = window / 2
        val coefficients = savgolCoefficients(window, polyOrder, half)
        val result = DoubleArray(size)
        for (i in half until size - half) {
            var sum = 0.0
            val start = i - half
            for (j in 0 until window) sum += coefficients[j] * data[start + j]
            result[i] = sum
        }
        for (i in 0 until half) result[i] = edgePolynomialValue(data, 0, window, polyOrder, i)
        for (i in size - half until size) {
            result[i] = edgePolynomialValue(data, size - window, window, polyOrder, i - (size - window))
        }
        return result
    }

    private fun savgolCoefficients(window: Int, polyOrder: Int, evalAt: Int): DoubleArray {
        val size = polyOrder + 1
        val moments = Array(size) { Array(size) { 0.0 } }
        for (j in 0 until window) {
            val x = (j - evalAt).toDouble()
            val powers = powers(x, 2 * polyOrder)
            for (r in 0 until size) for (c in 0 until size) moments[r][c] += powers[r + c]
        }
        val rhs = DoubleArray(size).also { it[0] = 1.0 }
        val weights = solve(moments, rhs) ?: return DoubleArray(window)
        return DoubleArray(window) { j ->
            val powers = powers((j - evalAt).toDouble(), polyOrder)
            weights.indices.sumOf { weights[it] * powers[it] }
        }
    }

    private fun edgePolynomialValue(data: DoubleArray, start: Int, window: Int, polyOrder: Int, evalIndex: Int): Double {
        val size = polyOrder + 1
        val moments = Array(size) { Array(size) { 0.0 } }
        val rhs = DoubleArray(size)
        for (j in 0 until window) {
            val powers = powers(j.toDouble(), 2 * polyOrder)
            for (r in 0 until size) {
                for (c in 0 until size) moments[r][c] += powers[r + c]
                rhs[r] += powers[r] * data[start + j]
            }
        }
        val weights = solve(moments, rhs) ?: return data[(start + evalIndex).coerceIn(data.indices)]
        val evalPowers = powers(evalIndex.toDouble(), polyOrder)
        return weights.indices.sumOf { weights[it] * evalPowers[it] }
    }

    private fun powers(value: Double, maxPower: Int): DoubleArray = DoubleArray(maxPower + 1).also { values ->
        values[0] = 1.0
        for (p in 1..maxPower) values[p] = values[p - 1] * value
    }

    private fun solve(matrix: Array<Array<Double>>, rhs: DoubleArray): DoubleArray? {
        val n = rhs.size
        val a = Array(n) { r -> DoubleArray(n + 1) { c -> if (c < n) matrix[r][c] else rhs[r] } }
        for (col in 0 until n) {
            var pivot = col
            for (row in col + 1 until n) if (abs(a[row][col]) > abs(a[pivot][col])) pivot = row
            if (abs(a[pivot][col]) < 1e-14) return null
            val tmp = a[col]
            a[col] = a[pivot]
            a[pivot] = tmp
            val div = a[col][col]
            for (c in col..n) a[col][c] /= div
            for (row in 0 until n) {
                if (row == col) continue
                val factor = a[row][col]
                if (factor == 0.0) continue
                for (c in col..n) a[row][c] -= factor * a[col][c]
            }
        }
        return DoubleArray(n) { a[it][n] }
    }
}
