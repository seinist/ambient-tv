package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * One footer rule for every dialog: the main action first, Back / Cancel / Close last (rightmost on
 * TV, at the bottom or right on phones). A confirmation that must start on Cancel keeps it on the
 * right and takes the first focus with [initialDialogFocus].
 */
class DialogFooterRuleTest {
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
