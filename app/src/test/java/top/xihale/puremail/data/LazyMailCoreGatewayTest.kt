package top.xihale.puremail.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import top.xihale.puremail.core.FakeMailCoreGateway
import java.util.concurrent.atomic.AtomicInteger

class LazyMailCoreGatewayTest {
    @Test
    fun `construction does not invoke loader synchronously`() =
        runTest {
            val loaderCalls = AtomicInteger(0)
            val gateway =
                LazyMailCoreGateway(scope = backgroundScope) {
                    loaderCalls.incrementAndGet()
                    FakeMailCoreGateway(seedSampleData = false)
                }

            assertEquals(0, loaderCalls.get())
            assertFalse(gateway.isInitialized)
        }

    @Test
    fun `concurrent suspend calls initialize underlying gateway once`() =
        runTest {
            val loaderCalls = AtomicInteger(0)
            val gateway =
                LazyMailCoreGateway(scope = backgroundScope) {
                    loaderCalls.incrementAndGet()
                    FakeMailCoreGateway(seedSampleData = true)
                }

            val results =
                (1..4)
                    .map {
                        async { gateway.listAccounts() }
                    }.awaitAll()

            assertEquals(1, loaderCalls.get())
            assertTrue(gateway.isInitialized)
            assertTrue(results.all { it.isNotEmpty() })
        }
}
