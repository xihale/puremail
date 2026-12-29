package top.xihale.puremail.ui.components

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static source guardrails enforcing `DESIGN.md` §1, §2 & §4 paper-on-tray surface, token,
 * divider, and border rules:
 * - Feature screens must not reference `surfaceContainerLowest` directly (it resolves to `#000000`
 *   in Pure Dark mode); use shared theme-aware helpers in `EditorialStationery.kt` instead.
 * - Feature screens must not apply raw `BorderStroke(1.dp, ...)` on `Surface` or card calls; use
 *   `StationeryPaperCard` or `thingsPaperBorder()` instead.
 * - Feature screens must not hardcode raw `Color(0x...)` literals; define semantic tokens in
 *   `theme/Color.kt` instead.
 * - Feature screens must not use 1dp or `outlineVariant` `HorizontalDivider` calls; use `0.5.dp`
 *   `editorialHairlineColor(subtle = true)` or spaced `StationeryPaperCard` rows instead.
 * - `stationeryTextFieldColors()` must default to `thingsNestedInputContainerColor()` rather than
 *   hardcoding `surfaceContainerLow`.
 */
class StationerySurfaceGuardrailTest {
    @Test
    fun featureScreensDoNotUseSurfaceContainerLowestDirectly() {
        val mainSourceRoot = resolveMainSourceRoot()
        val stationeryPath = "top/xihale/puremail/ui/components/EditorialStationery.kt"
        val stationeryFile = File(mainSourceRoot, stationeryPath)
        assertTrue(
            "Expected EditorialStationery.kt at ${stationeryFile.path}",
            stationeryFile.isFile,
        )

        val surfaceContainerLowestRegex = Regex("""\bsurfaceContainerLowest\b""")
        assertTrue(
            "Expected EditorialStationery.kt to encapsulate theme-aware surfaceContainerLowest helpers",
            surfaceContainerLowestRegex.containsMatchIn(stationeryFile.readText()),
        )

        val featureRoot = File(mainSourceRoot, "top/xihale/puremail/feature")
        assertTrue("Expected feature source directory at ${featureRoot.path}", featureRoot.isDirectory)

        val violations = mutableListOf<String>()
        featureRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relativePath = file.relativeTo(mainSourceRoot).invariantSeparatorsPath
                var inBlockComment = false
                file.readLines().forEachIndexed { index, rawLine ->
                    val codeOnly = stripCommentsFromLine(rawLine, inBlockComment)
                    inBlockComment = codeOnly.second
                    if (surfaceContainerLowestRegex.containsMatchIn(codeOnly.first)) {
                        violations += "$relativePath:${index + 1}: ${rawLine.trim()}"
                    }
                }
            }

