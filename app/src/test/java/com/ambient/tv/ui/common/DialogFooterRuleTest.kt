package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * One footer rule for every dialog: Back and Cancel on the left, Next / Save / Close and the other
 * actions on the right. The dismissing button stays the last one in code (focus order), only its place
 * moves. A confirmation that must start on Cancel takes the first focus with [initialDialogFocus].
 */
class DialogFooterRuleTest {
    // The buttons that must come last in code. Some confirmations deliberately put their Cancel
    // (settings_link_cancel) first so it takes the first focus; it still sits on the left.
    private val dismissKeys = setOf("back", "files_cancel", "common_back", "companion_close", "action_close")

    @Test
    fun backOrCancelIsTheLastFooterButton() {
        val root = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
        val button = Regex("""TvActionButton\(\s*(?:text\s*=\s*)?stringResource\((?:if \([^)]*\) )?R\.string\.(\w+)""")
        val offenders = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val source = file.readText()
            Regex("""\bfooter\s*=\s*\{""").findAll(source).forEach { match ->
                val body = lambdaBody(source, match.range.last)
                val keys = button.findAll(body).map { it.groupValues[1] }.toList()
                if (keys.any { it in dismissKeys } && keys.last() !in dismissKeys) {
                    val line = source.substring(0, match.range.first).count { it == '\n' } + 1
                    offenders += "${file.relativeTo(root).path}:$line $keys"
                }
            }
        }
        assertEquals("Footers with Back/Cancel not last", emptyList<String>(), offenders)
    }

    /** Back and Cancel are always shown on the left of a dialog footer ([dialogFooterStart]); Next, Save, Close etc. sit right. */
    @Test
    fun backAndCancelSitOnTheLeft() {
        val root = listOf(java.io.File("src/main/java"), java.io.File("app/src/main/java")).first { it.isDirectory }
        val back = Regex("""TvActionButton\(\s*(?:text\s*=\s*)?(?:[\w.]*\.)?stringResource\(R\.string\.(?:back|common_back|files_cancel|player_cancel|settings_link_cancel)\)""")
        val offenders = mutableListOf<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val source = file.readText()
            Regex("""\bfooter\s*=\s*\{""").findAll(source).forEach { match ->
                val body = lambdaBody(source, match.range.last)
                back.findAll(body).forEach { call ->
                    val rest = body.substring(call.range.first).let { it.substring(0, callEnd(it)) }
                    if ("dialogFooterStart" !in rest) {
                        val line = source.substring(0, match.range.first).count { it == '\n' } + 1
                        offenders += "${file.relativeTo(root).path}:$line"
                    }
                }
            }
        }
        assertEquals("Back/Cancel buttons not marked for the left side", emptyList<String>(), offenders)
    }

    /** Length of the call starting at the beginning of [text], up to its closing parenthesis. */
    private fun callEnd(text: String): Int {
        var depth = 0
        text.forEachIndexed { i, c ->
            if (c == '(') depth++
            if (c == ')' && --depth == 0) return i + 1
        }
        return text.length
    }

    /** The text of the lambda whose opening brace is at [open]. */
    private fun lambdaBody(source: String, open: Int): String {
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return source.substring(open, i + 1)
            }
        }
        return source.substring(open)
    }
}
