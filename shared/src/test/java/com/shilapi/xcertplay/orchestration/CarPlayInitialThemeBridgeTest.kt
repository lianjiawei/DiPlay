package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "zh-rCN")
class CarPlayInitialThemeBridgeTest {
    private lateinit var controller: CarPlayController
    private var night = true
    private val host = object : AirPlaySessionListener {
        override val currentNightMode get() = night
    }
    private val bridge get() = field("sessionListener") as AirPlaySessionListener

    @Before fun setUp() {
        controller = CarPlayController(
            RuntimeEnvironment.getApplication(),
            CarPlayRuntimeConfig(
                mfiTarget = MfiTarget.LOCAL, transport = CarPlayTransport.WIRED,
                identification = Iap2IdentificationConfig(name = "test", modelIdentifier = "test", manufacturer = "test",
                    serialNumber = "test", firmwareVersion = "1", hardwareVersion = "1", carPlayUsbInterfaceNumber = 3),
            ), AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
            AirPlayIdentity.generate(), PairingStore(), host, object : AirPlayMediaHandler {}, {},
        )
    }

    @After fun close() {
        controller.close()
        assertTrue(controller.awaitClosed(2_000))
    }

    @Test fun wiredBridgeReadsTheLatestHostModeAndFollowsUiReplacement() {
        assertEquals(true, bridge.currentNightMode)
        night = false
        assertEquals(false, bridge.currentNightMode)
        controller.attachUi(object : AirPlaySessionListener { override val currentNightMode = true }, {})
        assertEquals(true, bridge.currentNightMode)
        controller.attachUi(object : AirPlaySessionListener {}, {})
        assertNull(bridge.currentNightMode)
    }

    @Test fun aClosingControllerCannotSeedAnotherSession() {
        controller.close()
        assertNull(bridge.currentNightMode)
    }

    @Test fun wirelessBridgeForwardsTheModeOnlyForItsCurrentRun() {
        val phaseField = controller.javaClass.getDeclaredField("phase").apply { isAccessible = true }
        val wireless = phaseField.type.enumConstants.single { it.toString() == "WIRELESS" }
        phaseField.set(controller, wireless)
        val watchdog = FirstTcpWatchdog(AirPlayListenerIdentity(0), { _, _ -> {} }, {})
        val listener = controller.javaClass.getDeclaredMethod("wirelessSessionListener",
            Int::class.javaPrimitiveType, FirstTcpWatchdog::class.java).apply { isAccessible = true }
            .invoke(controller, 0, watchdog) as AirPlaySessionListener
        assertEquals(true, listener.currentNightMode)
        night = false
        assertEquals(false, listener.currentNightMode)
        (field("wirelessGeneration") as AtomicInteger).incrementAndGet()
        assertNull(listener.currentNightMode)
    }

    private fun field(name: String): Any = controller.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(controller)
}
