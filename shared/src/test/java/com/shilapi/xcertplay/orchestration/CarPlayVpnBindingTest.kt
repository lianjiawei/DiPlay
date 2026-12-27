package com.shilapi.xcertplay.orchestration

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.ServiceConnection
import com.shilapi.xcertplay.network.CarPlayVpnService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 33], manifest = Config.NONE)
class CarPlayVpnBindingTest {
    private val connections = mutableListOf<ServiceConnection>()
    private val unbound = mutableListOf<ServiceConnection>()
    private val service = CarPlayVpnService()
    private val binder = service.LocalBinder()
    private val name = ComponentName("test", CarPlayVpnService::class.java.name)
    private var bind: (ServiceConnection) -> Boolean = { true }
    private var failures = 0
    private val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun bindService(intent: Intent, conn: ServiceConnection, flags: Int): Boolean {
            assertEquals(name.className, intent.component?.className)
            assertEquals(Context.BIND_AUTO_CREATE, flags)
            connections.add(conn)
            return bind(conn)
        }
        override fun unbindService(conn: ServiceConnection) { unbound.add(conn) }
    }
    private val binding = CarPlayVpnBinding(context) { failures++ }

    @After fun cleanup() { binding.close() }

    @Test fun serviceLossWhileWaitingForTheWarmupRetriesOnceWithoutUsingTheOldCallback() {
        binding.prebind()
        val first = connections.single()
        bind = { it.onServiceConnected(name, binder); true }
        val result = FutureTask { binding.await(10_000) }
        val waiter = thread(isDaemon = true) { result.run() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (waiter.state != Thread.State.TIMED_WAITING && !result.isDone && System.nanoTime() < deadline) {
            Thread.yield()
        }
        assertEquals(Thread.State.TIMED_WAITING, waiter.state)
        first.onServiceDisconnected(name)
        assertSame(service, result.get(2, TimeUnit.SECONDS))
        first.onServiceConnected(name, CarPlayVpnService().LocalBinder())
        assertSame(service, binding.service)
        assertEquals(2, connections.size)
        assertEquals(listOf(first), unbound)
        assertEquals(0, failures)
    }

    @Test fun stalledAndroidBindCannotBlockControllerCloseOrLeakTheRegistration() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        bind = { entered.countDown(); release.await(5, TimeUnit.SECONDS); true }
        val worker = thread(isDaemon = true) { binding.prebind() }
        try {
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            val closing = FutureTask { binding.close() }
            thread(isDaemon = true) { closing.run() }
            assertNull(closing.get(1, TimeUnit.SECONDS))
        } finally {
            release.countDown()
            worker.join(2000)
        }
        assertEquals(connections.single(), unbound.single())
        connections.single().onServiceConnected(name, binder)
        assertNull(binding.service)
        assertNull(binding.await(0))
    }

    @Test fun speculativeBindIsReusedWithoutStartingTheNetworkOrTakingOwnership() {
        binding.prebind()
        binding.prebind()
        val connection = connections.single()
        connection.onServiceConnected(name, binder)
        assertNull(binding.service)
        assertFalse(service.isAttached())
        assertSame(service, binding.await(0))
        binding.releaseUnused()
        assertSame(service, binding.await(0))
        assertSame(service, binding.service)
        assertEquals(1, connections.size)
        assertTrue(unbound.isEmpty())
        assertSame(service, binding.close())
        assertNull(binding.close())
        assertEquals(listOf(connection), unbound)
    }

    @Test fun failedWarmupCanBindAtTheNormalPointWithAFreshLatch() {
        bind = { false }
        binding.prebind()
        val rejected = connections.single()
        bind = { it.onServiceConnected(name, binder); true }
        assertSame(service, binding.await(0))
        rejected.onServiceDisconnected(name)
        assertSame(service, binding.service)
        assertEquals(2, connections.size)
        assertEquals(0, failures)
    }

    @Test fun cancelledOrDisconnectedWarmupsCannotAffectTheNextAttempt() {
        binding.prebind()
        val first = connections.single()
        binding.releaseUnused()
        binding.prebind()
        val second = connections.last()
        first.onServiceConnected(name, binder)
        first.onServiceDisconnected(name)
        second.onServiceDisconnected(name)
        assertEquals(0, failures)
        assertEquals(listOf(first, second), unbound)
        bind = { it.onServiceConnected(name, binder); true }
        assertSame(service, binding.await(0))
        val used = connections.last()
        used.onServiceDisconnected(name)
        used.onServiceDisconnected(name)
        assertNull(binding.service)
        assertEquals(1, failures)
    }

    @Test fun closedWhileWaitingWakesTheCallerAndIgnoresLateConnections() {
        val bound = CountDownLatch(1)
        bind = { bound.countDown(); true }
        val task = FutureTask { binding.await(10_000) }
        thread(isDaemon = true) { task.run() }
        assertTrue(bound.await(2, TimeUnit.SECONDS))
        assertNull(binding.close())
        assertNull(task.get(2, TimeUnit.SECONDS))
        val stale = connections.single()
        stale.onServiceConnected(name, binder)
        stale.onServiceDisconnected(name)
        binding.prebind()
        assertNull(binding.await(0))
        assertNull(binding.service)
        assertEquals(1, connections.size)
        assertEquals(listOf(stale), unbound)
        assertEquals(0, failures)
    }

    @Test fun timeoutDoesNotLetALateCallbackClaimOrDetachAnotherService() {
        binding.prebind()
        assertNull(binding.await(0))
        val stale = connections.single()
        stale.onServiceConnected(name, binder)
        assertNull(binding.service)
        assertNull(binding.close())
        assertEquals(listOf(stale), unbound)
    }

    @Test fun permissionFailureAndBindingDeathDoNotBlockNormalUse() {
        bind = { throw SecurityException() }
        binding.prebind()
        bind = { it.onBindingDied(name); true }
        assertNull(binding.await(0))
        bind = { it.onServiceConnected(name, binder); true }
        assertSame(service, binding.await(0))
        assertEquals(0, failures)
    }

    @Test @Config(sdk = [33])
    fun nullBindingReleasesTheWarmupOnPlatformsThatReportIt() {
        bind = { it.onNullBinding(name); true }
        binding.prebind()
        assertEquals(connections.single(), unbound.single())
        bind = { it.onServiceConnected(name, binder); true }
        assertSame(service, binding.await(0))
        assertEquals(0, failures)
    }
}
