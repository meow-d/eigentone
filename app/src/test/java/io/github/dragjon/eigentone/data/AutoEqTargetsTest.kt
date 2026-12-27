package io.github.dragjon.eigentone.data

import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqTargetsTest {
    private fun targets(): Map<String, AutoEqTarget> {
        val text = File("src/main/assets/autoeq/targets.json").readText()
        return AutoEqTargets.parse(text).associateBy { it.id }
    }

    @Test
    fun buildsEveryListedTargetFromTheBundledCurves() {
        val parsed = targets()
        assertEquals(AutoEqTargets.ORDER.size, parsed.size)
        for (id in AutoEqTargets.ORDER) {
            assertTrue(id, parsed.getValue(id).curve.size > 100)
        }
    }

    @Test
    fun preferenceVariantsApplyTheirShelfOrTilt() {
        val parsed = targets()
        fun levels(id: String) = parsed.getValue(id).curve.associate { it.hz to it.db }

        val raw = levels(AutoEqTargets.AUTO_EQ_IN_EAR_RAW)
        val bass = levels(AutoEqTargets.AUTO_EQ_IN_EAR_BASS)
        val near100 = bass.keys.minByOrNull { abs(it - 100.0) }!!
        assertTrue(bass.getValue(near100) > raw.getValue(near100) + 3.0)

        val jm1Raw = levels(AutoEqTargets.JM1_RAW)
        val jm1Tilt = levels(AutoEqTargets.JM1_TILT)
        val low = jm1Tilt.keys.minOrNull()!!
        val high = jm1Tilt.keys.maxOrNull()!!
        assertTrue(jm1Tilt.getValue(low) - jm1Raw.getValue(low) > 4.0)
        assertTrue(jm1Tilt.getValue(high) - jm1Raw.getValue(high) < -4.0)
    }

    @Test
    fun curveAimIsRelativeToOneKilohertz() {
        val curve = listOf(ShapePoint(20.0, 6.0), ShapePoint(100.0, 6.0), ShapePoint(1000.0, 3.0))
        val aim = HeadphoneTargets.aimFromCurve(curve)!!
        assertEquals(3.0, aim.first().db, 1e-9)
        assertEquals(20.0, aim.first().hz, 0.0)
    }

    @Test
    fun correctionSourceSurvivesBackupAndShareCodesWhenValid() {
        val source = CatalogEntry("Sennheiser HD 650", "oratory1990", "oratory1990/over-ear/Sennheiser%20HD%20650")
        val preset = Preset(
            "user:t",
            "HD 650",
            tone = Tone(correctionInfo = CorrectionInfo(HeadphoneForm.OVER_EAR, listOf(ShapePoint(20.0, 6.0)), source)),
        )
        assertEquals(source, BackupCodec.sanitise(preset).tone.correctionInfo?.measurement)
        val decoded = ShareCode.decode(ShareCode.encode(preset))!!
        assertEquals(source, decoded.tone.correctionInfo?.measurement)
        val unsafe = preset.copy(
            tone = preset.tone.copy(correctionInfo = preset.tone.correctionInfo?.copy(measurement = source.copy(path = "../outside"))),
        )
        assertNull(BackupCodec.sanitise(unsafe).tone.correctionInfo?.measurement)
    }
}
