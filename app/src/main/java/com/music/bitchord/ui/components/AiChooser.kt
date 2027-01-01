package com.music.bitchord.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.AiProviderId
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.utils.keepAboveKeyboard

internal enum class AiKeySave { SAVED, FORMAT, OTHER_AI, STORAGE }

/**
 * KO: takes [raw] as [provider]'s key and starts using it: the key, free or paid for Gemini,
 * the AI in use, AI translation on. Only its shape is checked, here on the phone. Anything
 * but SAVED leaves every setting as it was, and the other AI's key is never touched.
 */
internal fun saveAiKey(provider: AiProviderId, raw: String, freeTier: Boolean): AiKeySave {
    val key = ClaudeKeyCheck.cleanPasted(raw)
    when (ClaudeKeyCheck.validate(provider, key)) {
        ClaudeKeyCheck.Validation.VALID -> Unit
        ClaudeKeyCheck.Validation.INVALID -> return AiKeySave.FORMAT
        else -> return AiKeySave.OTHER_AI
    }
    when (provider) {
        AiProviderId.CLAUDE -> AppSettings.setClaudeApiKey(key)
        AiProviderId.GEMINI -> {
            if (!AppSettings.setGeminiApiKey(key)) return AiKeySave.STORAGE
            AppSettings.setGeminiFreeTier(freeTier)
        }
    }
    AppSettings.setAiProvider(provider)
    AppSettings.setClaudeTranslation(true)
    return AiKeySave.SAVED
}

/** Forgets [provider]'s key; AI translation goes off with it only when that AI was the one in use. */
internal fun removeAiKey(provider: AiProviderId) {
    when (provider) {
        AiProviderId.CLAUDE -> AppSettings.setClaudeApiKey("")
        AiProviderId.GEMINI -> AppSettings.setGeminiApiKey("")
    }
    if (AppSettings.aiProvider.value == provider) AppSettings.setClaudeTranslation(false)
}

/** The card open before anyone picks one: the AI whose key is saved, the one in use first; none without a key. */
internal fun firstOpenCard(active: AiProviderId, hasClaude: Boolean, hasGemini: Boolean): AiProviderId? {
    val saved = listOfNotNull(AiProviderId.GEMINI.takeIf { hasGemini }, AiProviderId.CLAUDE.takeIf { hasClaude })
    return active.takeIf { it in saved } ?: saved.firstOrNull()
}

private class AiText(
    val id: AiProviderId,
    @param:StringRes val name: Int,
    @param:StringRes val intro: Int,
    @param:StringRes val keyLabel: Int,
    @param:StringRes val saved: Int,
    @param:StringRes val format: Int,
    @param:StringRes val looksOther: Int,
    @param:StringRes val switchOther: Int,
)

private val AI_TEXTS = listOf(
    AiText(
        AiProviderId.GEMINI, R.string.ai_choice_gemini_name, R.string.ai_choice_gemini_intro, R.string.gemini_api_key,
        R.string.ai_choice_saved_gemini, R.string.ai_choice_format_gemini, R.string.ai_choice_looks_claude, R.string.ai_choice_switch_claude,
    ),
    AiText(
        AiProviderId.CLAUDE, R.string.ai_choice_claude_name, R.string.ai_choice_claude_intro, R.string.claude_api_key,
        R.string.ai_choice_saved_claude, R.string.ai_choice_format_claude, R.string.ai_choice_looks_gemini, R.string.ai_choice_switch_gemini,
    ),
)

/**
 * KO: Gemini or Claude, and the key for it: the guide's third page, and what the lyrics' word
 * about AI opens. Opening a card changes nothing; only saving does. What is typed lives in
 * the open card alone (never in saved state) and is dropped as it closes.
 */