        assertTrue(
            "Found raw surfaceContainerLowest references in feature screens; use StationeryPaperCard or " +
                "theme-aware helpers in $stationeryPath instead:\n" +
                violations.joinToString(separator = "\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun featureScreensDoNotApplyRaw1dpBorderStrokeOnCards() {
        val mainSourceRoot = resolveMainSourceRoot()
        val featureRoot = File(mainSourceRoot, "top/xihale/puremail/feature")
        assertTrue("Expected feature source directory at ${featureRoot.path}", featureRoot.isDirectory)

        val rawSurfaceVariantBorderRegex =
            Regex("""BorderStroke\s*\(\s*(?:width\s*=\s*)?1\.dp\s*,[^)]*surfaceVariant""")
        val surfaceOrCardCallRegex =
            Regex("""\b(?:Surface|Card|OutlinedCard|ElevatedCard|StationeryPaperCard)\s*\(""")
        val oneDpBorderRegex =
            Regex("""BorderStroke\s*\(\s*(?:width\s*=\s*)?1\.dp\b""")

        val violations = mutableListOf<String>()
        featureRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relativePath = file.relativeTo(mainSourceRoot).invariantSeparatorsPath
                val codeLines = stripComments(file.readLines())

                codeLines.forEachIndexed { index, codeLine ->
                    if (rawSurfaceVariantBorderRegex.containsMatchIn(codeLine)) {
                        violations += "$relativePath:${index + 1}: ${codeLine.trim()}"
                    }
                    if (surfaceOrCardCallRegex.containsMatchIn(codeLine)) {
                        val windowEnd = minOf(codeLines.size, index + 12)
                        val windowText = codeLines.subList(index, windowEnd).joinToString(" ")
                        if (oneDpBorderRegex.containsMatchIn(windowText)) {
                            violations += "$relativePath:${index + 1}: Surface/card call uses raw 1.dp BorderStroke"
                        }
                    }
                }
            }

        assertTrue(
            "Found raw BorderStroke(1.dp, ...) on Surface or card calls in feature screens; use " +
                "StationeryPaperCard and thingsPaperBorder() instead:\n" +
                violations.joinToString(separator = "\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun featureScreensDoNotUseRawHexColorLiterals() {
        val mainSourceRoot = resolveMainSourceRoot()
        val featureRoot = File(mainSourceRoot, "top/xihale/puremail/feature")
        assertTrue("Expected feature source directory at ${featureRoot.path}", featureRoot.isDirectory)

        val rawHexColorRegex = Regex("""\bColor\s*\(\s*0x[0-9a-fA-F_]+""")
        val violations = mutableListOf<String>()

        featureRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relativePath = file.relativeTo(mainSourceRoot).invariantSeparatorsPath
                val codeLines = stripComments(file.readLines())
                codeLines.forEachIndexed { index, codeLine ->
                    if (rawHexColorRegex.containsMatchIn(codeLine)) {
                        violations += "$relativePath:${index + 1}: ${codeLine.trim()}"
                    }
                }
            }

        assertTrue(
            "Found raw Color(0x...) literals in feature screens; define named semantic tokens in " +
                "top/xihale/puremail/theme/Color.kt instead:\n" +
                violations.joinToString(separator = "\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun featureScreensDoNotUse1dpOrOutlineVariantHorizontalDividers() {
        val mainSourceRoot = resolveMainSourceRoot()
        val featureRoot = File(mainSourceRoot, "top/xihale/puremail/feature")
        assertTrue("Expected feature source directory at ${featureRoot.path}", featureRoot.isDirectory)

        val dividerCallRegex = Regex("""\bHorizontalDivider\s*\(""")
        val oneDpRegex = Regex("""\b1\.dp\b""")
        val outlineVariantRegex = Regex("""\boutlineVariant\b""")
        val violations = mutableListOf<String>()

        featureRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relativePath = file.relativeTo(mainSourceRoot).invariantSeparatorsPath
                val codeLines = stripComments(file.readLines())
                codeLines.forEachIndexed { index, codeLine ->
                    val match = dividerCallRegex.find(codeLine) ?: return@forEachIndexed
                    val callArgs = extractBalancedCallArguments(codeLines, index, match.range.last)
                    if (oneDpRegex.containsMatchIn(callArgs) || outlineVariantRegex.containsMatchIn(callArgs)) {
                        violations += "$relativePath:${index + 1}: HorizontalDivider uses 1.dp or outlineVariant"
                    }
                }
            }

        assertTrue(
            "Found 1.dp or outlineVariant HorizontalDivider calls in feature screens; use 0.5.dp " +
                "editorialHairlineColor(subtle = true) or spaced StationeryPaperCard rows instead:\n" +
                violations.joinToString(separator = "\n"),
            violations.isEmpty(),
        )
    }

    @Test
    fun stationeryTextFieldColorsUsesThingsNestedInputContainerColor() {
        val mainSourceRoot = resolveMainSourceRoot()
        val stationeryPath = "top/xihale/puremail/ui/components/EditorialStationery.kt"
        val stationeryFile = File(mainSourceRoot, stationeryPath)
        assertTrue(
            "Expected EditorialStationery.kt at ${stationeryFile.path}",
            stationeryFile.isFile,
        )

        val codeLines = stripComments(stationeryFile.readLines())
        val startIndex = codeLines.indexOfFirst { it.contains("fun stationeryTextFieldColors(") }
        assertTrue(
            "Expected fun stationeryTextFieldColors(...) in $stationeryPath",
            startIndex >= 0,
        )

        val endIndex =
            ((startIndex + 1) until codeLines.size)
                .firstOrNull { idx ->
                    val trimmed = codeLines[idx].trimStart()
                    trimmed.startsWith("@Composable") || trimmed.startsWith("fun ")
                } ?: codeLines.size
        val functionBody = codeLines.subList(startIndex, endIndex).joinToString("\n")

        assertTrue(
            "Expected stationeryTextFieldColors() to default containerColor to thingsNestedInputContainerColor():\n$functionBody",
            Regex("""containerColor\s*:\s*Color\s*=\s*thingsNestedInputContainerColor\s*\(\s*\)""")
                .containsMatchIn(functionBody),
        )
        assertTrue(
            "Expected stationeryTextFieldColors() to assign focusedContainerColor = containerColor:\n$functionBody",
            Regex("""focusedContainerColor\s*=\s*containerColor\b""").containsMatchIn(functionBody),
        )
        assertTrue(
            "Expected stationeryTextFieldColors() to assign unfocusedContainerColor = containerColor:\n$functionBody",
            Regex("""unfocusedContainerColor\s*=\s*containerColor\b""").containsMatchIn(functionBody),
        )
        assertTrue(
            "Expected stationeryTextFieldColors() not to hardcode surfaceContainerLow:\n$functionBody",
            !Regex("""\bsurfaceContainerLow\b""").containsMatchIn(functionBody),
        )
    }

    private fun extractBalancedCallArguments(
        codeLines: List<String>,
        startLine: Int,
        openParenIndex: Int,
    ): String {
        val out = StringBuilder()
        var depth = 0
        for (lineIdx in startLine until codeLines.size) {
            val line = codeLines[lineIdx]
            val startCol = if (lineIdx == startLine) openParenIndex else 0
            for (col in startCol until line.length) {
                val ch = line[col]
                if (ch == '(') {
                    depth++
                } else if (ch == ')') {
                    depth--
                }
                out.append(ch)
                if (depth == 0) {
                    return out.toString()
                }
            }
            out.append(' ')
        }
        return out.toString()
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

    private fun stripComments(lines: List<String>): List<String> {
        var inBlockComment = false
        return lines.map { rawLine ->
            val stripped = stripCommentsFromLine(rawLine, inBlockComment)
            inBlockComment = stripped.second
            stripped.first
        }
    }

    private fun stripCommentsFromLine(
        line: String,
        initiallyInBlockComment: Boolean,
    ): Pair<String, Boolean> {
        val out = StringBuilder(line.length)
        var i = 0
        var inBlock = initiallyInBlockComment
        while (i < line.length) {
            if (inBlock) {
                val endIdx = line.indexOf("*/", startIndex = i)
                if (endIdx == -1) {
                    return out.toString() to true
                }
                inBlock = false
                i = endIdx + 2
            } else if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '/') {
                break
            } else if (i + 1 < line.length && line[i] == '/' && line[i + 1] == '*') {
                inBlock = true
                i += 2
            } else {
                out.append(line[i])
                i++
            }
        }
        return out.toString() to inBlock
    }
}
