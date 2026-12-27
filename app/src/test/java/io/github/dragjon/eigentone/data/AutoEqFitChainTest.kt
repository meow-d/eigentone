package io.github.dragjon.eigentone.data

import io.github.dragjon.eigentone.dsp.AutoEqFit
import io.github.dragjon.eigentone.dsp.CurveMapper
import io.github.dragjon.eigentone.dsp.Eq
import io.github.dragjon.eigentone.dsp.Filter
import io.github.dragjon.eigentone.dsp.FilterType
import io.github.dragjon.eigentone.dsp.GraphicEq
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoEqFitChainTest {
    private val preset: Preset
    private val fit: io.github.dragjon.eigentone.dsp.AutoEqFitResult

    init {
        val grid = ArrayList<Pair<Double, Double>>()
        var hz = 20.0
        while (hz <= 20_000.0) {
            grid.add(hz to 0.0)
            hz *= 1.01
        }
        val target = grid.map { (frequency, _) ->
            val bell = Filter(1, FilterType.BELL, freq = 1000.0, gainDb = 5.0, q = 1.4)
            val shelf = Filter(2, FilterType.HIGH_SHELF, freq = 6000.0, gainDb = -3.0, q = 0.7)
            frequency to (Eq.filterDb(bell, frequency) + Eq.filterDb(shelf, frequency))
        }
        fit = AutoEqFit.fit(grid, target)
        preset = Preset(
            id = "user:fit",
            name = "Fit",
            preampDb = fit.preampDb,
            filters = fit.filters,
            tone = Tone(correctionInfo = CorrectionInfo(HeadphoneForm.OVER_EAR, listOf(ShapePoint(20.0, 5.0)))),
        )
    }

    @Test
    fun fittedFiltersAreThePresetsCorrectionLayer() {
        assertEquals(fit.filters, preset.filters)
        assertEquals(fit.filters, Processing.fixedFilters(preset))
        for (frequency in listOf(20.0, 100.0, 1000.0, 4000.0, 10000.0)) {
            assertEquals(
                Eq.curveDb(fit.filters, frequency),
                Eq.curveDb(Processing.presetFilters(preset), frequency),
                1e-9,
            )
        }
    }

    @Test
    fun fadersAndToneAddOnTopOfTheFittedFilters() {
        val faders = List(10) { index -> if (index == 5) 3.0 else 0.0 }
        val layered = preset.copy(tone = preset.tone.copy(graphicDb = faders, bassDb = 2.0))
        val added = GraphicEq.filters(GraphicEq.normalized(faders, 10), 10) + Processing.toneFilters(2.0, 0.0)
        for (frequency in listOf(50.0, 1000.0, 8000.0)) {
            assertEquals(
                Eq.curveDb(fit.filters, frequency) + Eq.curveDb(added, frequency),
                Eq.curveDb(Processing.presetFilters(layered), frequency),
                0.01,
            )
        }
        assertEquals(fit.filters, layered.filters)
    }

    @Test
    fun correctionAmountScalesFittedFiltersAndPreampTogether() {
        val half = preset.copy(tone = preset.tone.copy(correction = 0.5))
        assertEquals(fit.preampDb * 0.5, Processing.preampOf(half), 1e-9)
        val scaled = fit.filters.map { it.copy(gainDb = it.gainDb * 0.5) }
        for (frequency in listOf(100.0, 1000.0, 6000.0)) {
            assertEquals(
                Eq.curveDb(scaled, frequency),
                Eq.curveDb(Processing.fixedFilters(half), frequency),
                1e-9,
            )
        }
    }

    @Test
    fun fittedPresetReachesTheProcessingTargetAndMapperBands() {
        val state = AppState(enabled = true, current = preset, autoHeadroom = false)
        val target = Processing.target(state, attenuationDb = 0.0, outputKey = "Wired:Headphones")
        assertEquals(Processing.presetFilters(preset), target.filters)
        assertEquals(preset, state.current)
        assertEquals(fit.preampDb, target.inputDb, 1e-9)

        val mapper = CurveMapper(128)
        val gains = mapper.gains(target.filters)
        for (index in listOf(0, 32, 64, 96, 127)) {
            val low = if (index == 0) CurveMapper.LOW_EDGE else mapper.cutoffs[index - 1].toDouble()
            val center = sqrt(low * mapper.cutoffs[index].toDouble())
            assertEquals(Eq.curveDb(target.filters, center), gains[index].toDouble(), 1e-3)
        }
    }
}