@Composable
internal fun AiChooser(onKeyGuide: (AiProviderId) -> Unit, modifier: Modifier = Modifier) {
    val claudeKey by AppSettings.claudeApiKey.collectAsStateWithLifecycle()
    val geminiKey by AppSettings.geminiApiKey.collectAsStateWithLifecycle()
    val active by AppSettings.aiProvider.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf<AiProviderId?>(null) }
    // A key pasted into the wrong card, on its way to the right one.
    var carried by remember { mutableStateOf("") }
    val open = if (picking) picked else firstOpenCard(active, claudeKey.isNotBlank(), geminiKey.isNotBlank())
    fun show(id: AiProviderId?, key: String = "") {
        carried = key
        picked = id
        picking = true
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AI_TEXTS.forEach { text ->
            AiCard(
                text = text,
                hasKey = (if (text.id == AiProviderId.CLAUDE) claudeKey else geminiKey).isNotBlank(),
                active = active == text.id,
                open = open == text.id,
                carried = carried,
                onToggle = { show(text.id.takeIf { open != it }) },
                // [carried] stays: clearing it would start the card over, and its "saved" line with it.
                onSettled = {
                    picked = text.id
                    picking = true
                },
                onSwitch = { key -> show(AiProviderId.entries.first { it != text.id }, key) },
                onKeyGuide = { onKeyGuide(text.id) },
            )
        }
    }
}

