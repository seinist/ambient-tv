package com.ambient.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/**
 * A post's full text on its page (Monogram, X): one block per paragraph. Each paragraph is a
 * focus stop, so D-pad down scrolls through a long post and shows where it is.
 */
@Composable
fun PostTextParagraphs(text: String) {
    val paragraphs = remember(text) { postParagraphs(text) }
    paragraphs.forEach { paragraph ->
        var focused by remember { mutableStateOf(false) }
        Text(paragraph, style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth()
                .background(
                    if (focused) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent,
                    RoundedCornerShape(8.dp))
                .onFocusChanged { focused = it.isFocused }
                .focusable())
    }
}

/** The paragraphs of a post: split at blank lines, trimmed, empty ones dropped. */
fun postParagraphs(text: String): List<String> =
    text.split(Regex("\\n\\s*\\n")).map(String::trim).filter(String::isNotEmpty)
