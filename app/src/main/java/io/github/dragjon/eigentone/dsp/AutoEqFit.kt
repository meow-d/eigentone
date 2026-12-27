package io.github.dragjon.eigentone.dsp

data class AutoEqFitResult(val preampDb: Double, val filters: List<Filter>, val errorDb: Double)

/**
 * Fits parametric filters to a headphone measurement and target curve using the AutoEq method.
 * The pipeline follows jaakkopasanen/AutoEq (MIT) with the same defaults as autoeq.app.
 */
object AutoEqFit {
    private const val GRID_STEP = 1.01
    private const val OPT_GRID_STEP = 1.02
    private const val TREBLE_LOWER_HZ = 6000.0
    private const val TREBLE_UPPER_HZ = 8000.0
    private const val TREBLE_GAIN_K = 1.0
    private const val MAX_GAIN_DB = 12.0
    private const val MAX_SLOPE = 18.0

    fun fit(
        measurement: List<Pair<Double, Double>>,
        target: List<Pair<Double, Double>>,
    ): AutoEqFitResult {
        val frequency = AutoEqCurve.generateFrequencies(20.0, 20_000.0, GRID_STEP)
        val raw = AutoEqCurve.interpolate(measurement, frequency)
        val wanted = AutoEqCurve.interpolate(target, frequency)
        AutoEqCurve.center(raw, frequency)
        AutoEqCurve.center(wanted, frequency)

        val error = DoubleArray(frequency.size) { raw[it] - wanted[it] }
        val meanShift = AutoEqCurve.meanRange(error, frequency, 100.0, 10_000.0)
        for (i in error.indices) error[i] -= meanShift

        val equalization = AutoEqCurve.equalize(
            frequency,
            error,
            MAX_GAIN_DB,
            MAX_SLOPE,
            TREBLE_LOWER_HZ,
            TREBLE_UPPER_HZ,
            TREBLE_GAIN_K,
        )
        val optFrequency = AutoEqCurve.generateFrequencies(20.0, 20_000.0, OPT_GRID_STEP)
        val optTarget = AutoEqCurve.interpolateArrays(frequency, equalization, optFrequency)
        return AutoEqOptimizer.fit(optFrequency, optTarget, Eq.SAMPLE_RATE)
    }
}