@Composable
private fun AiCard(
    text: AiText,
    hasKey: Boolean,
    active: Boolean,
    open: Boolean,
    carried: String,
    onToggle: () -> Unit,
    /** A key was saved or deleted here: this card stays open. */
    onSettled: () -> Unit,
    onSwitch: (String) -> Unit,
    onKeyGuide: () -> Unit,
) {
    val aiOn by AppSettings.claudeTranslation.collectAsStateWithLifecycle()
    val shape = RoundedCornerShape(14.dp)
    val keySaved = stringResource(R.string.ai_choice_has_key)
    val expanded = stringResource(if (open) R.string.guide_expanded else R.string.guide_collapsed)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(
                1.dp,
                if (open) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                shape,
            ),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics { stateDescription = expanded }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(text.name),
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.W600),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (hasKey) {
                        Icon(SfIcons.Check, keySaved, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                    }
                    if (hasKey && active && aiOn) {
                        Text(
                            text = stringResource(R.string.ai_choice_in_use),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = stringResource(text.intro),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            GuideExpandArrow(open)
        }
        if (open) {
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
            // Anew for a key brought over from the other card.
            key(carried) { AiKeyForm(text, hasKey, active, aiOn, carried, onSettled, onSwitch, onKeyGuide) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AiKeyForm(
    text: AiText,
    hasKey: Boolean,
    active: Boolean,
    aiOn: Boolean,
    carried: String,
    onSettled: () -> Unit,
    onSwitch: (String) -> Unit,
    onKeyGuide: () -> Unit,
) {
    val savedFree by AppSettings.geminiFreeTier.collectAsStateWithLifecycle()
    // remember, not rememberSaveable: a key being typed is never written to saved state.
    var typed by remember { mutableStateOf(carried) }
    var free by remember { mutableStateOf(savedFree) }
    var changing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<AiKeySave?>(null) }
    val focus = LocalFocusManager.current
    fun save() {
        if (typed.isBlank()) return
        val outcome = saveAiKey(text.id, typed, free)
        result = outcome
        if (outcome == AiKeySave.SAVED) {
            typed = ""
            changing = false
            focus.clearFocus()
            onSettled()
        }
    }
    val buttons = Arrangement.spacedBy(8.dp)
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (hasKey && !changing) {
            Row(
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(SfIcons.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                Text(
                    text = stringResource(if (result == AiKeySave.SAVED) text.saved else R.string.ai_choice_has_key),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.W600),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (active && aiOn) AfterKey(costs = text.id == AiProviderId.CLAUDE || !savedFree, ahead = text.id == AiProviderId.CLAUDE)
            if (!active) {
                GuidePrimaryButton(stringResource(R.string.ai_choice_use_this), compact = true) { AppSettings.setAiProvider(text.id) }
            } else if (!aiOn) {
                GuidePrimaryButton(stringResource(R.string.ai_choice_turn_on), compact = true) { AppSettings.setClaudeTranslation(true) }
            }
            FlowRow(horizontalArrangement = buttons, itemVerticalAlignment = Alignment.CenterVertically) {
                GuidePillButton(stringResource(R.string.ai_choice_change_key)) {
                    result = null
                    changing = true
                }
                GuidePillButton(stringResource(R.string.ai_choice_how_to_key), trailingIcon = SfIcons.ChevronRight, onClick = onKeyGuide)
                TextButton(
                    onClick = {
                        removeAiKey(text.id)
                        result = null
                        onSettled()
                    },
                ) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            }
            return@Column
        }
        if (text.id == AiProviderId.GEMINI) {
            Column(Modifier.selectableGroup()) {
                TierRow(free, R.string.ai_choice_free, R.string.ai_choice_free_detail) { free = true }
                TierRow(!free, R.string.ai_choice_paid, R.string.ai_choice_paid_detail) { free = false }
            }
        }
        GuidePillButton(stringResource(R.string.ai_choice_how_to_key), trailingIcon = SfIcons.ChevronRight, onClick = onKeyGuide)
        // The box, what is wrong with it and its button: typing scrolls only the line being typed clear of the keyboard.
        val ime = WindowInsets.ime
        val density = LocalDensity.current
        Column(Modifier.keepAboveKeyboard { ime.getBottom(density) }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PillTextField(
                value = typed,
                onValueChange = { typed = it; result = null },
                placeholder = stringResource(text.keyLabel),
                isPassword = true,
                // The card is already surfaceVariant.
                container = MaterialTheme.colorScheme.surface,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
            )
            val problem = when (result) {
                AiKeySave.FORMAT -> text.format
                AiKeySave.OTHER_AI -> text.looksOther
                AiKeySave.STORAGE -> R.string.ai_choice_storage_failed
                else -> null
            }
            if (problem != null) {
                FlowRow(
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = buttons,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(problem), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    if (result == AiKeySave.OTHER_AI) {
                        GuidePillButton(stringResource(text.switchOther)) { onSwitch(typed) }
                    }
                }
            }
            Row(horizontalArrangement = buttons, verticalAlignment = Alignment.CenterVertically) {
                GuidePrimaryButton(stringResource(R.string.ai_choice_save), enabled = typed.isNotBlank(), compact = true, onClick = ::save)
                if (changing) {
                    TextButton(onClick = { changing = false; typed = ""; result = null }) { Text(stringResource(R.string.cancel)) }
                }
            }
        }
    }
}

@Composable
private fun TierRow(selected: Boolean, @StringRes name: Int, @StringRes detail: Int, onSelect: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(stringResource(name), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.W600), color = MaterialTheme.colorScheme.onSurface)
            Text(stringResource(detail), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What is worth setting once a key works: translating by itself and, where it costs, where to stop. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AfterKey(costs: Boolean, ahead: Boolean) {
    val mode by AppSettings.autoTranslation.collectAsStateWithLifecycle()
    val cap by AppSettings.claudeMonthlyCap.collectAsStateWithLifecycle()
    val auto = mode != AppSettings.AUTO_TRANSLATE_OFF
    val setAuto = { on: Boolean -> AppSettings.setAutoTranslation(if (on) AppSettings.AUTO_TRANSLATE_ANY else AppSettings.AUTO_TRANSLATE_OFF) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { setAuto(!auto) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.auto_translation),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        IosSwitch(checked = auto, onCheckedChange = setAuto)
    }
    if (costs) {
        val none = stringResource(R.string.claude_monthly_cap_none)
        val format = koFormat()
        Column {
            Text(stringResource(R.string.claude_monthly_cap), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val chosen = MONTHLY_CAPS.minBy { kotlin.math.abs(it - cap) }
                MONTHLY_CAPS.forEach { value ->
                    FilterChip(if (value <= 0.0) none else format.limit(value), selected = value == chosen) { AppSettings.setClaudeMonthlyCap(value) }
                }
            }
        }
    }
    if (ahead) {
        Text(
            text = stringResource(R.string.ai_choice_ahead),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** [AiChooser] on its own, for who finished the guide without an AI. */
@Composable
internal fun AiChooserWindow(onDismiss: () -> Unit) {
    var keyGuide by remember { mutableStateOf<AiProviderId?>(null) }
    KoWindow(title = stringResource(R.string.guide_ai_choose), onBack = onDismiss) {
        item { AiChooser(onKeyGuide = { keyGuide = it }, modifier = Modifier.padding(16.dp)) }
    }
    keyGuide?.let { KeyGuideWindow(it, onDismiss = { keyGuide = null }) }
}
