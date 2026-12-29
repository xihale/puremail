package top.xihale.puremail.ui.components

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Static source guardrails enforcing `DESIGN.md` §1 & §4 paper-on-tray surface and border rules:
 * - Feature screens must not reference `surfaceContainerLowest` directly (it resolves to `#000000`
 *   in Pure Dark mode); use shared theme-aware helpers in `EditorialStationery.kt` instead.
 * - Feature screens must not apply raw `BorderStroke(1.dp, ...)` on cards; use `StationeryPaperCard`
 *   or `thingsPaperBorder()` instead.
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
        val cardCallRegex =
            Regex("""\b(?:Card|OutlinedCard|ElevatedCard|StationeryPaperCard)\s*\(""")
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
                    if (cardCallRegex.containsMatchIn(codeLine)) {
                        val windowEnd = minOf(codeLines.size, index + 12)
                        val windowText = codeLines.subList(index, windowEnd).joinToString(" ")
                        if (oneDpBorderRegex.containsMatchIn(windowText)) {
                            violations += "$relativePath:${index + 1}: card call uses raw 1.dp BorderStroke"
                        }
                    }
                }
            }

        assertTrue(
            "Found raw BorderStroke(1.dp, ...) on cards in feature screens; use StationeryPaperCard " +
                "and thingsPaperBorder() instead:\n" +
                violations.joinToString(separator = "\n"),
            violations.isEmpty(),
        )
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
