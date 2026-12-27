package com.shilapi.xcertplay.airplay

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27, 33], qualifiers = "zh-rCN")
class AirPlayInitialNightModeTest {
    private class Rig(private val failWrite: Boolean = false, private val currentMode: () -> Boolean?) {
        val messages = mutableListOf<String>()
        val output = ByteArrayOutputStream()
        var activeCalls = 0
        var beforeEventRead: () -> Unit = {}
        private val secret = ByteArray(32) { 7 }
        val session = AirPlaySession(
            Socket(), AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
            AirPlayIdentity.generate(), PairingStore(), null,
            object : AirPlaySessionListener {
                override val protocolTraceEnabled = false
                override val currentNightMode get() = currentMode()
                override fun onSessionActive(session: AirPlaySession) { activeCalls++ }
                override fun onDebugLog(message: String) { messages += message }
            }, object : AirPlayMediaHandler {},
        )

        init {
            session.pairVerify.javaClass.getDeclaredField("sharedSecret").apply { isAccessible = true }
                .set(session.pairVerify, secret)
        }

        fun connectEvent() {
            val event = object : Socket() {
                override fun getOutputStream(): OutputStream = object : OutputStream() {
                    override fun write(value: Int) {
                        if (failWrite) throw IOException("test write failed")
                        output.write(value)
                    }
                }
                override fun getInputStream(): ByteArrayInputStream {
                    beforeEventRead()
                    // Immediately available EOF: no production timeout or socket wait in the test.
                    return ByteArrayInputStream(byteArrayOf())
                }
            }
            val server = object : ServerSocket() { override fun accept() = event }
            try {
                session.javaClass.getDeclaredMethod("acceptEvent", ServerSocket::class.java)
                    .apply { isAccessible = true }.invoke(session, server)
            } finally {
                session.close()
                server.close()
                event.close()
            }
        }

        fun modes(): List<Boolean> {
            if (output.size() == 0) return emptyList()
            val key = AirPlayCrypto.hkdfSha512(secret, "Events-Salt".toByteArray(),
                "Events-Write-Encryption-Key".toByteArray(), 32)
            val plain = ControlCipher(key, ByteArray(32)).decrypt(output.toByteArray()).data
            return RtspMessage.parseMessages(plain).messages.map {
                assertEquals("POST", it.method)
                assertEquals("/command", it.path)
                val command = BplistCodec.decode(it.body) as Map<*, *>
                assertEquals("setNightMode", command["type"])
                val params = command["params"] as Map<*, *>
                assertEquals(setOf("nightMode"), params.keys)
                params["nightMode"] as Boolean
            }
        }
    }

    @Test fun eventSetupSendsNightBeforeRecordOrAnyVideoFrame() {
        val rig = Rig { true }
        rig.beforeEventRead = {
            assertFalse(rig.session.isClosed)
            assertEquals(0, rig.activeCalls)
            assertEquals(listOf(true), rig.modes())
        }
        rig.connectEvent()
        assertEquals(listOf(true), rig.modes())
        assertTrue(rig.messages.any { it == "THEME_DIAGNOSTIC send source=event-ready applied=dark commandWritten=true" })
    }

    @Test fun initialDayIsSentWithoutTogglingThroughNight() {
        val rig = Rig { false }
        rig.connectEvent()
        assertEquals(listOf(false), rig.modes())
    }

    @Test fun modeIsReadAtEventReadinessInsteadOfSessionConstruction() {
        var night = true
        val rig = Rig { night }
        night = false
        rig.connectEvent()
        assertEquals(listOf(false), rig.modes())
    }

    @Test fun anExplicitPendingUpdateWinsOverTheInitialProvider() {
        val rig = Rig { true }
        assertFalse(rig.session.setNightMode(true))
        assertFalse(rig.session.setNightMode(false))
        rig.connectEvent()
        assertEquals(listOf(false), rig.modes())
    }

    @Test fun runtimeChangesStillFollowTheInitialCommandInOrder() {
        val rig = Rig { true }
        rig.beforeEventRead = { assertTrue(rig.session.setNightMode(false)) }
        rig.connectEvent()
        assertEquals(listOf(true, false), rig.modes())
    }

    @Test fun aListenerWithoutAnInitialModeSendsNoExtraCommand() {
        val rig = Rig { null }
        rig.connectEvent()
        assertEquals(emptyList<Boolean>(), rig.modes())
    }

    @Test fun aBrokenModeProviderDoesNotAbortEventSetup() {
        val rig = Rig { error("unavailable") }
        rig.beforeEventRead = { assertFalse(rig.session.isClosed) }
        rig.connectEvent()
        assertTrue(rig.messages.any { it.startsWith("airplay video event ready") })
        assertEquals(emptyList<Boolean>(), rig.modes())
    }

    @Test fun aClosedSessionDoesNotQueryOrSendAnInitialMode() {
        val rig = Rig { error("closed session must not query the mode") }
        rig.session.close()
        rig.connectEvent()
        assertEquals(emptyList<Boolean>(), rig.modes())
    }

    @Test fun aFailedInitialWriteClosesTheSessionWithoutReportingEventReady() {
        val rig = Rig(failWrite = true) { true }
        rig.beforeEventRead = { fail("read loop must not start after write failure") }
        rig.connectEvent()
        assertTrue(rig.session.isClosed)
        assertTrue(rig.messages.any { it.contains("source=event-ready applied=dark commandWritten=false") })
        assertFalse(rig.messages.any { it.startsWith("airplay video event ready") })
    }
}
