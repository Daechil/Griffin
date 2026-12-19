package com.music.bitchord.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.ui.icons.SfIcons

/** KO: 3-step guide to creating a Gemini API key in Google AI Studio. */
internal object GeminiKeyGuide {
    const val KEYS_URL = "https://aistudio.google.com/apikey"

    class Step(
        val stepNumber: Int,
        @param:StringRes val titleRes: Int,
        @param:StringRes val bodyRes: Int,
        val actionUrl: String? = null,
        @param:StringRes val actionLabelRes: Int? = null,
    )

    val steps = listOf(
        Step(1, R.string.gemini_key_guide_step1_title, R.string.gemini_key_guide_step1_body, KEYS_URL, R.string.gemini_key_guide_step1_action),
        Step(2, R.string.gemini_key_guide_step2_title, R.string.gemini_key_guide_step2_body),
        Step(3, R.string.gemini_key_guide_step3_title, R.string.gemini_key_guide_step3_body),
    )
}

@Composable
internal fun GeminiKeyGuideWindow(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val notes = listOf(
        stringResource(R.string.gemini_key_guide_note_free),
        stringResource(R.string.gemini_key_guide_note_privacy),
        stringResource(R.string.gemini_key_guide_note_data),
    )
    val steps = GeminiKeyGuide.steps.map { step ->
        Triple(step, stringResource(step.titleRes), stringResource(step.bodyRes)) to step.actionLabelRes?.let { stringResource(it) }
    }
    val notesHeader = stringResource(R.string.claude_key_guide_notes_header)
    val stepsHeader = stringResource(R.string.claude_key_guide_steps_header)
    KoWindow(title = stringResource(R.string.gemini_key_guide_title), onBack = onDismiss) {
        windowCard(rows = notes, header = notesHeader) { GeminiNoteRow(it) }
        windowCard(rows = steps, header = stepsHeader) { (text, actionLabel) ->
            val (step, title, body) = text
            GeminiStepRow(
                stepNumber = step.stepNumber,
                title = title,
                body = body,
                actionLabel = actionLabel,
                onAction = step.actionUrl?.let { url -> { ClaudeKeyGuide.openInBrowser(context, url) } },
            )
        }
    }
}

@Composable
private fun GeminiNoteRow(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 7.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun GeminiStepRow(
    stepNumber: Int,
    title: String,
    body: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = stepNumber.toString(),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.W700),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (actionLabel != null && onAction != null) {
                Row(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .minimumInteractiveComponentSize()
                        .heightIn(min = 34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                        .clickable(role = Role.Button, onClick = onAction)
                        .padding(start = 12.dp, end = 9.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.W600),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Icon(
                        imageVector = SfIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}
