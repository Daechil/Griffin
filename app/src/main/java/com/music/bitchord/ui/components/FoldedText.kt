package com.music.bitchord.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.music.bitchord.R

/**
 * KO: a description cut to [maxLines], with a small "자세히" under it when it
 * did not fit. Tapping it unfolds the whole text in place, and "접기" folds it back.
 *
 * Text that fits shows exactly as a plain [Text] would, with nothing added.
 */
@Composable
internal fun FoldedText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 2,
) {
    var overflows by remember(text, maxLines) { mutableStateOf(false) }
    var expanded by rememberSaveable(text) { mutableStateOf(false) }
    Column(modifier.animateContentSize()) {
        Text(
            text = text,
            style = style,
            color = color,
            maxLines = if (expanded) Int.MAX_VALUE else maxLines,
            overflow = TextOverflow.Ellipsis,
            // Only measured while folded: unfolded text never overflows.
            onTextLayout = { layout -> if (!expanded) overflows = layout.hasVisualOverflow },
        )
        if (overflows || expanded) {
            val stateText = stringResource(
                if (expanded) R.string.folded_state_expanded else R.string.folded_state_collapsed,
            )
            Text(
                text = stringResource(if (expanded) R.string.folded_less else R.string.folded_more),
                style = style.copy(fontWeight = FontWeight.W600),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .clickable(role = Role.Button) { expanded = !expanded }
                    // TalkBack reads the label ("자세히"/"접기") and then which way the text is folded.
                    .semantics { stateDescription = stateText }
                    .heightIn(min = 48.dp)
                    .wrapContentHeight(Alignment.CenterVertically)
                    .padding(end = 16.dp),
            )
        }
    }
}
