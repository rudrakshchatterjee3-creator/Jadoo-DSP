package com.jadoo.amp.ui

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.jadoo.amp.R
import com.jadoo.amp.audio.HearPrint
import com.jadoo.amp.audio.HearTestSession
import com.jadoo.amp.ui.theme.JadooTheme

/** Where one tone is: quiet lead-in, rising, held at the tapped level, or never heard. */
internal enum class TonePhase { Waiting, Rising, Held, NotHeard }

/**
 * One tone of the test: a big button ("I hear it", then "Next"), a restart, and
 * every pitch of both ears so any finished one can be redone. Nothing on screen
 * follows the tone's level, or the eyes would answer for the ears.
 */
@Composable
internal fun HearPrintTestStep(
    session: HearTestSession,
    tone: HearTestSession.Tone,
    phase: TonePhase,
    canNext: Boolean,
    @StringRes notice: Int?,
    onMain: () -> Unit,
    onAgain: () -> Unit,
    onRedo: (HearTestSession.Tone) -> Unit,
    /** Leaves this ear out; null when it can't be (the other ear was skipped already). */
    onSkipEar: (() -> Unit)? = null
) {
    val haptics = LocalHapticFeedback.current
    val finished = phase == TonePhase.Held || phase == TonePhase.NotHeard
    val fill by animateColorAsState(
        if (finished) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer,
        JadooTheme.motion.fastSpec(), label = "hp_fill")
    val onFill = if (finished) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer
    val ear = earName(tone.ear)
    val title = if (session.readingCount(tone) > 0) stringResource(R.string.hp_checking, ear)
    else stringResource(R.string.hp_progress_ear, ear, (session.done + 1).coerceAtMost(session.total), session.total)
    val label = stringResource(if (finished) R.string.hp_next else R.string.hp_i_hear)
    val hint = stringResource(
        when (phase) {
            TonePhase.Held -> R.string.hp_held
            TonePhase.NotHeard -> R.string.hp_not_heard_now
            else -> R.string.hp_listen
        }
    )

    StepLayout(centered = false) {
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
             modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite; heading() })
        Text(pitchName(tone.point) + " Hz", style = MaterialTheme.typography.headlineMedium,
             fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(16.dp))
        Box(
            Modifier
                .size(180.dp)
                .clip(CircleShape)
                .background(fill)
                .clickable(enabled = !finished || canNext, role = Role.Button) {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onMain()
                },
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.Hearing, null, tint = onFill, modifier = Modifier.size(40.dp))
                Text(label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold,
                     textAlign = TextAlign.Center, color = onFill,
                     modifier = Modifier.padding(top = 8.dp, start = 16.dp, end = 16.dp))
            }
        }
        Text(hint, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
             color = MaterialTheme.colorScheme.onSurfaceVariant,
             modifier = Modifier.padding(top = 12.dp, start = 16.dp, end = 16.dp)
                 .semantics { liveRegion = LiveRegionMode.Polite })
        if (notice != null) {
            Text(stringResource(notice), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                 color = MaterialTheme.colorScheme.tertiary,
                 modifier = Modifier.padding(top = 8.dp, start = 16.dp, end = 16.dp)
                     .semantics { liveRegion = LiveRegionMode.Polite })
        }
        // Always laid out, so the page doesn't jump when a tone is held.
        TextButton(onClick = onAgain, enabled = finished, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.hp_again))
        }
        PitchPicker(session, tone, onRedo)
        if (onSkipEar != null) {
            TextButton(onClick = onSkipEar, modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.hp_skip_ear, ear))
            }
        }
    }
}

/** Every pitch of both ears; the finished ones can be tapped to redo them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PitchPicker(
    session: HearTestSession,
    current: HearTestSession.Tone?,
    onRedo: (HearTestSession.Tone) -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(stringResource(R.string.hp_redo_hint), style = MaterialTheme.typography.bodySmall,
             color = MaterialTheme.colorScheme.onSurfaceVariant)
        HearTestSession.Ear.values().filter { !session.isSkipped(it) }.forEach { ear ->
            val name = earName(ear)
            Text(name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HearPrint.ORDER.sorted().forEach { point ->
                    val t = HearTestSession.Tone(ear, point)
                    val done = session.readingCount(t) > 0
                    val pitch = pitchName(point)
                    val description = "$name, $pitch Hz"
                    FilterChip(
                        selected = t == current,
                        enabled = done || t == current,
                        onClick = { if (done) onRedo(t) },
                        label = { Text(if (done) "$pitch ✓" else pitch) },
                        modifier = Modifier.semantics { contentDescription = description }
                    )
                }
            }
        }
    }
}

@Composable
private fun earName(ear: HearTestSession.Ear): String =
    stringResource(if (ear == HearTestSession.Ear.Left) R.string.hp_ear_left else R.string.hp_ear_right)

private fun pitchName(point: Int): String {
    val hz = HearPrint.TEST_FREQS_HZ[point].toInt()
    return if (hz >= 1000) "${hz / 1000}k" else "$hz"
}
