package com.shilapi.xcertplay.orchestration

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import com.shilapi.xcertplay.network.CarPlayVpnService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A speculative bind never owns a tunnel or listener. Only await() can claim the service. */
internal class CarPlayVpnBinding(
    private val context: Context,
    private val onDisconnected: () -> Unit,
) {
    private val lock = Any()
    private var current: Attempt? = null
    private var closed = false

    private inner class Attempt(val speculative: Boolean) : ServiceConnection {
        val ready = CountDownLatch(1)
        var service: CarPlayVpnService? = null
        var registered = false
        var lostBeforeUse = false
        var claimed = false

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val connected = (binder as? CarPlayVpnService.LocalBinder)?.service ?: return lost()
            synchronized(lock) {
                if (current !== this) return
                service = connected
                if (registered) ready.countDown()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = lost()
        override fun onBindingDied(name: ComponentName) = lost()
        override fun onNullBinding(name: ComponentName) = lost()

        private fun lost() {
            val release = synchronized(lock) {
                if (current !== this) return
                lostBeforeUse = !claimed
                releaseLocked(this)
            }
            release?.let(::unbind)
            if (claimed) onDisconnected()
        }
    }

    val service: CarPlayVpnService?
        get() = synchronized(lock) { current?.takeIf { it.claimed }?.service }

    fun prebind() {
        obtain(speculative = true)
    }

    /** Losing an unclaimed warmup during await still allows one normal bind, within the same budget. */
    fun await(timeoutMillis: Long): CarPlayVpnService? {
        val started = System.nanoTime()
        val budget = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        repeat(2) { pass ->
            val attempt = obtain(speculative = false) ?: return null
            val ready = try {
                attempt.ready.await(budget - (System.nanoTime() - started), TimeUnit.NANOSECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            val release = synchronized(lock) {
                if (current !== attempt) {
                    if (closed || !ready || pass != 0 || !attempt.speculative || !attempt.lostBeforeUse ||
                        System.nanoTime() - started >= budget) return null
                    return@repeat
                }
                if (ready) {
                    attempt.claimed = true
                    return attempt.service
                }
                if (attempt.claimed) return null
                releaseLocked(attempt)
            }
            release?.let(::unbind)
            return null
        }
        return null
    }

    fun releaseUnused() {
        synchronized(lock) { current?.takeUnless { it.claimed }?.let(::releaseLocked) }?.let(::unbind)
    }

    /** Cancel a pending wait and hand the controller only the service it actually used. */
    fun close(): CarPlayVpnService? {
        val attempt = synchronized(lock) {
            closed = true
            current?.let(::releaseLocked)
        }
        attempt?.let(::unbind)
        return attempt?.takeIf { it.claimed }?.service
    }

    private fun obtain(speculative: Boolean): Attempt? {
        val attempt = synchronized(lock) {
            if (closed) return null
            current?.let { return it }
            Attempt(speculative).also { current = it }
        }
        // Never hold the lifecycle lock over an Android service call: close may be on the UI thread.
        val bound = try {
            context.bindService(Intent(context, CarPlayVpnService::class.java), attempt, Context.BIND_AUTO_CREATE)
        } catch (_: RuntimeException) {
            false
        }
        synchronized(lock) {
            if (current === attempt) {
                if (bound) {
                    attempt.registered = true
                    if (attempt.service != null) attempt.ready.countDown()
                    return attempt
                }
                attempt.lostBeforeUse = true
                releaseLocked(attempt)
            }
        }
        // The registration failed or close won the race while Android was binding.
        unbind(attempt)
        return null
    }

    private fun releaseLocked(attempt: Attempt): Attempt? {
        current = null
        attempt.ready.countDown()
        return attempt.takeIf { it.registered }
    }

    private fun unbind(attempt: Attempt) {
        try {
            context.unbindService(attempt)
        } catch (_: RuntimeException) {
            // A denied binding may not have been registered by the system.
        }
    }
}
