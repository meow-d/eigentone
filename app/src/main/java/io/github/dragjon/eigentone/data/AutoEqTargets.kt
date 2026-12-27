package io.github.dragjon.eigentone.data

import android.content.Context
import io.github.dragjon.eigentone.dsp.Eq
import io.github.dragjon.eigentone.dsp.Filter
import io.github.dragjon.eigentone.dsp.FilterType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.log2
import kotlin.math.sqrt

@Serializable
private data class TargetAsset(val curves: List<TargetCurveAsset>)

@Serializable
private data class TargetCurveAsset(val id: String, val points: List<List<Double>>)

data class AutoEqTarget(val id: String, val curve: List<ShapePoint>)

/** Bundled AutoEq targets, with the preference variants AutoEq itself uses by default. */
object AutoEqTargets {
    const val AUTO_EQ_IN_EAR_BASS = "autoeq-in-ear-bass"
    const val AUTO_EQ_IN_EAR_RAW = "autoeq-in-ear-raw"
    const val JM1_TILT = "jm1-tilt"
    const val JM1_RAW = "jm1-raw"
    const val HEADPHONES_COM_RAW = "headphones-com-raw"
    const val HARMAN_IN_EAR_2019_PREF = "harman-in-ear-2019-pref"
    const val HARMAN_IN_EAR_2019_RAW = "harman-in-ear-2019-raw"
    const val HARMAN_OVER_EAR_2018_PREF = "harman-over-ear-2018-pref"
    const val HARMAN_OVER_EAR_2018_RAW = "harman-over-ear-2018-raw"

    val ORDER = listOf(
        AUTO_EQ_IN_EAR_BASS,
        AUTO_EQ_IN_EAR_RAW,
        JM1_TILT,
        JM1_RAW,
        HEADPHONES_COM_RAW,
        HARMAN_IN_EAR_2019_PREF,
        HARMAN_IN_EAR_2019_RAW,
        HARMAN_OVER_EAR_2018_PREF,
        HARMAN_OVER_EAR_2018_RAW,
    )

    private const val AUTO_EQ_ASSET = "autoeq/targets.json"
    private const val BASS_FC = 105.0
    private const val BASS_Q = 0.7

    private val json = Json { ignoreUnknownKeys = true }

    fun load(context: Context): List<AutoEqTarget> {
        val text = context.assets.open(AUTO_EQ_ASSET).bufferedReader().use { it.readText() }
        return parse(text)
    }

    internal fun parse(text: String): List<AutoEqTarget> {
        val asset = json.decodeFromString<TargetAsset>(text)
        val curves = asset.curves.associate { curve ->
            curve.id to curve.points.map { ShapePoint(it[0], it[1]) }
        }
        fun curve(id: String): List<ShapePoint> = curves[id] ?: error("Missing AutoEq target $id")
        val byId = mapOf(
            AUTO_EQ_IN_EAR_BASS to withBassBoost(curve("autoeq-in-ear"), 8.0),
            AUTO_EQ_IN_EAR_RAW to curve("autoeq-in-ear"),
            JM1_TILT to withTilt(curve("jm-1"), -1.0),
            JM1_RAW to curve("jm-1"),
            HEADPHONES_COM_RAW to curve("headphones-com"),
            HARMAN_IN_EAR_2019_PREF to withBassBoost(curve("harman-in-ear-2019"), 9.5),
            HARMAN_IN_EAR_2019_RAW to curve("harman-in-ear-2019"),
            HARMAN_OVER_EAR_2018_PREF to withBassBoost(curve("harman-over-ear-2018"), 6.0),
            HARMAN_OVER_EAR_2018_RAW to curve("harman-over-ear-2018"),
        )
        return ORDER.map { AutoEqTarget(it, byId.getValue(it)) }
    }

    private fun withBassBoost(points: List<ShapePoint>, gainDb: Double): List<ShapePoint> {
        val shelf = Filter(1, FilterType.LOW_SHELF, freq = BASS_FC, gainDb = gainDb, q = BASS_Q)
        return points.map { ShapePoint(it.hz, it.db + Eq.filterDb(shelf, it.hz.coerceAtLeast(1.0))) }
    }

    private fun withTilt(points: List<ShapePoint>, slopeDbPerOctave: Double): List<ShapePoint> {
        val center = sqrt(20.0 * 20_000.0)
        return points.map { ShapePoint(it.hz, it.db + slopeDbPerOctave * log2(it.hz / center)) }
    }
}
