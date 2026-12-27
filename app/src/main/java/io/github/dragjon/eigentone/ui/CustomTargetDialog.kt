package io.github.dragjon.eigentone.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.dragjon.eigentone.R
import io.github.dragjon.eigentone.data.AutoEqCatalog
import io.github.dragjon.eigentone.data.AutoEqTargets
import io.github.dragjon.eigentone.data.CatalogEntry
import io.github.dragjon.eigentone.data.CorrectionInfo
import io.github.dragjon.eigentone.data.HeadphoneTargets
import io.github.dragjon.eigentone.data.Repo
import io.github.dragjon.eigentone.data.ShapePoint
import io.github.dragjon.eigentone.data.TargetFile
import io.github.dragjon.eigentone.dsp.AutoEqFit
import io.github.dragjon.eigentone.dsp.ParsedEq
import io.github.dragjon.eigentone.engine.readAtMost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val UPLOADED_TARGET_ID = "uploaded"
private const val MAX_TARGET_BYTES = 512 * 1024

/**
 * Refits the correction's measurement to one of AutoEq's target curves, or to a target file the user uploads.
 */
@Composable
fun CustomTargetDialog(entry: CatalogEntry, onDismiss: () -> Unit, onImported: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val targets = remember { AutoEqTargets.load(context) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var uploadedPoints by remember { mutableStateOf<List<ShapePoint>?>(null) }
    var uploadedName by remember { mutableStateOf<String?>(null) }
    var fitting by remember { mutableStateOf(false) }
    @StringRes var problem by remember { mutableStateOf<Int?>(null) }

    fun fit(points: List<ShapePoint>) {
        if (fitting) return
        fitting = true
        problem = null
        scope.launch {
            val raw = withContext(Dispatchers.IO) { AutoEqCatalog.loadMeasurement(entry) }
            val fit = if (raw == null) null else withContext(Dispatchers.Default) {
                runCatching {
                    AutoEqFit.fit(
                        raw.map { it.hz to it.db },
                        points.map { it.hz to it.db },
                    )
                }.getOrNull()
            }
            fitting = false
            if (fit == null) {
                problem = R.string.ui_could_not_fit_target
            } else {
                val aim = HeadphoneTargets.aimFromCurve(points)
                val info = aim?.let { CorrectionInfo(entry.form, it, entry) }
                Repo.importPreset(entry.title, ParsedEq(fit.preampDb, fit.filters), info)
                onImported(appText(R.string.ui_added, entry.title))
            }
        }
    }

    val uploader = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val uploaded = withContext(Dispatchers.IO) {
                runCatching {
                    val text = context.contentResolver.openInputStream(uri)!!.use { it.readAtMost(MAX_TARGET_BYTES).decodeToString() }
                    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                    val points = TargetFile.parse(text)
                    (name ?: context.getString(R.string.ui_uploaded_target)) to points
                }.getOrNull()
            }
            val points = uploaded?.second
            if (uploaded != null && points != null) {
                uploadedPoints = points
                uploadedName = uploaded.first
                selectedId = UPLOADED_TARGET_ID
                problem = null
                fit(points)
            } else {
                problem = R.string.ui_target_file_problem
            }
        }
    }

    MotionDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Tooltip,
        title = { Text(stringResource(R.string.ui_custom_target)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    enabled = !fitting,
                    onClick = { uploader.launch(arrayOf("text/*", "application/octet-stream")) },
                ) {
                    Text(stringResource(R.string.ui_upload_target))
                }
                if (problem != null) {
                    Text(
                        stringResource(problem!!),
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.Danger,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                } else if (fitting) {
                    Text(
                        stringResource(R.string.ui_fitting_filters),
                        style = MaterialTheme.typography.bodySmall,
                        color = Palette.TextDim,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
                Box(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                    LazyColumn(
                        Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        val uploaded = uploadedPoints
                        if (uploaded != null) {
                            item(key = UPLOADED_TARGET_ID) {
                                TargetChoice(
                                    label = uploadedName ?: stringResource(R.string.ui_uploaded_target),
                                    description = null,
                                    selected = selectedId == UPLOADED_TARGET_ID,
                                    enabled = !fitting,
                                    onClick = {
                                        selectedId = UPLOADED_TARGET_ID
                                        problem = null
                                        fit(uploaded)
                                    },
                                )
                            }
                        }
                        items(targets, key = { it.id }) { target ->
                            TargetChoice(
                                label = stringResource(targetLabel(target.id)),
                                description = targetDescription(target.id)?.let { stringResource(it) },
                                selected = selectedId == target.id,
                                enabled = !fitting,
                                onClick = {
                                    selectedId = target.id
                                    problem = null
                                    fit(target.curve)
                                },
                            )
                        }
                    }
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(18.dp)
                            .background(Brush.verticalGradient(listOf(Color.Transparent, Palette.Tooltip))),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !fitting, onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) }
        },
    )
}

@Composable
private fun TargetChoice(
    label: String,
    description: String?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val press = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, interactionSource = press, indication = null, role = Role.RadioButton, onClick = onClick)
            .insetPress(press, vertical = 2.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            modifier = Modifier.padding(start = 4.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        )
        Column(Modifier.weight(1f).padding(top = 11.dp, bottom = 10.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) Palette.Text else Palette.TextDim.copy(alpha = 0.6f),
            )
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) Palette.TextDim else Palette.TextDim.copy(alpha = 0.6f),
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@StringRes
private fun targetLabel(id: String): Int = when (id) {
    AutoEqTargets.AUTO_EQ_IN_EAR_BASS -> R.string.ui_auto_target_autoeq_in_ear_bass
    AutoEqTargets.AUTO_EQ_IN_EAR_RAW -> R.string.ui_auto_target_autoeq_in_ear_raw
    AutoEqTargets.JM1_TILT -> R.string.ui_auto_target_jm1_tilt
    AutoEqTargets.JM1_RAW -> R.string.ui_auto_target_jm1_raw
    AutoEqTargets.HEADPHONES_COM_RAW -> R.string.ui_auto_target_headphones_com_raw
    AutoEqTargets.HARMAN_IN_EAR_2019_PREF -> R.string.ui_auto_target_harman_in_ear_2019_pref
    AutoEqTargets.HARMAN_IN_EAR_2019_RAW -> R.string.ui_auto_target_harman_in_ear_2019_raw
    AutoEqTargets.HARMAN_OVER_EAR_2018_PREF -> R.string.ui_auto_target_harman_over_ear_2018_pref
    AutoEqTargets.HARMAN_OVER_EAR_2018_RAW -> R.string.ui_auto_target_harman_over_ear_2018_raw
    else -> R.string.ui_custom_target
}

@StringRes
private fun targetDescription(id: String): Int? = when (id) {
    AutoEqTargets.AUTO_EQ_IN_EAR_BASS -> R.string.ui_auto_target_autoeq_in_ear_bass_description
    AutoEqTargets.JM1_TILT -> R.string.ui_auto_target_jm1_tilt_description
    AutoEqTargets.HEADPHONES_COM_RAW -> R.string.ui_auto_target_headphones_com_raw_description
    else -> null
}
