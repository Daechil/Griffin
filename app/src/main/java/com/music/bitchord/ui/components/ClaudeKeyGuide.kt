package com.music.bitchord.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.music.bitchord.R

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
        windowCard(rows = notes, header = notesHeader) { WindowLine(title = it, mark = "•") }
        windowCard(rows = steps, header = stepsHeader) { (text, actionLabel) ->
            val (step, title, body) = text
            Column {
                WindowLine(title = title, detail = body, mark = step.stepNumber.toString())
                val url = step.actionUrl
                if (url != null && actionLabel != null) {
                    WindowAction(label = actionLabel, onClick = { ClaudeKeyGuide.openInBrowser(context, url) })
                }
            }
        }
        windowCard(rows = faq, header = faqHeader) { (q, a) -> WindowLine(title = q, detail = a) }
    }
}
