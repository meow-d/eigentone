package io.github.dragjon.eigentone.dsp

import io.github.dragjon.eigentone.data.AutoEqTargets
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqFitTest {
    private fun target(name: String): List<Pair<Double, Double>> {
        val text = File("src/main/assets/autoeq/targets.json").readText()
        val target = AutoEqTargets.parse(text).first { it.id == name }
        return target.curve.map { it.hz to it.db }
    }

    private fun measurement(name: String): List<Pair<Double, Double>> {
        val stream = javaClass.classLoader!!.getResourceAsStream("autoeq/$name")
            ?: error("Missing test resource $name")
        return stream.bufferedReader().useLines { lines ->
            lines.drop(1).mapNotNull { line ->
                val cells = line.split(',')
                val hz = cells.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
                val db = cells.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
                hz to db
            }.toList()
        }
    }

    private fun grid(): List<Pair<Double, Double>> {
        val result = ArrayList<Pair<Double, Double>>()
        var hz = 20.0
        while (hz <= 20_000.0) {
            result.add(hz to 0.0)
            hz *= 1.01
        }
        return result
    }

    @Test
    fun fitsHd650ToHarmanOverEarPreference() {
        val result = AutoEqFit.fit(measurement("hd650.csv"), target(AutoEqTargets.HARMAN_OVER_EAR_2018_PREF))
        assertEquals(10, result.filters.size)
        assertEquals(FilterType.LOW_SHELF, result.filters.first().type)
        assertEquals(FilterType.HIGH_SHELF, result.filters.last().type)
        assertTrue(result.preampDb < 0.0)
        assertTrue("Fit error was ${result.errorDb} dB", result.errorDb < 1.0)
    }

    @Test
    fun recoversSyntheticTargetFromFlatMeasurement() {
        val flat = grid()
        val wanted = flat.map { (hz, _) ->
            val bell = Filter(1, FilterType.BELL, freq = 1000.0, gainDb = 5.0, q = 1.4)
            val shelf = Filter(2, FilterType.HIGH_SHELF, freq = 6000.0, gainDb = -3.0, q = 0.7)
            hz to (Eq.filterDb(bell, hz) + Eq.filterDb(shelf, hz))
        }
        val result = AutoEqFit.fit(flat, wanted)
        assertTrue("Synthetic fit error was ${result.errorDb} dB", result.errorDb < 1.0)
        assertTrue(result.preampDb <= 0.0)
    }
}
