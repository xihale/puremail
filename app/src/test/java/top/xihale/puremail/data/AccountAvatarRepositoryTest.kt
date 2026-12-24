package top.xihale.puremail.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import top.xihale.puremail.core.Account
import top.xihale.puremail.core.Authentication
import top.xihale.puremail.core.Security
import top.xihale.puremail.core.ServerEndpoint
import java.io.File
import java.util.Base64

@OptIn(ExperimentalCoroutinesApi::class)
class AccountAvatarRepositoryTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeAvatarNetworkClient(
        private val onPost: (String, Map<String, String>) -> AvatarHttpResponse = { _, _ -> AvatarHttpResponse(404) },
        private val onGet: (String, String?) -> AvatarHttpResponse = { _, _ -> AvatarHttpResponse(404) },
        private val onHead: (String) -> AvatarHttpResponse = { AvatarHttpResponse(404) },
    ) : AvatarNetworkClient {
        val postCalls = mutableListOf<Pair<String, Map<String, String>>>()
        val getCalls = mutableListOf<Pair<String, String?>>()
        val headCalls = mutableListOf<String>()

        override fun postForm(
            url: String,
            form: Map<String, String>,
        ): AvatarHttpResponse {
            postCalls.add(url to form)
            return onPost(url, form)
        }

        override fun get(
            url: String,
            bearerToken: String?,
            maxBytes: Int,
        ): AvatarHttpResponse {
            getCalls.add(url to bearerToken)
            return onGet(url, bearerToken)
        }

        override fun head(url: String): AvatarHttpResponse {
            headCalls.add(url)
            return onHead(url)
        }
    }

    private fun testAccount(
        id: String,
        email: String,
        auth: Authentication = Authentication.PASSWORD,
    ): Account =
        Account(
            id = id,
            email = email,
            displayName = "Test User",
            username = email,
            smtpUsername = null,
            imap = ServerEndpoint("imap.example.com", 993, Security.TLS),
            smtp = ServerEndpoint("smtp.example.com", 465, Security.TLS),
            color = 0xFF4285F4L,
            authentication = auth,
        )

    private fun fakeJwtWithPayload(payloadJson: String): String {
        val header = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"alg":"RS256"}""".toByteArray())
        val payload = Base64.getUrlEncoder().withoutPadding().encodeToString(payloadJson.toByteArray())
        return "$header.$payload.sig"
    }

    @Test
    fun googleOAuthExtractsPictureFromIdTokenAndCachesOnDisk() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val secrets = InMemorySecretStore().apply { putAccountSecret("acc-g", "rt-google-123") }
            val idToken = fakeJwtWithPayload("""{"email":"alice@gmail.com","picture":"https://lh3.googleusercontent.com/a/photo=s96-c"}""")
            val client =
                FakeAvatarNetworkClient(
                    onPost = { _, _ ->
                        AvatarHttpResponse(
                            statusCode = 200,
                            bodyBytes = """{"access_token":"at-1","id_token":"$idToken"}""".toByteArray(),
                        )
                    },
                )
            val cacheDir = tempFolder.newFolder("cache-google")
            val repo =
                AccountAvatarRepository(
                    cacheDir = cacheDir,
                    secretStore = secrets,
                    scope = TestScope(dispatcher),
                    ioDispatcher = dispatcher,
                    client = client,
                )
            val account = testAccount("acc-g", "alice@gmail.com", Authentication.GOOGLE)

            repo.refreshAccounts(listOf(account))

            assertEquals(
                "https://lh3.googleusercontent.com/a/photo=s192-c",
                repo.avatars.value["acc-g"],
            )
            assertTrue(client.getCalls.isEmpty())

            // Second repository instance loads immediately from disk without hitting network
            val client2 = FakeAvatarNetworkClient()
            val repo2 =
                AccountAvatarRepository(
                    cacheDir = cacheDir,
                    secretStore = secrets,
                    scope = TestScope(dispatcher),
                    ioDispatcher = dispatcher,
                    client = client2,
                )
            repo2.loadCached(listOf(account))
            assertEquals(
                "https://lh3.googleusercontent.com/a/photo=s192-c",
                repo2.avatars.value["acc-g"],
            )
            assertTrue(client2.postCalls.isEmpty())
        }

    @Test
    fun googleOAuthFallsBackToUserInfoWhenIdTokenLacksPicture() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val secrets = InMemorySecretStore().apply { putAccountSecret("acc-g2", "rt-google-456") }
            val client =
                FakeAvatarNetworkClient(
                    onPost = { _, _ ->
                        AvatarHttpResponse(
                            statusCode = 200,
                            bodyBytes = """{"access_token":"at-userinfo"}""".toByteArray(),
                        )
                    },
                    onGet = { url, token ->
                        if (url.contains("userinfo") && token == "at-userinfo") {
                            AvatarHttpResponse(
                                statusCode = 200,
                                bodyBytes = """{"picture":"https://lh3.googleusercontent.com/a/from-userinfo=s96-c"}""".toByteArray(),
                            )
                        } else {
                            AvatarHttpResponse(404)
                        }
                    },
                )
            val repo =
                AccountAvatarRepository(
                    cacheDir = tempFolder.newFolder("cache-google2"),
                    secretStore = secrets,
                    scope = TestScope(dispatcher),
                    ioDispatcher = dispatcher,
                    client = client,
                )

            repo.refreshAccounts(listOf(testAccount("acc-g2", "bob@gmail.com", Authentication.GOOGLE)))

            assertEquals(
                "https://lh3.googleusercontent.com/a/from-userinfo=s192-c",
                repo.avatars.value["acc-g2"],
            )
        }

    @Test
    fun microsoftOAuthDownloadsGraphPhotoWithoutOfflineAccessRotation() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val secrets = InMemorySecretStore().apply { putAccountSecret("acc-ms", "rt-ms-123") }
            val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3)
            val client =
                FakeAvatarNetworkClient(
                    onPost = { _, _ ->
                        AvatarHttpResponse(
                            statusCode = 200,
                            bodyBytes = """{"access_token":"at-graph"}""".toByteArray(),
                        )
                    },
                    onGet = { url, token ->
                        if (url.contains("graph.microsoft.com") && token == "at-graph") {
                            AvatarHttpResponse(statusCode = 200, contentType = "image/jpeg", bodyBytes = fakeJpeg)
                        } else {
                            AvatarHttpResponse(404)
                        }
                    },
                )
            val cacheDir = tempFolder.newFolder("cache-ms")
            val repo =
                AccountAvatarRepository(
                    cacheDir = cacheDir,
                    secretStore = secrets,
                    scope = TestScope(dispatcher),
                    ioDispatcher = dispatcher,
                    client = client,
                )
            val account = testAccount("acc-ms", "carol@outlook.com", Authentication.MICROSOFT)

            repo.refreshAccounts(listOf(account))

            val uri = repo.avatars.value["acc-ms"]
            assertNotNull(uri)
            assertTrue(uri!!.startsWith("file:"))
            assertTrue(File(java.net.URI(uri)).exists())
            val requestedScope =
                client.postCalls
                    .single()
                    .second["scope"]
                    .orEmpty()
            assertFalse(requestedScope.contains("offline_access"))
        }

    @Test
    fun numericQqEmailUsesOfficialQqCdnWhileAliasFallsBackToCravatar() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val secrets = InMemorySecretStore()
            val client =
                FakeAvatarNetworkClient(
                    onHead = { url ->
                        when {
                            url.startsWith("https://q1.qlogo.cn/g?b=qq&nk=10001&s=640") -> {
                                AvatarHttpResponse(statusCode = 200, contentType = "image/jpeg")
                            }

                            url.startsWith("https://cravatar.cn/avatar/") -> {
                                AvatarHttpResponse(statusCode = 200, contentType = "image/png")
                            }

                            else -> {
                                AvatarHttpResponse(404)
                            }
                        }
                    },
                )
            val repo =
                AccountAvatarRepository(
                    cacheDir = tempFolder.newFolder("cache-qq"),
                    secretStore = secrets,
                    scope = TestScope(dispatcher),
                    ioDispatcher = dispatcher,
                    client = client,
                )

            val numericQq = testAccount("acc-qq-num", "10001@qq.com")
            val aliasQq = testAccount("acc-qq-alias", "xihale.top@qq.com")
            repo.refreshAccounts(listOf(numericQq, aliasQq))

            assertEquals("https://q1.qlogo.cn/g?b=qq&nk=10001&s=640", repo.avatars.value["acc-qq-num"])
            val aliasAvatar = repo.avatars.value["acc-qq-alias"]
            assertNotNull(aliasAvatar)
            assertTrue(aliasAvatar!!.startsWith("https://cravatar.cn/avatar/"))
            assertNull(AccountAvatarRepository.extractNumericQq("xihale.top@qq.com"))
        }

    @Test
    fun removeAccountClearsStateAndDiskCache() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val secrets = InMemorySecretStore()
            val client =
                FakeAvatarNetworkClient(
                    onHead = { url ->
                        if (url.startsWith("https://www.gravatar.com/avatar/")) {
                            AvatarHttpResponse(statusCode = 200, contentType = "image/png")
                        } else {
                            AvatarHttpResponse(404)
                        }
                    },
                )
            val cacheDir = tempFolder.newFolder("cache-remove")
            val scope = TestScope(dispatcher)
            val repo =
                AccountAvatarRepository(
                    cacheDir = cacheDir,
                    secretStore = secrets,
                    scope = scope,
                    ioDispatcher = dispatcher,
                    client = client,
                )
            val account = testAccount("acc-del", "dave@example.com")

            repo.refreshAccounts(listOf(account))
            assertNotNull(repo.avatars.value["acc-del"])

            repo.removeAccount("acc-del")
            dispatcher.scheduler.advanceUntilIdle()
            assertNull(repo.avatars.value["acc-del"])

            val repo2 =
                AccountAvatarRepository(
                    cacheDir = cacheDir,
                    secretStore = secrets,
                    scope = scope,
                    ioDispatcher = dispatcher,
                    client = FakeAvatarNetworkClient(),
                )
            repo2.loadCached(listOf(account))
            assertNull(repo2.avatars.value["acc-del"])
        }
}
