package com.music.bitchord.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.ui.icons.SfIcons

/** KO: how to get one AI's key: the steps, what to know first, and what people ask after. */
internal class KeyGuide(
    @param:StringRes val title: Int,
    val steps: List<Step>,
    val notes: List<Int>,
    val questions: List<Pair<Int, Int>>,
) {
    /** [url] is the page a step is done on, opened by a button named [action]. */
    class Step(
        @param:StringRes val title: Int,
        @param:StringRes val detail: Int,
        val url: String? = null,
        @param:StringRes val action: Int? = null,
    )
}

internal object GeminiKeyGuide {
    val guide = KeyGuide(
        title = R.string.key_guide_gemini_title,
        steps = listOf(
            KeyGuide.Step(
                R.string.key_guide_gemini_1, R.string.key_guide_gemini_1_detail,
                "https://aistudio.google.com/apikey", R.string.key_guide_open_studio,
            ),
            KeyGuide.Step(R.string.key_guide_gemini_2, R.string.key_guide_gemini_2_detail),
            KeyGuide.Step(R.string.key_guide_gemini_3, R.string.key_guide_gemini_3_detail),
        ),
        notes = listOf(R.string.key_guide_gemini_note_1, R.string.key_guide_gemini_note_2, R.string.key_guide_gemini_note_3),
        questions = listOf(
            R.string.key_guide_gemini_q_1 to R.string.key_guide_gemini_a_1,
            R.string.key_guide_gemini_q_2 to R.string.key_guide_gemini_a_2,
        ),
    )
}

internal object ClaudeKeyGuide {
    val guide = KeyGuide(
        title = R.string.key_guide_claude_title,
        steps = listOf(
            KeyGuide.Step(R.string.key_guide_claude_1, R.string.key_guide_claude_1_detail),
            KeyGuide.Step(
                R.string.key_guide_claude_2, R.string.key_guide_claude_2_detail,
                "https://platform.claude.com/settings/billing", R.string.key_guide_open_billing,
            ),
            KeyGuide.Step(
                R.string.key_guide_claude_3, R.string.key_guide_claude_3_detail,
                "https://platform.claude.com/settings/keys", R.string.key_guide_open_keys,
            ),
            KeyGuide.Step(R.string.key_guide_claude_4, R.string.key_guide_claude_4_detail),
            KeyGuide.Step(R.string.key_guide_claude_5, R.string.key_guide_claude_5_detail),
        ),
        notes = listOf(R.string.key_guide_claude_note_1, R.string.key_guide_claude_note_2, R.string.key_guide_claude_note_3),
        questions = listOf(
            R.string.key_guide_claude_q_1 to R.string.key_guide_claude_a_1,
            R.string.key_guide_claude_q_2 to R.string.key_guide_claude_a_2,
        ),
    )
}

internal fun keyGuideFor(provider: AiProviderId): KeyGuide = when (provider) {
    AiProviderId.GEMINI -> GeminiKeyGuide.guide
    AiProviderId.CLAUDE -> ClaudeKeyGuide.guide
}

/**
 * [provider]'s key guide, the same one wherever it is opened from: the first-use guide, the
 * key boxes in Settings and the help page. A window of its own, so Back closes only it and
 * what was being typed underneath stays.
 */
@Composable
internal fun KeyGuideWindow(provider: AiProviderId, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val guide = keyGuideFor(provider)
    val notesHeader = stringResource(R.string.key_guide_notes)
    val questionsHeader = stringResource(R.string.key_guide_questions)
    KoWindow(title = stringResource(guide.title), onBack = onDismiss) {
        windowCard(rows = guide.steps) { StepRow(guide.steps.indexOf(it) + 1, it) { url -> openInBrowser(context, url) } }
        windowCard(rows = guide.notes, header = notesHeader) { NoteRow(stringResource(it)) }
        windowCard(rows = guide.questions, header = questionsHeader) { (question, answer) ->
            QuestionRow(stringResource(question), stringResource(answer))
        }
    }
}

/** In the phone's browser; a device without one gets a notice instead of a crash. */
private fun openInBrowser(context: Context, url: String) {
    val page = Uri.parse(url)
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        // A Toast, not KoNotice: the notice would sit behind this window.
        Toast.makeText(context, context.getString(R.string.key_guide_no_browser, page.host), Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun StepRow(number: Int, step: KeyGuide.Step, onOpen: (String) -> Unit) {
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
                text = number.toString(),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.W700),
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = stringResource(step.title),
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = stringResource(step.detail),
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (step.url != null && step.action != null) {
                GuidePillButton(stringResource(step.action), trailingIcon = SfIcons.Open) { onOpen(step.url) }
            }
        }
    }
}

@Composable
private fun NoteRow(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        GuideBullet()
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun QuestionRow(question: String, answer: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = question,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W600),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = answer,
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 20.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
