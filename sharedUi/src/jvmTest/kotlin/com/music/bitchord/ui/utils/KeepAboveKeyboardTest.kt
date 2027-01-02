package com.music.bitchord.ui.utils

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.music.bitchord.ui.components.PillTextField
import kotlin.test.Test
import kotlin.test.assertTrue

/** KO: a key being typed low on a narrow phone's page with large type, as the keyboard slides up. */
class KeepAboveKeyboardTest {

    /** How far the key's box and its button reach below the top of the keyboard, or null where nothing can be drawn. */
    private fun hiddenBy(keyboardTop: Int, kept: Boolean, problem: Int = 0): Float? {
        val scene = runCatching { ImageComposeScene(360, 800, Density(1f, fontScale = 1.3f)) }.getOrNull() ?: return null
        var keyboard by mutableIntStateOf(0)
        var problemShown by mutableStateOf(false)
        var bottom = 0f
        val field = FocusRequester()
        return scene.use {
            it.setContent {
                LazyColumn(Modifier.fillMaxSize().padding(bottom = keyboard.dp)) {
                    item { Box(Modifier.height(600.dp)) }
                    item {
                        Column(
                            (if (kept) Modifier.keepAboveKeyboard { keyboard } else Modifier)
                                .onGloballyPositioned { at -> bottom = at.localToRoot(Offset(0f, at.size.height.toFloat())).y },
                        ) {
                            PillTextField("", {}, placeholder = "key", modifier = Modifier.focusRequester(field))
                            if (problemShown) Box(Modifier.fillMaxWidth().height(problem.dp))
                            Box(Modifier.fillMaxWidth().height(60.dp))
                        }
                    }
                    item { Box(Modifier.height(400.dp)) }
                }
            }
            var frame = 0L
            fun frames(count: Int, each: () -> Unit = {}) = repeat(count) {
                each()
                scene.render(frame++ * 16_000_000)
            }
            frames(5)
            field.requestFocus()
            frames(3)
            val step = (800 - keyboardTop) / 20
            frames(20) { keyboard += step }
            frames(60)
            // What is wrong with the key, said between the box and its button with the keyboard up all along.
            problemShown = problem > 0
            frames(60)
            bottom - keyboardTop
        }
    }

    @Test
    fun `the whole box and its button end up above the keyboard`() {
        val alone = hiddenBy(keyboardTop = 400, kept = false) ?: return
        assertTrue(alone > 0f, "the field alone already clears it, by ${-alone}")
        val kept = hiddenBy(keyboardTop = 400, kept = true)!!
        assertTrue(kept <= 0.5f, "$kept px still behind the keyboard")
    }

    @Test
    fun `so they do when what is wrong with the key is said under it`() {
        val kept = hiddenBy(keyboardTop = 400, kept = true, problem = 80) ?: return
        assertTrue(kept <= 0.5f, "$kept px behind the keyboard once the problem is shown")
    }
}
