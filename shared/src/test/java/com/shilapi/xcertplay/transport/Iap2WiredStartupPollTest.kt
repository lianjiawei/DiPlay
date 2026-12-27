package com.shilapi.xcertplay.transport

import com.shilapi.xcertplay.iap2.session.Iap2Session
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class Iap2WiredStartupPollTest {
    @Test fun aReplyQueuedDuringReadIsFlushedOnTheShortPollThenNormalReadsResume() {
        val stream = ControlledStream()
        Iap2Session.open(stream).use { session ->
            assertEquals(10L, stream.nextWait())
            val sync = Iap2LinkEngine.SynchronizationPayload(
                8, 4096, 2000, 500, 4, 3,
                listOf(Iap2LinkEngine.SessionDescriptor(Iap2LinkEngine.CONTROL_SESSION_ID, 0, 2)),
            )
            stream.input.add(packet(0xc0, 1, 0, sync.encode()))
            assertTrue(session.awaitReady(1000))
            assertEquals(10L, stream.nextWait())
            val request = Iap2Frame(0x4300, byteArrayOf())
            val data = packet(0x40, 2, Iap2LinkEngine.CONTROL_SESSION_ID, request.encodedFrame())
            // Interleaved read timeouts must not discard a partially received packet.
            stream.input.add(data.copyOf(6))
            assertEquals(10L, stream.nextWait())
            stream.timeout()
            assertEquals(10L, stream.nextWait())
            assertNull(session.recv(0))
            stream.input.add(data.copyOfRange(6, data.size))
            assertEquals(request.messageId, session.recv(1000)?.messageId)
            assertEquals(10L, stream.nextWait())
            val reply = Iap2Frame(0x4301, byteArrayOf(42))
            session.send(reply)
            stream.timeout()
            assertEquals(10L, stream.nextWait())
            assertArrayEquals(reply.encodedFrame(), stream.lastWrite!!.let { it.copyOfRange(9, it.lastIndex) })
            session.finishWiredStartup()
            session.finishWiredStartup()
            stream.timeout()
            assertEquals(100L, stream.nextWait())
        }
        assertTrue(stream.closed)
    }

    @Test fun bothWirelessTransportsKeepTheirNormalPollIncludingTheInitiatingTunnel() {
        val bluetooth = ControlledStream()
        Iap2Session.openWireless(bluetooth).use { assertEquals(100L, bluetooth.nextWait()) }
        val tunnel = ControlledStream()
        Iap2Session.openTunnel(tunnel).use { assertEquals(100L, tunnel.nextWait()) }
    }

    @Test fun stalledStartupIsBoundedAndProtocolDeadlinesAlwaysWin() {
        assertEquals(10L, Iap2LinkChannel.receiveWaitMillis(true, 29_999, null))
        assertEquals(100L, Iap2LinkChannel.receiveWaitMillis(true, 30_000, null))
        assertEquals(3L, Iap2LinkChannel.receiveWaitMillis(true, 0, 3))
        assertEquals(1L, Iap2LinkChannel.receiveWaitMillis(true, 0, -1))
        assertEquals(25L, Iap2LinkChannel.receiveWaitMillis(false, 0, 25))
    }

    // Drive each read explicitly so scheduling jitter never decides whether the test passes.
    private class ControlledStream : BlockingDuplexByteStream {
        private val waits = LinkedBlockingQueue<Long>()
        private val timedOut = byteArrayOf()
        val input = LinkedBlockingQueue<ByteArray>()
        @Volatile var lastWrite: ByteArray? = null
        @Volatile var closed = false
        override fun send(data: ByteArray) { lastWrite = data }
        override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray? {
            waits.add(timeoutMillis)
            return input.take().takeUnless { it === timedOut }
        }
        fun nextWait(): Long = checkNotNull(waits.poll(2, TimeUnit.SECONDS))
        fun timeout() { input.add(timedOut) }
        override fun close() {
            closed = true
            input.add(byteArrayOf())
        }
    }

    private fun packet(flags: Int, seq: Int, sessionId: Int, body: ByteArray): ByteArray {
        val header = byteArrayOf(-1, 0x5a, 0, (body.size + 10).toByte(), flags.toByte(),
            seq.toByte(), 99, sessionId.toByte(), 0)
        header[8] = (-header.sum()).toByte()
        return header + body + (-body.sum()).toByte()
    }
}
