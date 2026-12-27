package top.xihale.puremail.ui.components

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class StationeryDialogGuardrailTest {
    @Test
    fun productionCodeDoesNotCallRawAlertDialogOutsideEditorialStationery() {
        val mainSourceRoot = resolveMainSourceRoot()
        val allowedPath = "top/xihale/puremail/ui/components/EditorialStationery.kt"
        val allowedFile = File(mainSourceRoot, allowedPath)
        assertTrue(
            "Expected EditorialStationery.kt at ${allowedFile.path}",
            allowedFile.isFile,
        )

        val alertDialogCallRegex = Regex("""(?<!\w)AlertDialog\s*\(""")
        assertTrue(
            "Expected EditorialStationery.kt to wrap raw AlertDialog(",
            alertDialogCallRegex.containsMatchIn(allowedFile.readText()),
        )

        val violations = mutableListOf<String>()
        mainSourceRoot
            .walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relativePath = file.relativeTo(mainSourceRoot).invariantSeparatorsPath
                if (relativePath == allowedPath) return@forEach

                var inBlockComment = false
                file.readLines().forEachIndexed { index, rawLine ->
                    val codeOnly = stripCommentsFromLine(rawLine, inBlockComment)
                    inBlockComment = codeOnly.second
                    if (alertDialogCallRegex.containsMatchIn(codeOnly.first)) {
                        violations += "$relativePath:${index + 1}: ${rawLine.trim()}"
                    }
                }
            }

        assertTrue(
            "Found raw AlertDialog( calls outside $allowedPath; use StationeryDialog or ConfirmDialog instead:\n" +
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
