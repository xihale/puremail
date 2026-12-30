package top.xihale.puremail.data.backup

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.AccountConfig
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.MailCoreGateway
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerConfig
import top.xihale.puremail.core.ServerEndpoint
import top.xihale.puremail.data.AccountIdentity
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.SwipeAction
import top.xihale.puremail.data.ThemePreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.data.UserSettings
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class BackupManagerTest {
    @Test
    fun `BackupCrypto encrypts with OMBAK1 header, round-trips, and zeroizes passphrase`() {
        val payload = """{"hello":"openmailbox","count":42}""".toByteArray(Charsets.UTF_8)
        val pass1 = "correct-horse-battery-staple".toCharArray()
        val pass2 = "correct-horse-battery-staple".toCharArray()

        val encrypted1 = BackupCrypto.encrypt(payload, pass1)
        val encrypted2 = BackupCrypto.encrypt(payload, pass2)

        // Passphrase arrays must be zeroized
        assertTrue(pass1.all { it == '\u0000' })
        assertTrue(pass2.all { it == '\u0000' })

        // Magic header check & random salt/IV non-determinism
        assertEquals("OMBAK1", String(encrypted1.copyOfRange(0, 6), Charsets.US_ASCII))
        assertFalse(encrypted1.contentEquals(encrypted2))

        val decryptPass = "correct-horse-battery-staple".toCharArray()
        val decrypted = BackupCrypto.decrypt(encrypted1, decryptPass)
        assertTrue(decryptPass.all { it == '\u0000' })
        assertArrayEquals(payload, decrypted)
    }

    @Test
    fun `BackupCrypto throws typed exceptions on wrong passphrase, corrupt file, and empty passphrase`() {
        val payload = "secret-backup-json".toByteArray(Charsets.UTF_8)
        val encrypted = BackupCrypto.encrypt(payload, "right-pass".toCharArray())

        // Wrong passphrase
        try {
            BackupCrypto.decrypt(encrypted, "wrong-pass".toCharArray())
            fail("Expected InvalidPassphrase")
        } catch (_: BackupCryptoException.InvalidPassphrase) {
            // expected
        }

        // Tampered header (AAD check)
        val tampered = encrypted.copyOf()
        tampered[10] = (tampered[10].toInt() xor 0xFF).toByte()
        try {
            BackupCrypto.decrypt(tampered, "right-pass".toCharArray())
            fail("Expected InvalidPassphrase on tampered header")
        } catch (_: BackupCryptoException.InvalidPassphrase) {
            // expected
        }

        // Bad magic
        try {
            BackupCrypto.decrypt("NOTBAK1234567890123456789012345678901234567890123456".toByteArray(), "pass".toCharArray())
            fail("Expected CorruptFile on bad magic")
        } catch (_: BackupCryptoException.CorruptFile) {
            // expected
        }

        // Empty passphrase
        try {
            BackupCrypto.encrypt(payload, CharArray(0))
            fail("Expected EmptyPassphrase")
        } catch (_: BackupCryptoException.EmptyPassphrase) {
            // expected
        }
    }

    @Test
    fun `export, preview, and cross-device import remaps UUIDs, seals secrets, and reports OAuth re-auth`() =
        runTest {
            // --- Source device (seeded with acc-1 PASSWORD + acc-2 GOOGLE OAuth) ---
            val srcGateway = FakeMailCoreGateway(seedSampleData = true)
            val srcSecrets =
                InMemorySecretStore(
                    mapOf(
                        "acc-1" to "imap-secret-1",
                        "acc-1-smtp" to "smtp-secret-1",
                        "acc-2" to "oauth-refresh-token-never-exported",
                    ),
                )
            val identity = AccountIdentity(id = "id-1", name = "Alex Alias", email = "alias@openmailbox.dev")
            val srcSettings =
                InMemorySettingsRepository(
                    UserSettings(
                        themePreference = ThemePreference.DARK,
                        pureDark = true,
                        swipeLeft = SwipeAction.DELETE,
                        defaultAccountId = "acc-1",
                        signatures = mapOf("acc-1" to "Best, Alex", "acc-2" to "Work Sig"),
                        accountNames = mapOf("acc-1" to "Personal Box"),
                        identities = mapOf("acc-1" to listOf(identity)),
                        silencedAccountIds = setOf("acc-1"),
                        accountOrder = listOf("acc-2", "acc-1"),
                    ),
                )
            val srcRepo = MailRepository(srcGateway, srcSecrets, srcSettings, UndoManager(backgroundScope), backgroundScope)
            srcRepo.boot()
            runCurrent()

            val srcManager = BackupManager(srcRepo, srcSettings, srcSecrets, clock = { 1_765_900_000_000L })
            val backupBytes =
                ByteArrayOutputStream().use { out ->
                    srcManager.exportBackup(out, "my-strong-passphrase", includeCredentials = true)
                    out.toByteArray()
                }

            // --- Fresh target device ---
            val dstGateway = FakeMailCoreGateway(seedSampleData = false)
            val dstSecrets = InMemorySecretStore()
            val dstSettings = InMemorySettingsRepository()
            val dstRepo = MailRepository(dstGateway, dstSecrets, dstSettings, UndoManager(backgroundScope), backgroundScope)
            dstRepo.boot()
            runCurrent()

            val dstManager = BackupManager(dstRepo, dstSettings, dstSecrets)

            // Preview check
            val archive = dstManager.decryptArchive(ByteArrayInputStream(backupBytes), "my-strong-passphrase")
            val preview = dstManager.buildPreview(archive)
            assertEquals(1_765_900_000_000L, preview.exportedAtEpochMs)
            assertEquals(2, preview.accountCount)
            assertEquals(1, preview.oauthAccountCount)
            assertTrue(preview.includesCredentials)

            // Import check
            val result =
                dstManager.importBackup(
                    inputStream = ByteArrayInputStream(backupBytes),
                    passphrase = "my-strong-passphrase",
                    conflictPolicy = ConflictPolicy.OVERWRITE,
                )
            runCurrent()

            assertEquals(1, result.importedCount)
            assertEquals(0, result.skippedCount)
            assertEquals(listOf("alex.mercer@soluce.io"), result.oauthHints.map { it.email })
            assertEquals(Authentication.GOOGLE, result.oauthHints.single().authentication)
            assertTrue(result.errors.isEmpty())

            // Newly minted UUID != old "acc-1"
            val restoredAcc = dstRepo.accounts.value.single()
            assertEquals("alex@openmailbox.dev", restoredAcc.email)
            assertNotEquals("acc-1", restoredAcc.id)
            assertEquals(0xFF109BE6L, restoredAcc.color)

            // Re-sealed secrets under new UUID
            assertEquals("imap-secret-1", dstSecrets.getAccountSecret(restoredAcc.id))
            assertEquals("smtp-secret-1", dstSecrets.getSmtpSecret(restoredAcc.id))

            // Remapped UserSettings
            val restoredSettings = dstSettings.settings.value
            assertEquals(ThemePreference.DARK, restoredSettings.themePreference)
            assertTrue(restoredSettings.pureDark)
            assertEquals(SwipeAction.DELETE, restoredSettings.swipeLeft)
            assertEquals(restoredAcc.id, restoredSettings.defaultAccountId)
            assertEquals("Best, Alex", restoredSettings.signatures[restoredAcc.id])
            assertFalse("acc-1" in restoredSettings.signatures)
            assertEquals("Personal Box", restoredSettings.accountNames[restoredAcc.id])
            val restoredPrimary =
                restoredSettings.resolvePrimaryIdentity(
                    accountId = restoredAcc.id,
                    accountEmail = restoredAcc.email,
                    accountDisplayName = restoredAcc.displayName,
                )
            assertTrue(restoredPrimary.isPrimary)
            assertEquals("Best, Alex", restoredPrimary.signature)
            assertEquals(listOf(identity), restoredSettings.resolveAliasIdentities(restoredAcc.id, restoredAcc.email))
            assertEquals(setOf(restoredAcc.id), restoredSettings.silencedAccountIds)
            assertEquals(listOf(restoredAcc.id), restoredSettings.accountOrder)
        }

    @Test
    fun `buildPreview reports includesCredentials false when exported without credentials`() =
        runTest {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val secrets = InMemorySecretStore(mapOf("acc-1" to "top-secret"))
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, secrets, settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            runCurrent()

            val manager = BackupManager(repo, settings, secrets)
            val bytes =
                ByteArrayOutputStream().use { out ->
                    manager.exportBackup(out, "pass123", includeCredentials = false)
                    out.toByteArray()
                }

            val archive = manager.decryptArchive(ByteArrayInputStream(bytes), "pass123")
            val preview = manager.buildPreview(archive)
            assertFalse(preview.includesCredentials)
        }

    @Test
    fun `ConflictPolicy SKIP, OVERWRITE, and MERGE behave as specified`() =
        runTest {
            // Create a backup with 2 password accounts: existing@example.com and new@example.com
            val srcGateway = FakeMailCoreGateway(seedSampleData = false)
            val srcSecrets = InMemorySecretStore()
            val srcSettings = InMemorySettingsRepository()
            val srcRepo = MailRepository(srcGateway, srcSecrets, srcSettings, UndoManager(backgroundScope), backgroundScope)
            srcRepo.boot()

            val srcExisting =
                srcRepo.addAccount(
                    config =
                        AccountConfig(
                            email = "existing@example.com",
                            displayName = "Backup Existing Name",
                            username = "existing@example.com",
                            imap = ServerEndpoint("imap.backup.example.com", 993, Security.TLS),
                            smtp = ServerEndpoint("smtp.backup.example.com", 465, Security.TLS),
                        ),
                    secret = "backup-pass-1",
                )
            srcRepo.setAccountColor(srcExisting.id, 0xFFAA00FFL)

            val srcNew =
                srcRepo.addAccount(
                    config =
                        AccountConfig(
                            email = "new@example.com",
                            displayName = "New Account",
                            username = "new@example.com",
                            imap = ServerEndpoint("imap.new.example.com", 993, Security.TLS),
                            smtp = ServerEndpoint("smtp.new.example.com", 465, Security.TLS),
                        ),
                    secret = "backup-pass-2",
                )
            srcSettings.update {
                it.copy(
                    themePreference = ThemePreference.LIGHT,
                    signatures =
                        mapOf(
                            srcExisting.id to "Backup Existing Sig",
                            srcNew.id to "Backup New Sig",
                        ),
                )
            }
            runCurrent()

            val backupBytes =
                ByteArrayOutputStream().use { out ->
                    BackupManager(srcRepo, srcSettings, srcSecrets).exportBackup(out, "policy-pass", includeCredentials = true)
                    out.toByteArray()
                }

            // Helper to spin up a target device that already has existing@example.com with local settings
            suspend fun createTargetDevice(): Triple<MailRepository, InMemorySettingsRepository, InMemorySecretStore> {
                val gw = FakeMailCoreGateway(seedSampleData = false)
                val sec = InMemorySecretStore()
                val set = InMemorySettingsRepository(UserSettings(themePreference = ThemePreference.DARK))
                val repo = MailRepository(gw, sec, set, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                val localExisting =
                    repo.addAccount(
                        config =
                            AccountConfig(
                                email = "existing@example.com",
                                displayName = "Local Name",
                                username = "existing@example.com",
                                imap = ServerEndpoint("imap.local.example.com", 993, Security.TLS),
                                smtp = ServerEndpoint("smtp.local.example.com", 465, Security.TLS),
                            ),
                        secret = "local-pass",
                    )
                set.setSignature(localExisting.id, "Local Sig")
                runCurrent()
                return Triple(repo, set, sec)
            }

            // 1) SKIP
            run {
                val (repo, settings, secrets) = createTargetDevice()
                val existingId =
                    repo.accounts.value
                        .single()
                        .id
                val res =
                    BackupManager(repo, settings, secrets).importBackup(
                        ByteArrayInputStream(backupBytes),
                        "policy-pass",
                        ConflictPolicy.SKIP,
                    )
                assertEquals(1, res.importedCount)
                assertEquals(1, res.skippedCount)
                assertEquals(0, res.updatedCount)

                val existing = repo.accounts.value.first { it.email == "existing@example.com" }
                val added = repo.accounts.value.first { it.email == "new@example.com" }
                assertEquals("Local Name", existing.displayName)
                assertEquals("imap.local.example.com", existing.imap.host)
                assertEquals("local-pass", secrets.getAccountSecret(existingId))
                assertEquals("Local Sig", settings.settings.value.signatures[existingId])
                assertEquals("Backup New Sig", settings.settings.value.signatures[added.id])
                assertEquals(ThemePreference.DARK, settings.settings.value.themePreference)
            }

            // 2) OVERWRITE
            run {
                val (repo, settings, secrets) = createTargetDevice()
                val existingId =
                    repo.accounts.value
                        .single()
                        .id
                val res =
                    BackupManager(repo, settings, secrets).importBackup(
                        ByteArrayInputStream(backupBytes),
                        "policy-pass",
                        ConflictPolicy.OVERWRITE,
                    )
                assertEquals(1, res.importedCount)
                assertEquals(1, res.updatedCount)
                assertEquals(0, res.skippedCount)

                val existing = repo.accounts.value.first { it.email == "existing@example.com" }
                assertEquals("Backup Existing Name", existing.displayName)
                assertEquals("imap.backup.example.com", existing.imap.host)
                assertEquals(0xFFAA00FFL, existing.color)
                assertEquals("backup-pass-1", secrets.getAccountSecret(existingId))
                assertEquals("Backup Existing Sig", settings.settings.value.signatures[existingId])
                assertEquals(ThemePreference.LIGHT, settings.settings.value.themePreference)
            }

            // 3) MERGE
            run {
                val (repo, settings, secrets) = createTargetDevice()
                val existingId =
                    repo.accounts.value
                        .single()
                        .id
                val res =
                    BackupManager(repo, settings, secrets).importBackup(
                        ByteArrayInputStream(backupBytes),
                        "policy-pass",
                        ConflictPolicy.MERGE,
                    )
                assertEquals(1, res.importedCount)
                assertEquals(1, res.skippedCount)
                assertEquals(0, res.updatedCount)

                val existing = repo.accounts.value.first { it.email == "existing@example.com" }
                val added = repo.accounts.value.first { it.email == "new@example.com" }
                assertNotNull(added)
                // Existing account config & local signature kept
                assertEquals("Local Name", existing.displayName)
                assertEquals("local-pass", secrets.getAccountSecret(existingId))
                assertEquals("Local Sig", settings.settings.value.signatures[existingId])
                // New account signature merged in
                assertEquals("Backup New Sig", settings.settings.value.signatures[added.id])
            }
        }

    @Test
    fun `BackupCrypto gzipDecompress rejects decompressed payloads exceeding maxBytes`() {
        val largePlaintext = ByteArray(4096) { 'A'.code.toByte() }
        val compressed =
            ByteArrayOutputStream().use { out ->
                java.util.zip
                    .GZIPOutputStream(out)
                    .use { it.write(largePlaintext) }
                out.toByteArray()
            }

        val thrown =
            runCatching {
                BackupCrypto.gzipDecompress(compressed, maxBytes = 1024)
            }.exceptionOrNull()
        assertTrue(thrown is BackupCryptoException.CorruptFile)
    }

    @Test
    fun `importBackup preserves device-local setupGuideCompleted and permission choices`() =
        runTest {
            val srcGateway = FakeMailCoreGateway(seedSampleData = false)
            val srcSecrets = InMemorySecretStore()
            val srcSettings =
                InMemorySettingsRepository(
                    UserSettings(
                        setupGuideCompleted = false,
                        notificationsEnabled = true,
                        backgroundSyncEnabled = true,
                        backgroundSyncIntervalMinutes = 30,
                    ),
                )
            val srcRepo = MailRepository(srcGateway, srcSecrets, srcSettings, UndoManager(backgroundScope), backgroundScope)
            srcRepo.boot()
            srcRepo.addAccount(
                config =
                    AccountConfig(
                        email = "restore@example.com",
                        displayName = "Restore",
                        username = "restore@example.com",
                        imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                        smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                    ),
                secret = "secret-1",
            )
            runCurrent()

            val backupBytes =
                ByteArrayOutputStream().use { out ->
                    BackupManager(srcRepo, srcSettings, srcSecrets).exportBackup(out, "pass", includeCredentials = true)
                    out.toByteArray()
                }

            // MERGE preserves completed guide and user's fresh device-local choices
            val mergeSettings =
                InMemorySettingsRepository(
                    UserSettings(
                        setupGuideCompleted = true,
                        notificationsEnabled = false,
                        backgroundSyncEnabled = false,
                        backgroundSyncIntervalMinutes = 10,
                    ),
                )
            val mergeRepo =
                MailRepository(
                    FakeMailCoreGateway(seedSampleData = false),
                    InMemorySecretStore(),
                    mergeSettings,
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            mergeRepo.boot()
            runCurrent()
            BackupManager(mergeRepo, mergeSettings, InMemorySecretStore()).importBackup(
                ByteArrayInputStream(backupBytes),
                "pass",
                ConflictPolicy.MERGE,
            )
            assertTrue(mergeSettings.settings.value.setupGuideCompleted)
            assertFalse(mergeSettings.settings.value.notificationsEnabled)
            assertFalse(mergeSettings.settings.value.backgroundSyncEnabled)
            assertEquals(10, mergeSettings.settings.value.backgroundSyncIntervalMinutes)

            // OVERWRITE also never resets setupGuideCompleted back to false
            val overwriteSettings = InMemorySettingsRepository(UserSettings(setupGuideCompleted = true))
            val overwriteRepo =
                MailRepository(
                    FakeMailCoreGateway(seedSampleData = false),
                    InMemorySecretStore(),
                    overwriteSettings,
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            overwriteRepo.boot()
            runCurrent()
            BackupManager(overwriteRepo, overwriteSettings, InMemorySecretStore()).importBackup(
                ByteArrayInputStream(backupBytes),
                "pass",
                ConflictPolicy.OVERWRITE,
            )
            assertTrue(overwriteSettings.settings.value.setupGuideCompleted)
        }

    @Test
    fun `decryptArchive can be previewed and imported directly with single final refresh`() =
        runTest {
            val srcGateway = FakeMailCoreGateway(seedSampleData = false)
            val srcSecrets = InMemorySecretStore()
            val srcSettings = InMemorySettingsRepository()
            val srcRepo = MailRepository(srcGateway, srcSecrets, srcSettings, UndoManager(backgroundScope), backgroundScope)
            srcRepo.boot()
            repeat(5) { idx ->
                srcRepo.addAccount(
                    config =
                        AccountConfig(
                            email = "user$idx@example.com",
                            displayName = "User $idx",
                            username = "user$idx@example.com",
                            imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                            smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                        ),
                    secret = "secret-$idx",
                )
            }
            runCurrent()

            val backupBytes =
                ByteArrayOutputStream().use { out ->
                    BackupManager(srcRepo, srcSettings, srcSecrets).exportBackup(out, "batch-pass", includeCredentials = true)
                    out.toByteArray()
                }

            val dstGateway = FakeMailCoreGateway(seedSampleData = false)
            val dstSecrets = InMemorySecretStore()
            val dstSettings = InMemorySettingsRepository()
            val dstRepo = MailRepository(dstGateway, dstSecrets, dstSettings, UndoManager(backgroundScope), backgroundScope)
            dstRepo.boot()
            runCurrent()

            val dstManager = BackupManager(dstRepo, dstSettings, dstSecrets)
            val archive = dstManager.decryptArchive(ByteArrayInputStream(backupBytes), "batch-pass")
            val preview = dstManager.buildPreview(archive)
            assertEquals(5, preview.accountCount)
            assertEquals(0, preview.oauthAccountCount)
            assertTrue(preview.includesCredentials)

            val result = dstManager.importBackup(archive, ConflictPolicy.OVERWRITE)
            runCurrent()

            assertEquals(5, result.importedCount)
            assertEquals(0, result.skippedCount)
            assertTrue(result.errors.isEmpty())
            assertEquals(5, dstRepo.accounts.value.size)
            repeat(5) { idx ->
                val account = dstRepo.accounts.value.first { it.email == "user$idx@example.com" }
                assertEquals("secret-$idx", dstSecrets.getAccountSecret(account.id))
            }
        }

    @Test
    fun `importBackup returns structured localized error when credentials are missing`() =
        runTest {
            val srcGateway = FakeMailCoreGateway(seedSampleData = false)
            val srcSecrets = InMemorySecretStore()
            val srcSettings = InMemorySettingsRepository()
            val srcRepo = MailRepository(srcGateway, srcSecrets, srcSettings, UndoManager(backgroundScope), backgroundScope)
            srcRepo.boot()
            srcRepo.addAccount(
                config =
                    AccountConfig(
                        email = "nocred@example.com",
                        displayName = "No Cred",
                        username = "nocred@example.com",
                        imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
                        smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
                    ),
                secret = "secret-pass",
            )
            runCurrent()

            val backupBytes =
                ByteArrayOutputStream().use { out ->
                    BackupManager(srcRepo, srcSettings, srcSecrets).exportBackup(out, "pass", includeCredentials = false)
                    out.toByteArray()
                }

            val dstSettings = InMemorySettingsRepository()
            val dstRepo =
                MailRepository(
                    FakeMailCoreGateway(seedSampleData = false),
                    InMemorySecretStore(),
                    dstSettings,
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            dstRepo.boot()
            runCurrent()

            val result =
                BackupManager(dstRepo, dstSettings, InMemorySecretStore()).importBackup(
                    ByteArrayInputStream(backupBytes),
                    "pass",
                    ConflictPolicy.MERGE,
                )

            assertEquals(0, result.importedCount)
            assertEquals(1, result.skippedCount)
            assertEquals(1, result.errors.size)
            assertEquals("nocred@example.com", result.errors.single().email)
            assertEquals(
                R.string.backup_restore_error_missing_credentials,
                result.errors
                    .single()
                    .error.messageRes,
            )
        }

    @Test
    fun `restoreSettings preserves device-local appLockEnabled across OVERWRITE, MERGE, and SKIP`() =
        runTest {
            val lockedSrcSettings = InMemorySettingsRepository(UserSettings(appLockEnabled = true))
            val lockedSrcRepo =
                MailRepository(
                    FakeMailCoreGateway(seedSampleData = false),
                    InMemorySecretStore(),
                    lockedSrcSettings,
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            lockedSrcRepo.boot()
            runCurrent()
            val lockedBackupBytes =
                ByteArrayOutputStream().use { out ->
                    BackupManager(lockedSrcRepo, lockedSrcSettings, InMemorySecretStore()).exportBackup(
                        out,
                        "pass",
                        includeCredentials = false,
                    )
                    out.toByteArray()
                }

            val unlockedSrcSettings = InMemorySettingsRepository(UserSettings(appLockEnabled = false))
            val unlockedSrcRepo =
                MailRepository(
                    FakeMailCoreGateway(seedSampleData = false),
                    InMemorySecretStore(),
                    unlockedSrcSettings,
                    UndoManager(backgroundScope),
                    backgroundScope,
                )
            unlockedSrcRepo.boot()
            runCurrent()
            val unlockedBackupBytes =
                ByteArrayOutputStream().use { out ->
                    BackupManager(unlockedSrcRepo, unlockedSrcSettings, InMemorySecretStore()).exportBackup(
                        out,
                        "pass",
                        includeCredentials = false,
                    )
                    out.toByteArray()
                }

            // Restoring a locked backup onto an unlocked device never enables appLockEnabled
            for (policy in listOf(ConflictPolicy.OVERWRITE, ConflictPolicy.MERGE, ConflictPolicy.SKIP)) {
                val dstSettings = InMemorySettingsRepository(UserSettings(appLockEnabled = false))
                val dstRepo =
                    MailRepository(
                        FakeMailCoreGateway(seedSampleData = false),
                        InMemorySecretStore(),
                        dstSettings,
                        UndoManager(backgroundScope),
                        backgroundScope,
                    )
                dstRepo.boot()
                runCurrent()
                BackupManager(dstRepo, dstSettings, InMemorySecretStore()).importBackup(
                    ByteArrayInputStream(lockedBackupBytes),
                    "pass",
                    policy,
                )
                assertFalse("Policy $policy must not enable appLockEnabled on unlocked device", dstSettings.settings.value.appLockEnabled)
            }

            // Restoring an unlocked backup onto a locked device preserves local appLockEnabled = true
            for (policy in listOf(ConflictPolicy.OVERWRITE, ConflictPolicy.MERGE, ConflictPolicy.SKIP)) {
                val dstSettings = InMemorySettingsRepository(UserSettings(appLockEnabled = true))
                val dstRepo =
                    MailRepository(
                        FakeMailCoreGateway(seedSampleData = false),
                        InMemorySecretStore(),
                        dstSettings,
                        UndoManager(backgroundScope),
                        backgroundScope,
                    )
                dstRepo.boot()
                runCurrent()
                BackupManager(dstRepo, dstSettings, InMemorySecretStore()).importBackup(
                    ByteArrayInputStream(unlockedBackupBytes),
                    "pass",
                    policy,
                )
                assertTrue("Policy $policy must preserve local appLockEnabled = true", dstSettings.settings.value.appLockEnabled)
            }
        }

    @Test
    fun `per-identity Reply-To, formatted signature, placement, and reply toggle round-trip across backup`() =
        runTest {
            val srcGateway = FakeMailCoreGateway(seedSampleData = true)
            val srcSecrets = InMemorySecretStore(mapOf("acc-1" to "pw-1"))
            val primaryIdentity =
                AccountIdentity(
                    id = AccountIdentity.primaryId("acc-1"),
                    name = "Alex Rivera",
                    email = "alex@openmailbox.dev",
                    replyTo = "alex-replies@openmailbox.dev",
                    signature = "**Alex Rivera**\n[studio.io](https://studio.io)",
                    signaturePlacement = top.xihale.puremail.data.SignaturePlacement.BELOW_QUOTE,
                    includeSignatureOnReplies = false,
                    isPrimary = true,
                )
            val pressAlias =
                AccountIdentity(
                    id = "alias-press",
                    name = "Press Desk",
                    email = "press@openmailbox.dev",
                    replyTo = "media-team@openmailbox.dev",
                    signature = "*Press Inquiries*",
                    signaturePlacement = top.xihale.puremail.data.SignaturePlacement.ABOVE_QUOTE,
                    includeSignatureOnReplies = true,
                    isPrimary = false,
                )
            val srcSettings =
                InMemorySettingsRepository(
                    UserSettings(
                        identities = mapOf("acc-1" to listOf(primaryIdentity, pressAlias)),
                    ),
                )
            val srcRepo = MailRepository(srcGateway, srcSecrets, srcSettings, UndoManager(backgroundScope), backgroundScope)
            srcRepo.boot()
            runCurrent()

            val backupBytes =
                ByteArrayOutputStream().use { out ->
                    BackupManager(srcRepo, srcSettings, srcSecrets).exportBackup(
                        out,
                        "passphrase",
                        includeCredentials = true,
                    )
                    out.toByteArray()
                }

            val dstGateway = FakeMailCoreGateway(seedSampleData = false)
            val dstSecrets = InMemorySecretStore()
            val dstSettings = InMemorySettingsRepository()
            val dstRepo = MailRepository(dstGateway, dstSecrets, dstSettings, UndoManager(backgroundScope), backgroundScope)
            dstRepo.boot()
            runCurrent()

            BackupManager(dstRepo, dstSettings, dstSecrets).importBackup(
                ByteArrayInputStream(backupBytes),
                "passphrase",
                ConflictPolicy.OVERWRITE,
            )

            val restoredAcc = dstRepo.accounts.value.first { it.email == "alex@openmailbox.dev" }
            val restoredPrimary =
                dstSettings.settings.value.resolvePrimaryIdentity(
                    restoredAcc.id,
                    restoredAcc.email,
                    restoredAcc.displayName,
                )
            assertEquals("alex-replies@openmailbox.dev", restoredPrimary.replyTo)
            assertEquals("**Alex Rivera**\n[studio.io](https://studio.io)", restoredPrimary.signature)
            assertEquals(top.xihale.puremail.data.SignaturePlacement.BELOW_QUOTE, restoredPrimary.signaturePlacement)
            assertFalse(restoredPrimary.includeSignatureOnReplies)

            val restoredAliases = dstSettings.settings.value.resolveAliasIdentities(restoredAcc.id, restoredAcc.email)
            assertEquals(1, restoredAliases.size)
            assertEquals("media-team@openmailbox.dev", restoredAliases.single().replyTo)
            assertEquals("*Press Inquiries*", restoredAliases.single().signature)
            assertEquals(top.xihale.puremail.data.SignaturePlacement.ABOVE_QUOTE, restoredAliases.single().signaturePlacement)
            assertTrue(restoredAliases.single().includeSignatureOnReplies)
        }

    @Test
    fun `existing OAuth account handles SKIP, MERGE, and OVERWRITE without calling updateServers`() =
        runTest {
            val oauthBackup =
                AccountBackup(
                    email = "alex.mercer@soluce.io",
                    displayName = "Backup Work Name",
                    username = "alex.mercer@soluce.io",
                    imap = ServerEndpointBackup("imap.backup.soluce.io", 993, Security.TLS),
                    smtp = ServerEndpointBackup("smtp.backup.soluce.io", 587, Security.START_TLS),
                    color = 0xFFCC3300L,
                    authentication = Authentication.GOOGLE,
                )
            val archive =
                BackupArchive(
                    schemaVersion = BackupArchive.CURRENT_SCHEMA_VERSION,
                    exportedAtEpochMs = 1_765_900_000_000L,
                    settings = UserSettings(),
                    accounts = listOf(oauthBackup),
                )

            // SKIP and MERGE keep local OAuth displayName and color without emitting OAuth hints
            for (policy in listOf(ConflictPolicy.SKIP, ConflictPolicy.MERGE)) {
                val baseGateway = FakeMailCoreGateway(seedSampleData = true)
                var updateServersCalls = 0
                val gateway =
                    object : MailCoreGateway by baseGateway {
                        override suspend fun updateServers(
                            accountId: String,
                            servers: ServerConfig,
                            secret: String?,
                            smtpSecret: String?,
                        ) {
                            updateServersCalls++
                            baseGateway.updateServers(accountId, servers, secret, smtpSecret)
                        }
                    }
                val secrets = InMemorySecretStore()
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, secrets, settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                runCurrent()

                val res = BackupManager(repo, settings, secrets).importBackup(archive, policy)

                assertEquals(0, res.importedCount)
                assertEquals(0, res.updatedCount)
                assertEquals(1, res.skippedCount)
                assertTrue(res.oauthHints.isEmpty())
                assertTrue(res.errors.isEmpty())
                assertEquals(0, updateServersCalls)

                val existingOAuth = repo.accounts.value.first { it.email == "alex.mercer@soluce.io" }
                assertEquals("Alex (Work)", existingOAuth.displayName)
                assertEquals(0xFF2E7D32L, existingOAuth.color)
            }

            // OVERWRITE updates OAuth displayName and color without calling updateServers
            run {
                val baseGateway = FakeMailCoreGateway(seedSampleData = true)
                var updateServersCalls = 0
                val gateway =
                    object : MailCoreGateway by baseGateway {
                        override suspend fun updateServers(
                            accountId: String,
                            servers: ServerConfig,
                            secret: String?,
                            smtpSecret: String?,
                        ) {
                            updateServersCalls++
                            baseGateway.updateServers(accountId, servers, secret, smtpSecret)
                        }
                    }
                val secrets = InMemorySecretStore()
                val settings = InMemorySettingsRepository()
                val repo = MailRepository(gateway, secrets, settings, UndoManager(backgroundScope), backgroundScope)
                repo.boot()
                runCurrent()

                val res = BackupManager(repo, settings, secrets).importBackup(archive, ConflictPolicy.OVERWRITE)

                assertEquals(0, res.importedCount)
                assertEquals(1, res.updatedCount)
                assertEquals(0, res.skippedCount)
                assertTrue(res.oauthHints.isEmpty())
                assertTrue(res.errors.isEmpty())
                assertEquals(0, updateServersCalls)

                val updatedOAuth = repo.accounts.value.first { it.email == "alex.mercer@soluce.io" }
                assertEquals("Backup Work Name", updatedOAuth.displayName)
                assertEquals(0xFFCC3300L, updatedOAuth.color)
                assertEquals("imap.soluce.io", updatedOAuth.imap.host)
            }
        }

    @Test
    fun `OVERWRITE failure maps distinct fallback errors for OAuth and password accounts`() =
        runTest {
            val passwordBackup =
                AccountBackup(
                    email = "alex@openmailbox.dev",
                    displayName = "Updated Personal",
                    username = "alex@openmailbox.dev",
                    imap = ServerEndpointBackup("imap.updated.openmailbox.dev", 993, Security.TLS),
                    smtp = ServerEndpointBackup("smtp.updated.openmailbox.dev", 465, Security.TLS),
                    color = 0xFF9900FFL,
                    authentication = Authentication.PASSWORD,
                    password = "updated-password",
                )
            val oauthBackup =
                AccountBackup(
                    email = "alex.mercer@soluce.io",
                    displayName = "Updated Work",
                    username = "alex.mercer@soluce.io",
                    imap = ServerEndpointBackup("imap.soluce.io", 993, Security.TLS),
                    smtp = ServerEndpointBackup("smtp.soluce.io", 587, Security.START_TLS),
                    color = 0xFF00AA88L,
                    authentication = Authentication.GOOGLE,
                )
            val archive =
                BackupArchive(
                    schemaVersion = BackupArchive.CURRENT_SCHEMA_VERSION,
                    exportedAtEpochMs = 1_765_900_000_000L,
                    settings = UserSettings(),
                    accounts = listOf(passwordBackup, oauthBackup),
                )

            val baseGateway = FakeMailCoreGateway(seedSampleData = true)
            val renamedAccountIds = mutableListOf<String>()
            val recoloredAccountIds = mutableListOf<String>()
            val gateway =
                object : MailCoreGateway by baseGateway {
                    override suspend fun updateServers(
                        accountId: String,
                        servers: ServerConfig,
                        secret: String?,
                        smtpSecret: String?,
                    ): Unit = throw IllegalStateException("updateServers exploded")

                    override suspend fun renameAccount(
                        accountId: String,
                        displayName: String,
                    ) {
                        renamedAccountIds += accountId
                        if (accountId == "acc-2") {
                            throw IllegalStateException("renameAccount exploded")
                        }
                        baseGateway.renameAccount(accountId, displayName)
                    }

                    override suspend fun setAccountColor(
                        accountId: String,
                        color: Long,
                    ) {
                        recoloredAccountIds += accountId
                        baseGateway.setAccountColor(accountId, color)
                    }
                }
            val secrets = InMemorySecretStore()
            val settings = InMemorySettingsRepository()
            val repo = MailRepository(gateway, secrets, settings, UndoManager(backgroundScope), backgroundScope)
            repo.boot()
            runCurrent()

            val result = BackupManager(repo, settings, secrets).importBackup(archive, ConflictPolicy.OVERWRITE)

            assertEquals(0, result.importedCount)
            assertEquals(0, result.updatedCount)
            assertEquals(0, result.skippedCount)
            assertEquals(2, result.errors.size)

            val errorsByEmail = result.errors.associateBy { it.email }
            assertEquals(
                R.string.backup_restore_error_overwrite,
                errorsByEmail.getValue("alex@openmailbox.dev").error.messageRes,
            )
            assertEquals(
                R.string.backup_restore_error_update,
                errorsByEmail.getValue("alex.mercer@soluce.io").error.messageRes,
            )

            // Failed updateServers on acc-1 skips subsequent renameAccount and setAccountColor
            assertFalse("acc-1" in renamedAccountIds)
            assertFalse("acc-1" in recoloredAccountIds)
            // Failed renameAccount on acc-2 skips subsequent setAccountColor
            assertTrue("acc-2" in renamedAccountIds)
            assertFalse("acc-2" in recoloredAccountIds)
        }
}
