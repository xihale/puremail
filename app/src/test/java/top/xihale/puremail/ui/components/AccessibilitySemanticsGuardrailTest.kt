package top.xihale.puremail.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AccessibilitySemanticsGuardrailTest {
    @Test
    fun productionCodeUsesAccessibleTogglePrimitivesAndSelectableRadioRows() {
        val mainSourceRoot = resolveMainSourceRoot()
        val approvedToggleComponentPaths =
            setOf(
                "top/xihale/puremail/ui/components/SectionCard.kt",
                "top/xihale/puremail/ui/components/AccessibilitySemantics.kt",
            )

        approvedToggleComponentPaths.forEach { approvedPath ->
            val approvedFile = File(mainSourceRoot, approvedPath)
            assertTrue(
                "Expected approved toggle component at ${approvedFile.path}",
                approvedFile.isFile,
            )
            assertTrue(
                "Expected $approvedPath to wrap Switch( or Checkbox(",
                RAW_TOGGLE_CALL_REGEX.containsMatchIn(approvedFile.readText()),
            )
        }

        val violations = mutableListOf<String>()
        mainSourceRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relativePath = file.relativeTo(mainSourceRoot).invariantSeparatorsPath
                val source = file.readText()
                violations +=
                    findAccessibilityViolations(
                        relativePath = relativePath,
                        source = source,
                        allowRawToggles = relativePath in approvedToggleComponentPaths,
                    )
            }

        assertTrue(
            "Found accessibility semantics guardrail violations:\n" +
                violations.joinToString(separator = "\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun guardrailRejectsUnlabeledRawSwitchAndCheckboxCalls() {
        val sample =
            """
            @Composable
            fun Sample() {
                Switch(
                    checked = true,
                    onCheckedChange = {},
                )
                Checkbox(
                    checked = false,
                    onCheckedChange = {},
                )
            }
            """.trimIndent()

        val violations = findAccessibilityViolations("Sample.kt", sample, allowRawToggles = false)
        assertEquals(2, violations.size)
        assertTrue(violations[0].contains("Sample.kt:3"))
        assertTrue(violations[1].contains("Sample.kt:7"))
    }

    @Test
    fun guardrailAllowsRawSwitchWithExplicitContentDescription() {
        val sample =
            """
            @Composable
            fun MultiActionRow() {
                Switch(
                    checked = true,
                    onCheckedChange = {},
                    modifier = Modifier.semantics { contentDescription = "Toggle alerts" },
                )
            }
            """.trimIndent()

        val violations = findAccessibilityViolations("MultiActionRow.kt", sample, allowRawToggles = false)
        assertTrue(violations.isEmpty())
    }

    @Test
    fun guardrailRejectsClickableWithRadioButtonRole() {
        val sample =
            """
            @Composable
            fun BadRadioRow() {
                Box(
                    modifier = Modifier.clickable(role = Role.RadioButton) {},
                )
            }
            """.trimIndent()

        val violations = findAccessibilityViolations("BadRadioRow.kt", sample, allowRawToggles = false)
        assertEquals(1, violations.size)
        assertTrue(violations[0].contains("BadRadioRow.kt:4"))
    }

    private fun findAccessibilityViolations(
        relativePath: String,
        source: String,
        allowRawToggles: Boolean,
    ): List<String> {
        val codeOnly = stripCommentsPreservingLineNumbers(source)
        val rawLines = source.lines()
        val violations = mutableListOf<String>()

        CLICKABLE_RADIO_REGEX.findAll(codeOnly).forEach { match ->
            val lineNumber = lineNumberAt(codeOnly, match.range.first)
            val snippet = rawLines.getOrElse(lineNumber - 1) { "" }.trim()
            violations +=
                "$relativePath:$lineNumber: Use Modifier.selectable(selected = ..., role = Role.RadioButton) " +
                "instead of clickable(role = Role.RadioButton): $snippet"
        }

        if (!allowRawToggles) {
            RAW_TOGGLE_CALL_REGEX.findAll(codeOnly).forEach { match ->
                val openParenIdx = match.range.last
                val callArgs = extractBalancedParentheses(codeOnly, openParenIdx)
                if (!CONTENT_DESCRIPTION_REGEX.containsMatchIn(callArgs)) {
                    val lineNumber = lineNumberAt(codeOnly, match.range.first)
                    val snippet = rawLines.getOrElse(lineNumber - 1) { "" }.trim()
                    violations +=
                        "$relativePath:$lineNumber: Raw Switch(/Checkbox( without explicit contentDescription; " +
                        "use SemanticToggleRow or SectionSwitchItem, or declare contentDescription on multi-action rows: $snippet"
                }
            }
        }

        return violations
    }

    private fun resolveMainSourceRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".").canonicalFile
        val candidates =
            listOf(
                File(cwd, "src/main/java"),
                File(cwd, "app/src/main/java"),
            )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/java from working directory: ${cwd.path}")
    }

    private fun stripCommentsPreservingLineNumbers(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var inBlockComment = false
        var inLineComment = false
        while (i < source.length) {
            val ch = source[i]
            if (inLineComment) {
                if (ch == '\n') {
                    inLineComment = false
                    out.append('\n')
                } else {
                    out.append(' ')
                }
                i++
            } else if (inBlockComment) {
                if (i + 1 < source.length && ch == '*' && source[i + 1] == '/') {
                    inBlockComment = false
                    out.append("  ")
                    i += 2
                } else {
                    out.append(if (ch == '\n') '\n' else ' ')
                    i++
                }
            } else if (i + 1 < source.length && ch == '/' && source[i + 1] == '/') {
                inLineComment = true
                out.append("  ")
                i += 2
            } else if (i + 1 < source.length && ch == '/' && source[i + 1] == '*') {
                inBlockComment = true
                out.append("  ")
                i += 2
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }

    private fun extractBalancedParentheses(
        source: String,
        openParenIdx: Int,
    ): String {
        var depth = 0
        var i = openParenIdx
        while (i < source.length) {
            when (source[i]) {
                '(' -> {
                    depth++
                }

                ')' -> {
                    depth--
                    if (depth == 0) {
                        return source.substring(openParenIdx, i + 1)
                    }
                }
            }
            i++
        }
        return source.substring(openParenIdx)
    }

    private fun lineNumberAt(
        source: String,
        index: Int,
    ): Int {
        var line = 1
        for (i in 0 until index.coerceAtMost(source.length)) {
            if (source[i] == '\n') line++
        }
        return line
    }

    private companion object {
        val RAW_TOGGLE_CALL_REGEX = Regex("""(?<!\w)(?:Switch|Checkbox)\s*\(""")
        val CONTENT_DESCRIPTION_REGEX = Regex("""\bcontentDescription\b""")
        val CLICKABLE_RADIO_REGEX = Regex("""\bclickable\s*\([^)]*role\s*=\s*Role\.RadioButton""")
    }
}
