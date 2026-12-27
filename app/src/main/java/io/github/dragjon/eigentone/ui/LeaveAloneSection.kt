package io.github.dragjon.eigentone.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.dragjon.eigentone.R
import io.github.dragjon.eigentone.data.AppState
import io.github.dragjon.eigentone.data.Repo
import io.github.dragjon.eigentone.engine.MediaWatcher

/** The app being left alone now, or null. None during a comparison, which is heard whichever app plays. */
@Composable
fun leftAloneNow(): String? {
    val app by Repo.leftAlone.collectAsStateWithLifecycle()
    val comparing by Repo.comparing.collectAsStateWithLifecycle()
    return app.takeUnless { comparing }
}

/**
 * Apps Eigentone steps aside for. In Settings rather than with the presets, as it's for whichever preset is in use
 * (user decision). Needs playing-app access to know which app is playing.
 */
@Composable
fun LeaveAloneSection(state: AppState) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(MediaWatcher.isAllowed(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = MediaWatcher.isAllowed(context)
        onPauseOrDispose { }
    }
    val left = leftAloneNow()
    val snackScope = LocalSnackScope.current
    val snackbar = LocalSnackbar.current
    var adding by remember { mutableStateOf(false) }

    SettingsSection(stringResource(R.string.ui_leave_alone), contents = stringResource(R.string.ui_fold_leave_alone)) {
        if (!allowed) {
            PlayingAppGrantBlock(Modifier.padding(16.dp))
            RowDivider()
        }
        // Listed without access too, so they can still be removed.
        state.leaveAlone.sortedBy { appLabel(context, it).lowercase() }.forEach { pkg ->
            val label = appLabel(context, pkg)
            val removed = stringResource(R.string.ui_leave_alone_removed, label)
            AppRow(
                label,
                if (pkg == left && state.enabled) stringResource(R.string.ui_leave_alone_now) else "",
                buttonIcon = painterResource(R.drawable.ic_delete),
                buttonLabel = stringResource(R.string.ui_leave_alone_remove, label),
            ) {
                Repo.setLeftAlone(pkg, false)
                snackScope.offerUndo(
                    snackbar,
                    removed,
                    undo = { Repo.setLeftAlone(pkg, true) },
                    redo = { Repo.setLeftAlone(pkg, false) },
                )
            }
            RowDivider()
        }
        ActionRow(
            stringResource(R.string.ui_leave_alone_add),
            Help.leaveAlone,
            detail = stringResource(if (allowed) R.string.ui_leave_alone_detail else R.string.ui_leave_alone_needs_access),
            enabled = allowed,
        ) { adding = true }
    }
    if (adding) {
        AppPicker(stringResource(R.string.ui_leave_alone_choose), state.leaveAlone + context.packageName, onDismiss = { adding = false }) { pkg ->
            adding = false
            Repo.setLeftAlone(pkg, true)
        }
    }
}

/** An app and what's been done for it, with a button at its end. */
@Composable
internal fun AppRow(
    label: String,
    value: String,
    buttonIcon: androidx.compose.ui.graphics.painter.Painter,
    buttonLabel: String,
    onButton: () -> Unit,
) {
    androidx.compose.foundation.layout.Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = Palette.Text,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(value, style = Readout, color = Palette.TextDim)
        androidx.compose.material3.IconButton(onClick = onButton) {
            androidx.compose.material3.Icon(buttonIcon, contentDescription = buttonLabel, tint = Palette.TextDim)
        }
    }
}
