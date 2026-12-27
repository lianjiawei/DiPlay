package com.shilapi.xcertplay

import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import com.shilapi.xcertplay.airplay.AirPlaySession
import com.shilapi.xcertplay.airplay.AirPlaySessionListener
import com.shilapi.xcertplay.media.AndroidMediaSink
import com.shilapi.xcertplay.media.LiveVideoCounters
import java.io.File
import java.io.Closeable
import java.time.Duration
import java.util.concurrent.ExecutorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.util.concurrent.PausedExecutorService
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "zh-rCN")
@LooperMode(LooperMode.Mode.PAUSED)
class CarPlayHostThemeDiagnosticsTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var activity: CarPlayHostActivity
    private lateinit var logFile: File
    private lateinit var commands: PausedExecutorService

    @Before fun setUp() {
        CarPlayBackgroundSession.clear()
        activity = Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        (getField("airPlayCommandExecutor") as ExecutorService).shutdownNow()
        commands = PausedExecutorService()
        setField("airPlayCommandExecutor", commands)
        logFile = folder.newFile("diplay.log")
        setField("sessionLog", AsyncDiagnosticLog.open(logFile, "theme test"))
        setField("darkMode", true)
        setField("lastConfiguration", configuration(Configuration.UI_MODE_NIGHT_YES))
    }

    @After fun tearDown() {
        CarPlayBackgroundSession.clear()
        (getField("mainHandler") as Handler).removeCallbacksAndMessages(null)
        commands.shutdownNow()
        (getField("teardownExecutor") as ExecutorService).shutdownNow()
        (getField("sessionLog") as Closeable).close()
        assertTrue(AsyncDiagnosticLog.awaitIdle(2_000))
    }

    @Test fun undefinedSignalKeepsThePreviousModeAndIsRecordedWithoutASend() {
        refresh(Configuration.UI_MODE_TYPE_CAR, ThemeModeDiagnostics.Source.POLL)
        commands.runAll()

        assertEquals(true, getField("darkMode"))
        assertTrue(AsyncDiagnosticLog.awaitIdle(2_000))
        assertTrue(logFile.readText().contains("reported=undefined applied=dark sessionActive=false"))
        assertTrue(!logFile.readText().contains("THEME_DIAGNOSTIC send"))
    }

    @Test fun changedThemeIsSentOnceAndTheUnavailableEventChannelIsInTheSavedReport() {
        val session = mock(AirPlaySession::class.java)
        setField("activeAirPlaySession", session)
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.CALLBACK)
        commands.runAll()
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.POLL)
        commands.runAll()

        assertEquals(false, getField("darkMode"))
        verify(session, times(1)).setNightMode(false)
        assertTrue(AsyncDiagnosticLog.awaitIdle(2_000))
        val log = logFile.readText()
        assertTrue(log.contains("source=configuration-callback"))
        assertTrue(log.contains("reported=light applied=light sessionActive=true"))
        assertTrue(log.contains("THEME_DIAGNOSTIC send source=configuration-callback applied=light commandWritten=false"))
    }

    @Test fun fixedDayIsNotOverriddenBySystemNightAndDiagnosticsKeepBothStates() {
        val session = mock(AirPlaySession::class.java)
        setField("activeAirPlaySession", session)
        val controller = activity.javaClass.getDeclaredMethod("getNightModeController")
            .apply { isAccessible = true }.invoke(activity) as CarPlayNightModeController
        controller.configure(CarPlayNightMode.DAY, true)
        commands.runAll()
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.CALLBACK)
        refresh(Configuration.UI_MODE_NIGHT_YES, ThemeModeDiagnostics.Source.CALLBACK)
        commands.runAll()
        assertEquals(false, getField("darkMode"))
        verify(session, times(1)).setNightMode(false)
        verify(session, times(0)).setNightMode(true)
        assertTrue(AsyncDiagnosticLog.awaitIdle(2_000))
        assertTrue(logFile.readText().contains("reported=dark applied=light sessionActive=true"))
    }

    @Test fun initialModeIsAvailableBeforeRecordAndTracksTheLatestSelection() {
        val listener = listener()
        assertEquals(true, listener.currentNightMode)
        assertEquals(null, getField("activeAirPlaySession"))
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.CALLBACK)
        assertEquals(false, listener.currentNightMode)
        refresh(Configuration.UI_MODE_NIGHT_YES, ThemeModeDiagnostics.Source.CALLBACK)
        assertEquals(true, listener.currentNightMode)
    }

    @Test fun mainAndClusterFramesDoNotReintroduceTheIneffectiveDelayedResends() {
        val session = mock(AirPlaySession::class.java)
        listener().onSessionActive(session)
        commands.runAll()
        mainPicture(rendered = 1, streamType = 111)
        listener().onVideoFrameRendered(session)
        mainPicture(rendered = 0)
        mainPicture()
        repeat(3) { mainPicture() }
        advance(1_000)
        advance(2_000)
        advance(60_000)
        verify(session, times(1)).setNightMode(true)
        verify(session, times(0)).setNightMode(false)
    }

    @Test fun initialManualDayOverridesSystemNightBeforeTheFirstSession() {
        val controller = activity.javaClass.getDeclaredMethod("getNightModeController")
            .apply { isAccessible = true }.invoke(activity) as CarPlayNightModeController
        controller.configure(CarPlayNightMode.DAY, true)
        assertEquals(false, listener().currentNightMode)
        val session = mock(AirPlaySession::class.java)
        listener().onSessionActive(session)
        commands.runAll()
        verify(session, times(1)).setNightMode(false)
        verify(session, times(0)).setNightMode(true)
    }

    @Test fun modeChangeAfterEventSetupStillSendsTheLatestModeAtRecord() {
        val listener = listener()
        assertEquals(true, listener.currentNightMode)
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.CALLBACK)
        val session = mock(AirPlaySession::class.java)
        listener.onSessionActive(session)
        commands.runAll()
        verify(session, times(1)).setNightMode(false)
        verify(session, times(0)).setNightMode(true)
    }

    @Test fun manualDayIsPreservedDespiteTheSystemNightSignal() {
        val session = mock(AirPlaySession::class.java)
        listener().onSessionActive(session)
        commands.runAll()
        mainPicture()
        commands.runAll()
        val controller = activity.javaClass.getDeclaredMethod("getNightModeController")
            .apply { isAccessible = true }.invoke(activity) as CarPlayNightModeController
        controller.configure(CarPlayNightMode.DAY, true)
        commands.runAll()
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.CALLBACK)
        refresh(Configuration.UI_MODE_NIGHT_YES, ThemeModeDiagnostics.Source.CALLBACK)
        advance(1_000)
        advance(2_000)
        verify(session, times(1)).setNightMode(true)
        verify(session, times(1)).setNightMode(false)
    }

    @Test fun aQueuedNightCommandCannotOverwriteANewerDaySelection() {
        val session = mock(AirPlaySession::class.java)
        listener().onSessionActive(session)
        mainPicture()
        refresh(Configuration.UI_MODE_NIGHT_NO, ThemeModeDiagnostics.Source.CALLBACK)
        commands.runAll()
        verify(session, times(0)).setNightMode(true)
        verify(session, times(1)).setNightMode(false)
    }

    @Test fun disconnectionCancelsQueuedCommands() {
        val session = mock(AirPlaySession::class.java)
        listener().onSessionActive(session)
        mainPicture()
        setField("menuOpen", true)
        listener().onSessionEnded(session)
        advance(60_000)
        verifyNoMoreInteractions(session)
    }

    @Test fun replacementSessionGetsItsOwnSyncWithoutCommandsFromTheOldSession() {
        val old = mock(AirPlaySession::class.java)
        val current = mock(AirPlaySession::class.java)
        listener().onSessionActive(old)
        mainPicture()
        advance(500)
        verify(old, times(1)).setNightMode(true)
        listener().onSessionActive(current)
        commands.runAll()
        advance(600)
        verify(old, times(1)).setNightMode(true)
        mainPicture()
        commands.runAll()
        advance(1_000)
        advance(2_000)
        verify(current, times(1)).setNightMode(true)
        verify(old, times(1)).setNightMode(true)
    }

    @Test fun oldControllerFrameCannotStartThemeResync() {
        val oldListener = listener()
        setField("restartGeneration", 1)
        val session = mock(AirPlaySession::class.java)
        setField("activeAirPlaySession", session)
        oldListener.onVideoFrameRendered(session)
        advance(60_000)
        verifyNoMoreInteractions(session)
    }

    @Test fun aRetiredControllerCannotSupplyAnInitialMode() {
        val listener = listener()
        setField("restartGeneration", 1)
        assertEquals(null, listener.currentNightMode)
        assertEquals(true, listener().currentNightMode)
    }

    @Test fun aDestroyedHostCannotSupplyAnInitialMode() {
        val listener = listener()
        setField("themeHostDestroyed", true)
        assertEquals(null, listener.currentNightMode)
    }

    @Test fun transportFailureWithARetainedPictureDoesNotRearmRetries() {
        val session = mock(AirPlaySession::class.java)
        listener().onSessionActive(session)
        mainPicture()
        setField("menuOpen", true)
        listener().onTransportError("transport lost")
        mainPicture()
        advance(60_000)
        verifyNoMoreInteractions(session)
    }

    @Test fun shutdownCancelsQueuedCommandsAndInitialModeEvenBeforeTeardownFinishes() {
        (getField("teardownExecutor") as ExecutorService).shutdownNow()
        setField("teardownExecutor", PausedExecutorService())
        val session = mock(AirPlaySession::class.java)
        listener().onSessionActive(session)
        mainPicture()
        activity.javaClass.getDeclaredMethod("shutdown", Boolean::class.javaPrimitiveType,
            String::class.java, kotlin.jvm.functions.Function0::class.java)
            .apply { isAccessible = true }.invoke(activity, false, "theme test", {})
        listener().onSessionActive(session)
        assertEquals(null, listener().currentNightMode)
        advance(60_000)
        verifyNoMoreInteractions(session)
    }

    @Test fun anOldSessionsQueuedCommandIsDroppedWhenANewSessionArrives() {
        val old = mock(AirPlaySession::class.java)
        val current = mock(AirPlaySession::class.java)
        listener().onSessionActive(old)
        listener().onSessionActive(current)
        commands.runAll()
        verifyNoMoreInteractions(old)
        verify(current, times(1)).setNightMode(true)
    }

    private fun listener(): AirPlaySessionListener = activity.javaClass
        .getDeclaredMethod("createSessionListener", Int::class.javaPrimitiveType)
        .apply { isAccessible = true }.invoke(activity, getField("restartGeneration")) as AirPlaySessionListener

    @Suppress("UNCHECKED_CAST")
    private fun streams() = getField("activeScreenStreamTypes") as MutableSet<Int>

    private fun mainPicture(rendered: Long = 1, streamType: Int = 110) {
        val sink = mock(AndroidMediaSink::class.java)
        `when`(sink.liveVideoCounters()).thenReturn(LiveVideoCounters(1, rendered, 0, 0))
        setField("sink", sink)
        streams().apply { clear(); add(streamType) }
        activity.javaClass.getDeclaredMethod("updateDebugOverlays").apply { isAccessible = true }.invoke(activity)
    }

    private fun advance(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        commands.runAll()
    }

    private fun refresh(mode: Int, source: ThemeModeDiagnostics.Source) {
        activity.javaClass.getDeclaredMethod("refreshConfiguration", Configuration::class.java, ThemeModeDiagnostics.Source::class.java)
            .apply { isAccessible = true }.invoke(activity, configuration(mode), source)
    }

    private fun configuration(mode: Int) = Configuration().apply { uiMode = mode }

    private fun getField(name: String): Any? = activity.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(activity)

    private fun setField(name: String, value: Any) {
        activity.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
    }
}
