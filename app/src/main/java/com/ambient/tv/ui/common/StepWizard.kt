package com.ambient.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R

/** Where a step stands: finished steps show a tick, the current one is highlighted. */
internal enum class StepMark { DONE, ACTIVE, PENDING }

internal fun stepMark(index: Int, current: Int) = when {
    index < current -> StepMark.DONE
    index == current -> StepMark.ACTIVE
    else -> StepMark.PENDING
}

/** The round step number used by the setup screen and the stepped dialogs. Not focusable. */
@Composable
internal fun StepBadge(number: Int, mark: StepMark) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(24.dp).background(if (mark == StepMark.ACTIVE) scheme.primary else scheme.surfaceVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (mark == StepMark.DONE) "✓" else number.toString(),
            style = MaterialTheme.typography.labelMedium,
            color = when (mark) {
                StepMark.ACTIVE -> scheme.onPrimary
                StepMark.DONE -> AppStatusColors.ok
                StepMark.PENDING -> scheme.onSurfaceVariant
            },
        )
    }
}

/** The list of steps on the left of a stepped dialog (TV). Shows the place only; not focusable. */
@Composable
internal fun StepList(labels: List<String>, current: Int, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEachIndexed { index, label ->
            val mark = stepMark(index, current)
            Row(
                Modifier.fillMaxWidth()
                    .background(if (mark == StepMark.ACTIVE) scheme.surfaceVariant else androidx.compose.ui.graphics.Color.Transparent,
                        RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StepBadge(index + 1, mark)
                Text(label, style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (mark == StepMark.ACTIVE) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (mark == StepMark.ACTIVE) scheme.onSurface else scheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The content of one step of a stepped dialog: the step list on the left on a TV, a
 * "Step x of n · name" line on a phone. Back and Next live in the dialog footer
 * ([StepFooter]); the Back key goes to the previous step ([previousStepOrDismiss]).
 */
@Composable
internal fun StepScaffold(labels: List<String>, current: Int, content: @Composable ColumnScope.() -> Unit) {
    if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.wizard_step_of, current + 1, labels.size, labels[current]),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            content()
        }
    } else {
        // Roomy like a page: the step keeps its height from step to step, and fields read as rows
        // (name left, value right), as on a settings page.
        Row(Modifier.heightIn(min = StepContentMinHeight), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            StepList(labels, current, Modifier.width(196.dp))
            androidx.compose.runtime.CompositionLocalProvider(LocalSettingsPresentation provides SettingsPresentation.Page) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
            }
        }
    }
}

/**
 * The footer of a stepped dialog, following the footer rule: Back (or Cancel on the first step)
 * on the left, Next or the final action on the right. [finish] replaces Next on the last step.
 */
@Composable
internal fun androidx.compose.foundation.layout.RowScope.StepFooter(
    current: Int,
    count: Int,
    onStep: (Int) -> Unit,
    onCancel: () -> Unit,
    nextEnabled: Boolean,
    finish: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    if (current < count - 1) {
        TvActionButton(stringResource(R.string.wizard_next), { onStep(current + 1) }, enabled = nextEnabled, prominent = nextEnabled)
    } else {
        finish()
    }
    if (current > 0) TvActionButton(stringResource(R.string.back), { onStep(current - 1) }, modifier = Modifier.dialogFooterStart())
    else TvActionButton(stringResource(R.string.files_cancel), onCancel, modifier = Modifier.dialogFooterStart())
}

/** What the Back key does in a stepped dialog: one step back, closing only from the first step. */
internal fun previousStepOrDismiss(current: Int, onStep: (Int) -> Unit, onDismiss: () -> Unit) {
    if (current > 0) onStep(current - 1) else onDismiss()
}

/**
 * One line of the review step: what was chosen, and Change, which opens that step again.
 * Label and value read left, Change sits right.
 */
@Composable
internal fun StepSummaryRow(title: String, value: String, onChange: (() -> Unit)?, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodyLarge)
        }
        if (onChange != null) TvActionButton(stringResource(R.string.wizard_change), onChange, enabled = enabled)
    }
}

/**
 * Width of a stepped dialog: on a TV the step list needs room beside the fields, so the card is
 * wider than an ordinary dialog; phones keep their usual full-width card.
 */
@Composable
internal fun stepDialogWidthFraction(): Float? = if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) null else 0.8f

internal val StepDialogMaxWidth = 900.dp

/** Least height of a step on a TV, so short steps do not shrink the dialog. */
internal val StepContentMinHeight = 230.dp

/** A stepped dialog may be taller than an ordinary one: the step list and the fields need the room. */
internal const val StepDialogHeightFraction = 0.86f
