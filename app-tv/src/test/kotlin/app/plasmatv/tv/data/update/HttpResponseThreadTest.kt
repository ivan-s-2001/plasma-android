package app.plasmatv.tv.data.update

import app.plasmatv.core.network.execute
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

class HttpResponseThreadTest {
    /** Pauses a dispatched continuation without blocking either the caller or OkHttp callback. */
    private class QueuedDispatcher(val name: String) : CoroutineDispatcher(), AutoCloseable {
        val queue = LinkedBlockingQueue<Runnable>()
        private val thread = Executors.newSingleThreadExecutor { Thread(it, name) }
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.add(block) }
        fun run(block: Runnable) { thread.submit(block).get(5, TimeUnit.SECONDS) }
        fun next() = run(checkNotNull(queue.poll(5, TimeUnit.SECONDS)) { "No continuation on $name" })
        override fun close() { thread.shutdownNow() }
    }

    @Test fun cancellationBeforeResponseDeliveryClosesBodyOffMain() = runBlocking {
        QueuedDispatcher("fake-main").use { main -> QueuedDispatcher("network-io").use { io ->
            val closedOn = AtomicReference<String>()
            val releaseResponse = CountDownLatch(1)
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                check(releaseResponse.await(5, TimeUnit.SECONDS))
                val body = object : ForwardingSource(Buffer().writeUtf8("unread response")) {
                    override fun close() {
                        closedOn.set(Thread.currentThread().name)
                        super.close()
                    }
                }.buffer().asResponseBody()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("test").body(body).build()
            }.build()
            try {
                val request = Request.Builder().url("https://fixture.invalid/").build()
                val task = launch(main) {
                    client.execute(request, io) { fail("Cancelled response reached the consumer") }
                }
                main.next()
                // Fixed code enters IO before awaiting headers. Old code awaited on Main.
                val deliveryDispatcher = if (io.queue.isNotEmpty()) { io.next(); io } else main
                releaseResponse.countDown()
                val delivery = checkNotNull(deliveryDispatcher.queue.poll(5, TimeUnit.SECONDS))
                // Headers/Response exist, but the suspended consumer has not received them yet.
                task.cancel()
                deliveryDispatcher.run(delivery)
                repeat(10) {
                    main.queue.poll()?.let(main::run)
                    io.queue.poll()?.let(io::run)
                }
                assertTrue("Cancellation did not finish", task.isCompleted && task.isCancelled)
                assertEquals("network-io", closedOn.get()?.substringBefore(" @coroutine#"))
            } finally {
                client.dispatcher.executorService.shutdownNow()
                client.connectionPool.evictAll()
            }
        } }
    }

    @Test fun unreadResponseClosesOffMainAfterConsumerReturns() {
        Executors.newSingleThreadExecutor { Thread(it, "fake-main") }.asCoroutineDispatcher().use { main ->
            Executors.newSingleThreadExecutor { Thread(it, "network-io") }.asCoroutineDispatcher().use { io ->
                val closedOn = AtomicReference<String>()
                val client = OkHttpClient.Builder().addInterceptor { chain ->
                    val body = object : ForwardingSource(Buffer().writeUtf8("unread response")) {
                        override fun close() { closedOn.set(Thread.currentThread().name); super.close() }
                    }.buffer().asResponseBody()
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("test").body(body).build()
                }.build()
                try {
                    runBlocking(main) {
                        client.execute(Request.Builder().url("https://fixture.invalid/").build(), io) { }
                    }
                    assertEquals("network-io", closedOn.get()?.substringBefore(" @coroutine#"))
                } finally {
                    client.dispatcher.executorService.shutdownNow()
                    client.connectionPool.evictAll()
                }
            }
        }
    }
}
