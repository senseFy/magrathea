package saien.magrathea.provider.api

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class LazyHttpTransportConcurrencyTest {
    @Test
    fun closeDuringInitializationRejectsBothWaitersAndClosesTheDelegateOnce() = runBlocking {
        val request = HttpRequestSpec(HttpMethod.GET, "https://example.invalid")
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val closes = AtomicInteger()
        val transport = LazyHttpTransport {
            entered.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS))
            object : HttpTransport by FakeHttpTransport({ error("Request reached a closed transport") }) {
                override fun close() {
                    closes.incrementAndGet()
                }
            }
        }

        val first = async(Dispatchers.IO) {
            assertFailsWith<ProviderNetworkException> { transport.execute(request) }
        }
        entered.await()
        val waiter = CompletableDeferred<Thread>()
        val second = async(Dispatchers.IO) {
            waiter.complete(Thread.currentThread())
            assertFailsWith<ProviderNetworkException> { transport.execute(request) }
        }
        try {
            // Both requests must have passed the open check before close wins.
            withTimeout(5_000) {
                val thread = waiter.await()
                while (thread.state != Thread.State.BLOCKED) delay(1)
            }
            transport.close()
        } finally {
            release.countDown()
        }
        first.await()
        second.await()
        transport.close()
        assertEquals(1, closes.get())
    }
}
