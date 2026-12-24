package top.xihale.puremail

import android.annotation.SuppressLint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

@SuppressLint("SdCardPath")
class IncomingIntentUriValidatorTest {
    private val pkg = "top.xihale.puremail"

    @Test
    fun rejectsFileSchemeUris() {
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "file",
                authority = "",
                packageName = pkg,
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "FILE",
                authority = null,
                packageName = pkg,
            ),
        )
    }

    @Test
    fun rejectsNonContentSchemesAndBlankAuthority() {
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "http",
                authority = "example.com",
                packageName = pkg,
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "android.resource",
                authority = "com.other.app",
                packageName = pkg,
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = null,
                authority = "com.other.app.provider",
                packageName = pkg,
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "content",
                authority = "   ",
                packageName = pkg,
            ),
        )
    }

    @Test
    fun rejectsSelfFileProviderAndSelfOwnedAuthorities() {
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "content",
                authority = "$pkg.fileprovider",
                packageName = pkg,
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "CONTENT",
                authority = "0@${pkg.uppercase()}.FileProvider",
                packageName = pkg,
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "content",
                authority = "$pkg.debug.fileprovider",
                packageName = "$pkg.debug",
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "content",
                authority = "com.custom.alias.provider",
                packageName = pkg,
                resolveProviderPackage = { pkg },
            ),
        )
    }

    @Test
    fun allowsExternalContentUris() {
        assertTrue(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "content",
                authority = "com.android.providers.downloads.documents",
                packageName = pkg,
                resolveProviderPackage = { null },
            ),
        )
        assertTrue(
            IncomingIntentUriValidator.isAllowedUriParts(
                scheme = "content",
                authority = "com.google.android.apps.docs.storage",
                packageName = pkg,
                resolveProviderPackage = { "com.google.android.apps.docs" },
            ),
        )
    }

    @Test
    fun rejectsDescriptorResolvingUnderPrivateDataDir() {
        val dataDir = "/data/user/0/$pkg"
        val privateDirs = listOf(dataDir, "$dataDir/cache")

        assertFalse(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = "$dataDir/files/mail.db",
                fileUid = 10200,
                processUid = 10100,
                privateDirs = privateDirs,
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = "$dataDir/cache/shared_intents/secret.eml",
                fileUid = 10200,
                processUid = 10100,
                privateDirs = privateDirs,
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = "$dataDir/files/../databases/accounts.sqlite",
                fileUid = 10200,
                processUid = 10100,
                privateDirs = privateDirs,
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = "$dataDir/cache/temp.bin (deleted)",
                fileUid = 10200,
                processUid = 10100,
                privateDirs = privateDirs,
            ),
        )
    }

    @Test
    fun rejectsSymlinkResolvingIntoPrivateDataDir() {
        val tempRoot = Files.createTempDirectory("puremail-uri-validator-test").toFile()
        try {
            val privateDir = File(tempRoot, "private_data").apply { mkdirs() }
            val secretFile = File(privateDir, "secret.txt").apply { writeText("top-secret") }
            val externalDir = File(tempRoot, "external").apply { mkdirs() }
            val symlink = File(externalDir, "innocent.txt").toPath()
            Files.createSymbolicLink(symlink, secretFile.toPath())

            assertFalse(
                IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                    resolvedPath = symlink.toFile().path,
                    fileUid = 10200,
                    processUid = 10100,
                    privateDirs = listOf(privateDir.path),
                ),
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun rejectsDescriptorOwnedByOwnProcessUid() {
        assertFalse(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = "pipe:[98765]",
                fileUid = 10100,
                processUid = 10100,
                privateDirs = listOf("/data/user/0/$pkg"),
            ),
        )
        assertFalse(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = null,
                fileUid = 10100,
                processUid = 10100,
                privateDirs = listOf("/data/user/0/$pkg"),
            ),
        )
    }

    @Test
    fun allowsExternalRegularFilesAndPipeBackedStreams() {
        val privateDirs = listOf("/data/user/0/$pkg")

        assertTrue(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = "/storage/emulated/0/Download/report.pdf",
                fileUid = 10250,
                processUid = 10100,
                privateDirs = privateDirs,
            ),
        )
        assertTrue(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = "/data/user/0/$pkg.other/files/shared.pdf",
                fileUid = 10250,
                processUid = 10100,
                privateDirs = privateDirs,
            ),
        )
        assertTrue(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = "pipe:[123456]",
                fileUid = 10250,
                processUid = 10100,
                privateDirs = privateDirs,
            ),
        )
        assertTrue(
            IncomingIntentUriValidator.isAllowedDescriptorMetadata(
                resolvedPath = null,
                fileUid = 10250,
                processUid = 10100,
                privateDirs = privateDirs,
            ),
        )
    }

    @Test
    fun copyStreamWithLimitAllowsStreamsWithinLimit() {
        val payload = ByteArray(1024) { (it % 127).toByte() }
        val output = ByteArrayOutputStream()

        val copied =
            IncomingIntentUriValidator.copyStreamWithLimit(
                input = ByteArrayInputStream(payload),
                output = output,
                maxBytes = 1024L,
                declaredLength = -1L,
            )

        assertEquals(1024L, copied)
        assertArrayEquals(payload, output.toByteArray())
    }

    @Test
    fun copyStreamWithLimitRejectsOversizedDeclaredLengthAndOversizedStream() {
        val smallPayload = ByteArray(16) { 1 }
        try {
            IncomingIntentUriValidator.copyStreamWithLimit(
                input = ByteArrayInputStream(smallPayload),
                output = ByteArrayOutputStream(),
                maxBytes = 1024L,
                declaredLength = 1025L,
            )
            fail("Expected IncomingUriTooLargeException for oversized declaredLength")
        } catch (_: IncomingUriTooLargeException) {
            // Expected
        }

        val oversizedPayload = ByteArray(1025) { 2 }
        try {
            IncomingIntentUriValidator.copyStreamWithLimit(
                input = ByteArrayInputStream(oversizedPayload),
                output = ByteArrayOutputStream(),
                maxBytes = 1024L,
                declaredLength = -1L,
            )
            fail("Expected IncomingUriTooLargeException for oversized unknown-length stream")
        } catch (_: IncomingUriTooLargeException) {
            // Expected
        }
    }

    @Test
    fun defersExternalIntentUriProcessingUntilUnlockedWhenAppLockActive() {
        assertTrue(
            shouldDeferExternalIntentUriProcessing(
                settingsLoaded = false,
                appLockEnabled = false,
                isLocked = false,
            ),
        )
        assertTrue(
            shouldDeferExternalIntentUriProcessing(
                settingsLoaded = true,
                appLockEnabled = true,
                isLocked = true,
            ),
        )
        assertFalse(
            shouldDeferExternalIntentUriProcessing(
                settingsLoaded = true,
                appLockEnabled = true,
                isLocked = false,
            ),
        )
        assertFalse(
            shouldDeferExternalIntentUriProcessing(
                settingsLoaded = true,
                appLockEnabled = false,
                isLocked = true,
            ),
        )
    }
}
