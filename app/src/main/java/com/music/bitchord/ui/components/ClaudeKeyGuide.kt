package com.music.bitchord.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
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

/** KO: how to make a Claude API key on platform.claude.com, step by step. */
internal object ClaudeKeyGuide {
    const val KEYS_URL = "https://platform.claude.com/settings/keys"
    const val BILLING_URL = "https://platform.claude.com/settings/billing"

    class Step(
        val stepNumber: Int,
        @param:StringRes val titleRes: Int,
        @param:StringRes val bodyRes: Int,
        val actionUrl: String? = null,
        @param:StringRes val actionLabelRes: Int? = null,
    )

    val steps = listOf(
        Step(1, R.string.claude_key_guide_step1_title, R.string.claude_key_guide_step1_body),
        Step(2, R.string.claude_key_guide_step2_title, R.string.claude_key_guide_step2_body, BILLING_URL, R.string.claude_key_guide_step2_action),
        Step(3, R.string.claude_key_guide_step3_title, R.string.claude_key_guide_step3_body, KEYS_URL, R.string.claude_key_guide_step3_action),
        Step(4, R.string.claude_key_guide_step4_title, R.string.claude_key_guide_step4_body),
        Step(5, R.string.claude_key_guide_step5_title, R.string.claude_key_guide_step5_body),
    )

    /** In the phone's browser; a device without one gets a notice instead of a crash. */
    fun openInBrowser(context: Context, url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            // A Toast, not KoNotice: the notice would sit behind this Dialog.
            Toast.makeText(context, context.getString(R.string.claude_key_guide_browser_error), Toast.LENGTH_LONG).show()
        }
    }
}

/**
 * A window of its own (a [KoWindow] Dialog), so it opens over the welcome guide's window or a
 * Settings alert alike; Back closes only this window and leaves whatever opened it as it was.
 */
@Composable
internal fun ClaudeKeyGuideWindow(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val notes = listOf(
        stringResource(R.string.claude_key_guide_note_separate),
        stringResource(R.string.claude_key_guide_note_cost),
        stringResource(R.string.claude_key_guide_note_privacy),
    )
    val steps = ClaudeKeyGuide.steps.map { step ->
        Triple(step, stringResource(step.titleRes), stringResource(step.bodyRes)) to step.actionLabelRes?.let { stringResource(it) }
    }
    val faq = listOf(
        stringResource(R.string.claude_key_guide_faq_google_q) to stringResource(R.string.claude_key_guide_faq_google_a),
        stringResource(R.string.claude_key_guide_faq_cost_q) to stringResource(R.string.claude_key_guide_faq_cost_a),
    )
    val notesHeader = stringResource(R.string.claude_key_guide_notes_header)
    val stepsHeader = stringResource(R.string.claude_key_guide_steps_header)
    val faqHeader = stringResource(R.string.claude_key_guide_faq_header)
    KoWindow(title = stringResource(R.string.claude_key_guide_title), onBack = onDismiss) {
        windowCard(rows = notes, header = notesHeader) { NoteRow(it) }
        windowCard(rows = steps, header = stepsHeader) { (text, actionLabel) ->
            val (step, title, body) = text
            StepRow(
                stepNumber = step.stepNumber,
                title = title,
                body = body,
                actionLabel = actionLabel,
                onAction = step.actionUrl?.let { url -> { ClaudeKeyGuide.openInBrowser(context, url) } },
            )
        }
        windowCard(rows = faq, header = faqHeader) { (q, a) -> FaqRow(question = q, answer = a) }
    }
}

@Composable
private fun NoteRow(text: String) {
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
private fun StepRow(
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

@Composable
private fun FaqRow(question: String, answer: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = question,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.W600),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = answer,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
