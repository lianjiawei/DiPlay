package com.shilapi.xcertplay

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.drawable.ColorDrawable
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.provider.Settings
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.orchestration.CarPlayController
import com.shilapi.xcertplay.media.AndroidMediaSink
import java.time.Duration
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w600dp-h700dp")
class AdaptiveSettingsUiTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private var activity: DiPlayActivity? = null

    @Test
    @Config(sdk = [29], qualifiers = "en-w320dp-h600dp")
    fun englishSettingsDoNotEllipsizeVisibleTextOnNarrowScreens() {
        verifySettingsDoNotEllipsizeVisibleText("App language")
    }

    @Test
    @Config(sdk = [29], qualifiers = "zh-rCN-w320dp-h600dp-xhdpi")
    fun simplifiedChineseSettingsFitNarrowScreensWithLargeFonts() {
        RuntimeEnvironment.setFontScale(1.3f)
        AirPlayPersistence.saveAudioFocusEnabled(context, true)
        verifySettingsDoNotEllipsizeVisibleText("应用语言", AppLocale.SIMPLIFIED_CHINESE)
    }

    @Test
    @Config(sdk = [29], qualifiers = "zh-rCN-w1000dp-h700dp-xhdpi")
    fun simplifiedChineseSettingsFitExpandedScreensWithLargeFonts() {
        RuntimeEnvironment.setFontScale(1.3f)
        AirPlayPersistence.saveAudioFocusEnabled(context, true)
        verifySettingsDoNotEllipsizeVisibleText("应用语言", AppLocale.SIMPLIFIED_CHINESE)
    }

    private fun verifySettingsDoNotEllipsizeVisibleText(
        languageLabel: String,
        language: String = AppLocale.ENGLISH,
    ) {
        val screen = openSettings(language)
        assertEquals(languageLabel, screen.getString(R.string.language_app_language))

        fun verifyVisibleText() {
            layoutRoot(screen)
            for (view in texts(screen)) {
                if (view.visibility != View.VISIBLE) continue
                val lines = view.layout ?: continue
                for (line in 0 until lines.lineCount) {
                    assertEquals("Truncated localized label: ${view.text}", 0, lines.getEllipsisCount(line))
                }
            }
        }

        verifyVisibleText()
        for (category in SettingsCategory.entries.filter { it != SettingsCategory.OVERVIEW }) {
            ReflectionHelpers.callInstanceMethod<Unit>(
                screen, "openSettingsCategory",
                ReflectionHelpers.ClassParameter(SettingsCategory::class.java, category),
            )
            verifyVisibleText()
        }
    }

    @After fun tearDown() {
        activity?.finish()
        RuntimeEnvironment.setFontScale(1f)
        context.getSharedPreferences("diplay", 0).edit().clear().commit()
        context.getSharedPreferences("xcertplay_airplay", 0).edit().clear().commit()
    }

    @Test fun compactSettingsOpenOnAnEverydayDriverOverview() {
        val screen = openSettings()

        assertFalse(texts(screen).any { it.text == screen.getString(R.string.settings_overview) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.ready) })
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.settings_quick_settings) })
        assertFalse("The BYD setup guide must not appear in the Lincoln/Ford settings overview",
            texts(screen).any { it.text == screen.getString(R.string.setup_guide) })
    }

    @Test fun legacyLightPreferenceStillUsesDarkCanvasAndSystemBars() {
        AirPlayPersistence.saveAppAppearance(context, AppAppearance.LIGHT)
        val screen = openSettings()
        assertSame(DiPlayPalette.DARK, ReflectionHelpers.getField<DiPlayPalette>(screen, "palette"))
        assertEquals(DiPlayPalette.DARK.background, (screen.window.decorView.background as ColorDrawable).color)
        assertEquals(DiPlayPalette.DARK.systemBar, screen.window.navigationBarColor)
    }

    @Test fun appearanceShortcutsAreRemovedAndCarPlayDayNightStillSavesIndependently() {
        val screen = openSettings()
        assertFalse(descendants(screen.window.decorView).any { it.tag == "app_appearance_button" })
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.DISPLAY)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        assertFalse(texts(screen).any { it.text.startsWith(screen.getString(R.string.settings_app_appearance) + " · ") })
        texts(screen).filterIsInstance<Button>().single {
            it.text.startsWith(screen.getString(R.string.carplay_night_mode) + " · ")
        }.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val index = CarPlayNightMode.entries.indexOf(CarPlayNightMode.DAY)
        shadowOf(dialog).clickOnItem(index)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(CarPlayNightMode.DAY, AirPlayPersistence.loadCarPlayNightMode(screen))
        assertSame(DiPlayPalette.DARK, ReflectionHelpers.getField<DiPlayPalette>(screen, "palette"))
    }

    @Test @Config(sdk = [29], qualifiers = "en-w500dp-h400dp")
    fun legacyAppearanceAndCarPlayChangesDoNotRebuildThePageOrResetScroll() {
        val screen = openSettings()
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.DISPLAY)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        layoutRoot(screen)
        val scroll = ReflectionHelpers.getField<ScrollView>(screen, "rootScroll")
        scroll.scrollTo(0, scroll.getChildAt(0).height)
        val previousY = scroll.scrollY
        assertTrue(previousY > 0)
        for (legacy in AppAppearance.entries) {
            AirPlayPersistence.saveAppAppearance(screen, legacy)
            AirPlayPersistence.saveCarPlayNightMode(screen, CarPlayNightMode.DAY)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            assertSame(scroll, ReflectionHelpers.getField<ScrollView>(screen, "rootScroll"))
            assertEquals(previousY, scroll.scrollY)
            assertSame(DiPlayPalette.DARK, ReflectionHelpers.getField<DiPlayPalette>(screen, "palette"))
        }
    }

    @Test fun darkDialogPreservesEditsWhenLegacyAppearancePreferencesChange() {
        AirPlayPersistence.saveAppAppearance(context, AppAppearance.LIGHT)
        val screen = openSettings()
        DiPlayActivity::class.java.getDeclaredMethod("textInput", String::class.java, String::class.java,
            Boolean::class.javaPrimitiveType, Function1::class.java).apply { isAccessible = true }
            .invoke(screen, screen.getString(R.string.settings_search), "", false, { _: String -> })
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val input = descendants(dialog.window!!.decorView).filterIsInstance<EditText>().single()
        input.setText("display")
        AirPlayPersistence.saveAppAppearance(screen, AppAppearance.AUTO)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        assertTrue(dialog.isShowing)
        assertEquals("display", input.text.toString())
        assertEquals(R.style.Theme_Xcertplay_Dialog_Dark, screen.appDialogTheme())
    }

    @Config(qualifiers = "en-w700dp-h400dp-land")
    @Test fun fullSettingsOverrideIsIndependentAndCanBeDisabledFromDisplay() {
        val screen = openSettings()
        assertFalse(ReflectionHelpers.callInstanceMethod<Boolean>(screen, "isExpandedSettingsLayout"))
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.DISPLAY)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        fun settingsSwitch() = descendants(screen.window.decorView).filterIsInstance<Switch>()
            .single { it.contentDescription == screen.getString(R.string.settings_force_full_settings) }

        settingsSwitch().isChecked = true
        assertTrue(SettingsLayoutPreferences.forceFull(context))
        assertTrue(ReflectionHelpers.callInstanceMethod<Boolean>(screen, "isExpandedSettingsLayout"))

        settingsSwitch().isChecked = false
        assertFalse(SettingsLayoutPreferences.forceFull(context))
        assertFalse(ReflectionHelpers.callInstanceMethod<Boolean>(screen, "isExpandedSettingsLayout"))
    }

    @Config(qualifiers = "en-w400dp-h700dp-port")
    @Test fun portraitIgnoresFullSettingsOverrideWithoutClearingPreference() {
        SettingsLayoutPreferences.saveForceFull(context, true)
        val screen = openSettings()
        assertFalse(SettingsLayoutPreferences.isActive(screen))
        assertFalse(ReflectionHelpers.callInstanceMethod<Boolean>(screen, "isExpandedSettingsLayout"))
        assertTrue(SettingsLayoutPreferences.forceFull(context))
    }

    @Test @Config(qualifiers = "en-w400dp-h300dp-land")
    fun smallWindowsKeepTheOverrideButUseAReadableSingleColumn() {
        SettingsLayoutPreferences.saveForceFull(context, true)
        val screen = openSettings()
        assertTrue(SettingsLayoutPreferences.forceFull(screen))
        assertFalse(SettingsLayoutPreferences.isActive(screen))
        assertFalse(ReflectionHelpers.callInstanceMethod<Boolean>(screen, "isExpandedSettingsLayout"))
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h700dp-land")
    fun naturallyExpandedSettingsHideTheForceLayoutSwitch() {
        SettingsLayoutPreferences.saveForceFull(context, true)
        val screen = openSettings()
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.DISPLAY)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        assertFalse(descendants(screen.window.decorView).filterIsInstance<Switch>().any {
            it.contentDescription == screen.getString(R.string.settings_force_full_settings)
        })
    }

    @Test fun searchOpensTheCategoryThatOwnsTheSetting() {
        val screen = openSettings()
        val index = ReflectionHelpers.callInstanceMethod<List<Any>>(screen, "buildSettingsSearchIndex")
        val results = ReflectionHelpers.callInstanceMethod<List<Any>>(screen, "searchSettings",
            ReflectionHelpers.ClassParameter(List::class.java, index),
            ReflectionHelpers.ClassParameter(String::class.java, "FRAME rate"))
        val frameRate = results.single {
            ReflectionHelpers.getField<String>(it, "title") == screen.getString(R.string.frame_rate)
        }

        ReflectionHelpers.callInstanceMethod<Unit>(screen, "openSearchResult",
            ReflectionHelpers.ClassParameter(frameRate.javaClass, frameRate))

        assertEquals(SettingsCategory.DISPLAY, ReflectionHelpers.getField<SettingsCategory>(screen, "settingsCategory"))
        assertTrue(texts(screen).any { it.text.startsWith(screen.getString(R.string.frame_rate) + " · ") })
    }

    @Test fun chineseSearchRecognizesEverydaySynonymsWithoutChangingTheDestination() {
        val screen = openSettings(AppLocale.SIMPLIFIED_CHINESE)
        val index = ReflectionHelpers.callInstanceMethod<List<DiPlayActivity.SettingsSearchResult>>(screen, "buildSettingsSearchIndex")
        for ((query, target) in listOf(
            "仪表投屏" to R.string.settings_lincoln_cluster_navigation,
            "开机不弹出" to R.string.settings_background_start,
            "开机 不弹出" to R.string.settings_background_start,
            "车型" to R.string.settings_home_brand,
            "壁纸" to R.string.settings_vehicle_model,
            "导航 音量" to R.string.settings_navigation_ducking,
        )) {
            val results = ReflectionHelpers.callInstanceMethod<List<DiPlayActivity.SettingsSearchResult>>(screen, "searchSettings",
                ReflectionHelpers.ClassParameter(List::class.java, index),
                ReflectionHelpers.ClassParameter(String::class.java, query))
            assertTrue("Missing $query", results.any { it.title == screen.getString(target) })
        }
    }

    @Test fun duckingDetailsCanBeOpenedWhileDisabledWithoutChangingSavedTuning() {
        AirPlayPersistence.saveNavigationDuckingMedia(context, false)
        AirPlayPersistence.saveNavigationDuckDb(context, -12)
        val screen = openSettings()
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.AUDIO)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        fun detailButton() = descendants(screen.window.decorView).filterIsInstance<Button>().single {
            it.text.startsWith(screen.getString(R.string.settings_navigation_duck_amount) + " · ")
        }
        fun sectionVisibility() = ((detailButton().parent as View).parent as View).visibility
        assertEquals(View.GONE, sectionVisibility())
        texts(screen).filterIsInstance<Button>().single {
            it.text.startsWith(screen.getString(R.string.settings_duck_details) + " · ")
        }.performClick()
        assertEquals(View.VISIBLE, sectionVisibility())
        assertFalse(AirPlayPersistence.loadNavigationDuckingMedia(context))
        assertEquals(-12, AirPlayPersistence.loadNavigationDuckDb(context))
    }

    @Test fun searchingForFoldedDuckingControlExpandsItsSection() {
        val screen = openSettings(AppLocale.SIMPLIFIED_CHINESE)
        val index = ReflectionHelpers.callInstanceMethod<List<DiPlayActivity.SettingsSearchResult>>(screen, "buildSettingsSearchIndex")
        val target = index.single { it.title == screen.getString(R.string.settings_navigation_duck_amount) }
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "openSearchResult",
            ReflectionHelpers.ClassParameter(target.javaClass, target))
        assertEquals(SettingsCategory.AUDIO, ReflectionHelpers.getField<SettingsCategory>(screen, "settingsCategory"))
        val button = texts(screen).filterIsInstance<Button>().single {
            it.text.startsWith(screen.getString(R.string.settings_navigation_duck_amount) + " · ")
        }
        assertEquals(View.VISIBLE, ((button.parent as View).parent as View).visibility)
    }

    @Test fun connectionSubpageUsesSettingsTypographyAndChangingWirelessModeDoesNotStartAConnection() {
        AirPlayPersistence.saveWirelessEnabled(context, false)
        AirPlayPersistence.saveWirelessHotspotMode(context, WirelessHotspotMode.MANUAL)
        val screen = openSettings(AppLocale.SIMPLIFIED_CHINESE)
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.CONNECTION)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        val settingsTitleSize = texts(screen).single { it.text == screen.getString(R.string.connection) }.textSize
        ReflectionHelpers.setField(screen, "page", "connection")
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        val title = texts(screen).single { it.text == screen.getString(R.string.connection_setup) }
        assertEquals(settingsTitleSize, title.textSize, .01f)
        assertFalse(texts(screen).any {
            it.text == screen.getString(R.string.set_up_once_your_details_stay_saved_for_the_next_drive_cha)
        })
        var starts = 0
        screen.projectionStarter = { starts++; true }
        val direct = texts(screen).filterIsInstance<Button>().single { it.text == screen.getString(R.string.wifi_direct) }
        assertEquals((FidelitySettingsMetrics.ACTION_HEIGHT_DP * screen.resources.displayMetrics.density).toInt(),
            direct.minHeight)
        direct.performClick()
        assertEquals(WirelessHotspotMode.WIFI_P2P, AirPlayPersistence.loadWirelessHotspotMode(context))
        assertFalse(AirPlayPersistence.loadWirelessEnabled(context))
        assertEquals(0, starts)
    }

    // Android 7.1 and 9 too: the result list once called a PopupWindow method that Android 10 added.
    @Test
    @Config(sdk = [25, 28, 29])
    fun headerSearchBoxListsMatchesAsYouTypeAndOpensTheChosenSetting() {
        val screen = openSettings()
        fun box() = descendants(screen.window.decorView).filterIsInstance<EditText>()
            .single { it.contentDescription == screen.getString(R.string.settings_search) }
        assertTrue(descendants(screen.window.decorView).none { it is EditText })
        descendants(screen.window.decorView).single {
            it.contentDescription == screen.getString(R.string.settings_search)
        }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(box().hasFocus())

        val editor = box()
        box().setText("FRAME rate")
        shadowOf(Looper.getMainLooper()).idle()

        // Typing and clearing a query must keep the keyboard's original editor.
        assertSame(editor, box())
        box().setText("")
        shadowOf(Looper.getMainLooper()).idle()
        box().setText("FRAME rate")
        shadowOf(Looper.getMainLooper()).idle()
        assertSame(editor, box())
        assertEquals("FRAME rate", box().text.toString())
        assertTrue(box().hasFocus())
        val popup = ReflectionHelpers.getField<PopupWindow>(screen, "settingsSearchPopup")
        assertTrue(popup.isShowing)
        // The list's position is worked out in screen coordinates, so it is laid out in the screen.
        assertTrue(ReflectionHelpers.getField<Boolean>(popup, "mLayoutInScreen"))
        val row = descendants(popup.contentView).first {
            it.isClickable && it.contentDescription?.startsWith(screen.getString(R.string.frame_rate) + ", ") == true
        }
        row.performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(popup.isShowing)
        assertEquals(SettingsCategory.DISPLAY, ReflectionHelpers.getField<SettingsCategory>(screen, "settingsCategory"))
        assertTrue(texts(screen).any { it.text.startsWith(screen.getString(R.string.frame_rate) + " · ") })
        assertTrue(descendants(screen.window.decorView).none { it is EditText })
    }

    @Test fun backClosesAnOpenSearchBeforeLeavingSettings() {
        val screen = openSettings()
        fun box() = descendants(screen.window.decorView).filterIsInstance<EditText>()
            .single { it.contentDescription == screen.getString(R.string.settings_search) }
        descendants(screen.window.decorView).single {
            it.contentDescription == screen.getString(R.string.settings_search)
        }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        box().setText("no such setting zz")
        shadowOf(Looper.getMainLooper()).idle()
        val popup = ReflectionHelpers.getField<PopupWindow>(screen, "settingsSearchPopup")
        assertTrue(descendants(popup.contentView).filterIsInstance<TextView>()
            .any { it.text == screen.getString(R.string.settings_search_empty) })

        screen.onBackPressedDispatcher.onBackPressed()

        assertEquals("settings", ReflectionHelpers.getField<String>(screen, "page"))
        assertFalse(popup.isShowing)
        assertTrue(descendants(screen.window.decorView).none { it is EditText })
        screen.onBackPressedDispatcher.onBackPressed()
        assertEquals("home", ReflectionHelpers.getField<String>(screen, "page"))
    }

    @Test fun rebuiltSearchFieldsDoNotLeaveLayoutListenersOnTheWindow() {
        val screen = openSettings()
        descendants(screen.window.decorView).single {
            it.contentDescription == screen.getString(R.string.settings_search)
        }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        fun globalLayoutListeners(): Int {
            val listeners = ReflectionHelpers.getField<Any?>(screen.window.decorView.viewTreeObserver, "mOnGlobalLayoutListeners")
                ?: return 0
            return ReflectionHelpers.callInstanceMethod<Int>(listeners, "size")
        }
        val before = globalLayoutListeners()
        repeat(5) {
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(descendants(screen.window.decorView).any { it is EditText })
        assertEquals(before, globalLayoutListeners())
    }

    @Test
    @Config(qualifiers = "en-w900dp-h600dp-land")
    fun backCollapsesAnEmptySearchAndFullLayoutKeepsItsIconOnlyAction() {
        val screen = openSettings()
        val button = descendants(screen.window.decorView).single {
            it.contentDescription == screen.getString(R.string.settings_search)
        }
        assertTrue(button is android.widget.ImageButton)
        button.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(descendants(screen.window.decorView).any { it is EditText && it.hasFocus() })
        screen.onBackPressedDispatcher.onBackPressed()
        assertEquals("settings", ReflectionHelpers.getField<String>(screen, "page"))
        assertTrue(descendants(screen.window.decorView).none { it is EditText })
        assertTrue(descendants(screen.window.decorView).single {
            it.contentDescription == screen.getString(R.string.settings_search)
        }.hasFocus())
    }

    @Test
    @Config(qualifiers = "en-w500dp-h400dp-land")
    fun compactSearchHasALargeSquareTargetAndCollapsesAfterBack() {
        val screen = openSettings()
        fun search() = descendants(screen.window.decorView).single {
            it.contentDescription == screen.getString(R.string.settings_search)
        }
        assertTrue(search() is android.widget.ImageButton)
        assertEquals(search().layoutParams.width, search().layoutParams.height)
        assertTrue(search().layoutParams.height >= GlassChrome.MIN_TARGET_DP * screen.resources.displayMetrics.density)
        search().performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(search() is EditText)
        screen.onBackPressedDispatcher.onBackPressed()
        assertTrue(search() is android.widget.ImageButton)
        assertEquals("settings", ReflectionHelpers.getField<String>(screen, "page"))
    }

    @Test
    @Config(shadows = [HotspotSearchProbe::class])
    fun hotspotSearchIndexesItsAsyncCardWithoutStartingAnAdbProbe() {
        installBydSettingsPackage()
        AirPlayPersistence.saveWirelessHotspotMode(context, WirelessHotspotMode.MANUAL)
        HotspotSearchProbe.workers.clear()
        HotspotSearchProbe.entered = CountDownLatch(1)
        val screen = openSettings()
        val index = ReflectionHelpers.callInstanceMethod<List<DiPlayActivity.SettingsSearchResult>>(
            screen, "buildSettingsSearchIndex")
        val result = index.single { it.title == screen.getString(R.string.auto_car_hotspot_title) }

        assertEquals(SettingsCategory.CONNECTION, result.category)
        assertTrue("Building search metadata must not contact ADB", HotspotSearchProbe.workers.isEmpty())
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.auto_car_hotspot_title) })

        ReflectionHelpers.callInstanceMethod<Unit>(screen, "openSearchResult",
            ReflectionHelpers.ClassParameter(result.javaClass, result))
        assertTrue(HotspotSearchProbe.entered.await(3, TimeUnit.SECONDS))
        val worker = HotspotSearchProbe.workers.single()
        worker.join(3_000)
        assertFalse(worker.isAlive)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(SettingsCategory.CONNECTION,
            ReflectionHelpers.getField<SettingsCategory>(screen, "settingsCategory"))
        assertEquals(1, descendants(screen.window.decorView).filterIsInstance<Switch>().count {
            it.contentDescription == screen.getString(R.string.auto_car_hotspot_title)
        })
    }

    @Test
    @Config(shadows = [HotspotSearchProbe::class])
    fun hotspotSearchKeepsTheCarHotspotAudienceGateAndNeedsNoAdbOffBydUnits() {
        installBydSettingsPackage()
        AirPlayPersistence.saveWirelessHotspotMode(context, WirelessHotspotMode.EXISTING_WIFI)
        HotspotSearchProbe.workers.clear()
        HotspotSearchProbe.entered = CountDownLatch(1)
        val screen = openSettings()
        fun index() = ReflectionHelpers.callInstanceMethod<List<DiPlayActivity.SettingsSearchResult>>(
            screen, "buildSettingsSearchIndex")
        val title = screen.getString(R.string.auto_car_hotspot_title)

        assertFalse(index().any { it.title == title })
        AirPlayPersistence.saveWirelessHotspotMode(context, WirelessHotspotMode.MANUAL)
        shadowOf(context.packageManager).removePackage("com.byd.carsettings")
        // Other head units up to Android 10 get the switch through "Modify system settings" access instead of ADB.
        assertEquals(SettingsCategory.CONNECTION, index().single { it.title == title }.category)
        assertTrue(HotspotSearchProbe.workers.isEmpty())
    }

    @Test
    @Config(sdk = [25, 33], shadows = [HotspotSearchProbe::class])
    fun hotspotSwitchStaysHiddenOffBydUnitsWhereAndroidLetsNoAppStartTethering() {
        AirPlayPersistence.saveWirelessHotspotMode(context, WirelessHotspotMode.MANUAL)
        HotspotSearchProbe.workers.clear()
        HotspotSearchProbe.entered = CountDownLatch(1)
        val screen = openSettings()
        val index = ReflectionHelpers.callInstanceMethod<List<DiPlayActivity.SettingsSearchResult>>(
            screen, "buildSettingsSearchIndex")
        assertFalse(index.any { it.title == screen.getString(R.string.auto_car_hotspot_title) })
    }

    @Test fun cardControlsKeepConsistentRowAndActionHeightsAndGaps() {
        val screen = openSettings()
        descendants(screen.window.decorView)
            .first { it.contentDescription == screen.getString(R.string.settings_open_category,
                screen.getString(R.string.settings_display)) }
            .performClick()
        val density = screen.resources.displayMetrics.density
        fun dp(value: Int) = Math.round(value * density)
        val scroll = ReflectionHelpers.getField<ScrollView>(screen, "rootScroll")

        val buttons = descendants(scroll).filterIsInstance<android.widget.Button>()
            .filter { it !is Switch && (it.parent as? LinearLayout)?.orientation == LinearLayout.VERTICAL }
            .toList()

        assertTrue(buttons.size >= 4)
        layoutRoot(screen)
        buttons.forEach { button ->
            val lp = button.layoutParams as LinearLayout.LayoutParams
            val row = ReflectionHelpers.getField<Boolean>(button, "rowPresentation")
            val expectedHeight = dp(if (row) FidelitySettingsMetrics.SETTING_ROW_DP
                else FidelitySettingsMetrics.ACTION_HEIGHT_DP)
            assertEquals(button.text.toString(), ViewGroup.LayoutParams.WRAP_CONTENT, lp.height)
            assertEquals(button.text.toString(), expectedHeight, button.minHeight)
            assertTrue("Controls retain their touch target", expectedHeight >= dp(GlassChrome.MIN_TARGET_DP))
            if (generateSequence<View>(button) { it.parent as? View }.all { it.visibility == View.VISIBLE }) {
                assertTrue(button.text.toString(), button.height >= expectedHeight)
            }
            assertEquals(button.text.toString(), 0, lp.topMargin)
            assertTrue(button.text.toString(), lp.bottomMargin in setOf(0, dp(6),
                dp(FidelitySettingsMetrics.CONTROL_GAP_DP), dp(GlassChrome.CONTROL_GAP_DP)))
        }
        val page = scroll.getChildAt(0)
        assertFalse(descendants(scroll).any { it.tag == "spacer" && it.parent !== page })
    }

    @Test fun searchNamesOpenTheirOwnCategoryNotACardThatLinksToIt() {
        val screen = openSettings()
        val index = ReflectionHelpers.callInstanceMethod<List<Any>>(screen, "buildSettingsSearchIndex")
        val advanced = index.single { ReflectionHelpers.getField<String>(it, "title") == screen.getString(R.string.settings_advanced) }

        assertEquals(SettingsCategory.ADVANCED, ReflectionHelpers.getField<SettingsCategory>(advanced, "category"))
    }

    @Test fun aRowBeforeAButtonKeepsTheGap() {
        val screen = openSettings()
        descendants(screen.window.decorView)
            .first { it.contentDescription == screen.getString(R.string.settings_open_category,
                screen.getString(R.string.settings_vehicle)) }
            .performClick()
        val chooseImage = texts(screen).single { it.text == screen.getString(R.string.choose_image) }
        val card = chooseImage.parent as LinearLayout
        val preview = card.getChildAt(card.indexOfChild(chooseImage) - 1)

        assertEquals(Math.round(12 * screen.resources.displayMetrics.density),
            (preview.layoutParams as LinearLayout.LayoutParams).bottomMargin)
    }

    @Test fun tappingAToggleRowChangesTheSetting() {
        AirPlayPersistence.saveHideTopBar(context, false)
        AirPlayPersistence.saveHideBottomBar(context, false)
        val screen = openSettings()
        val fullScreen = descendants(screen.window.decorView).filterIsInstance<Switch>()
            .single { it.contentDescription == screen.getString(R.string.full_screen) }

        (fullScreen.parent as View).performClick()

        assertTrue(fullScreen.isChecked)
        assertTrue(AirPlayPersistence.loadHideTopBar(context))
    }

    @Test fun compactDetailReturnsToOverviewBeforeLeavingSettings() {
        val screen = openSettings()
        descendants(screen.window.decorView)
            .single { it.contentDescription == screen.getString(R.string.settings_open_category,
                screen.getString(R.string.settings_display)) }
            .performClick()
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.display_and_performance) })

        screen.onBackPressedDispatcher.onBackPressed()

        assertTrue(texts(screen).any { it.text == screen.getString(R.string.settings_quick_settings) })
    }

    @Test fun openingACompactCategoryAlwaysStartsAtTheTop() {
        val screen = openSettings()
        val firstScroll = descendants(screen.window.decorView).filterIsInstance<ScrollView>().single()
        firstScroll.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY),
        )
        firstScroll.layout(0, 0, 600, 700)
        firstScroll.scrollTo(0, 400)
        assertTrue(firstScroll.scrollY > 0)

        descendants(screen.window.decorView)
            .single { it.contentDescription == screen.getString(R.string.settings_open_category,
                screen.getString(R.string.settings_display)) }
            .performClick()

        val detailScroll = descendants(screen.window.decorView).filterIsInstance<ScrollView>().single()
        assertEquals(0, detailScroll.scrollY)
    }

    @Test fun quickFullScreenChangesBothExistingPreferencesTogether() {
        AirPlayPersistence.saveHideTopBar(context, false)
        AirPlayPersistence.saveHideBottomBar(context, false)
        val screen = openSettings()
        val fullScreen = descendants(screen.window.decorView).filterIsInstance<Switch>()
            .single { it.contentDescription == screen.getString(R.string.full_screen) }

        fullScreen.performClick()

        assertTrue(AirPlayPersistence.loadHideTopBar(context))
        assertTrue(AirPlayPersistence.loadHideBottomBar(context))
        assertEquals(true, fullScreen.isChecked)
    }

    @Test fun systemBackFromConnectionSetupReturnsToConnectionSettings() {
        val screen = openConnectionSetupFromSettings()

        screen.onBackPressedDispatcher.onBackPressed()

        assertEquals("settings", ReflectionHelpers.getField<String>(screen, "page"))
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.connection_setup) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.settings_quick_settings) })
    }

    @Test fun toolbarBackFromConnectionSetupReturnsToConnectionSettings() {
        val screen = openConnectionSetupFromSettings()

        texts(screen).single { it.text == screen.getString(R.string.back) }.performClick()

        assertEquals("settings", ReflectionHelpers.getField<String>(screen, "page"))
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.connection_setup) })
    }

    @Test fun connectionSetupOpenedDirectlyStillReturnsHome() {
        val screen = Robolectric.buildActivity(
            DiPlayActivity::class.java,
            Intent(context, DiPlayActivity::class.java).putExtra("page", "connection"),
        ).setup().get().also { activity = it }

        screen.onBackPressedDispatcher.onBackPressed()

        assertEquals("home", ReflectionHelpers.getField<String>(screen, "page"))
    }

    @Test fun advancedContainsOnlyExpertSections() {
        val screen = openSettings()
        descendants(screen.window.decorView)
            .single { candidate ->
                candidate.contentDescription == screen.getString(
                    R.string.settings_open_category,
                    screen.getString(R.string.settings_advanced),
                ) && descendants(candidate).filterIsInstance<TextView>().count() == 2
            }
            .performClick()

        assertTrue(texts(screen).any { it.text == screen.getString(R.string.settings_advanced_caution_title) })
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.carplay_map_on_instrument_cluster_experimental) })
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.advanced_vehicle_data) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.automatic_connection) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.display_and_performance) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.audio_routing) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.location) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.diagnostics) })
    }

    @Test fun displayOpensPictureAdjustments() {
        val screen = openSettings()
        descendants(screen.window.decorView)
            .single { it.contentDescription == screen.getString(R.string.settings_open_category,
                screen.getString(R.string.settings_display)) }
            .performClick()

        assertTrue(texts(screen).any { it.text == screen.getString(R.string.picture_adjustments) })
    }

    @Test fun settingsLiveWhereDriversLookForThem() {
        val screen = openSettings()
        fun visibleIn(category: Int): List<CharSequence> {
            descendants(screen.window.decorView).first { candidate ->
                candidate.contentDescription == screen.getString(R.string.settings_open_category, screen.getString(category))
            }.performClick()
            return texts(screen).map { it.text }.toList().also { screen.onBackPressedDispatcher.onBackPressed() }
        }
        fun text(id: Int) = screen.getString(id)

        val display = visibleIn(R.string.settings_display)
        val audio = visibleIn(R.string.audio)
        val vehicle = visibleIn(R.string.settings_vehicle)
        val advanced = visibleIn(R.string.settings_advanced)
        val connection = visibleIn(R.string.connection)

        assertTrue(vehicle.any { it.startsWith(text(R.string.settings_vehicle_model)) })
        assertFalse(display.any { it.startsWith(text(R.string.settings_vehicle_model)) })
        assertTrue(vehicle.any { it.startsWith(text(R.string.settings_home_brand)) })
        listOf(display, audio, advanced, connection).forEach { category ->
            assertFalse(category.any { it.startsWith(text(R.string.settings_home_brand)) })
        }

        assertTrue(display.any { it.startsWith(text(R.string.carplay_dock)) })
        assertFalse(vehicle.any { it.startsWith(text(R.string.carplay_dock)) })

        assertTrue(connection.any { it.startsWith(text(R.string.settings_usb_charging)) })
        assertFalse(advanced.any { it.startsWith(text(R.string.settings_usb_charging)) })
        assertTrue(audio.any { it.startsWith(text(R.string.settings_navigation_attenuation)) })
        assertFalse(advanced.any { it.startsWith(text(R.string.settings_navigation_attenuation)) })
        assertTrue(audio.any { it.startsWith(text(R.string.settings_music_buffer_wireless)) })
        assertTrue(audio.any { it.startsWith(text(R.string.settings_music_buffer_wired)) })
        listOf(R.string.main_buffered_audio, R.string.settings_car_bluetooth_audio, R.string.efficient_video, R.string.smooth_video, R.string.settings_direct_video_output, R.string.settings_low_latency_decoder, R.string.call_echo_cancellation, R.string.call_voice_filter, R.string.settings_disable_media_key_audio_focus, R.string.contrib_audio_home_toggle_audio_focus).forEach {
            assertTrue(text(it), text(it) in advanced)
            assertFalse(text(it), text(it) in audio)
        }
        assertTrue(text(R.string.right_hand_drive) in vehicle)
        assertTrue(text(R.string.car_button_in_carplay) in vehicle)
        assertTrue(text(R.string.wheel_siri_key) in vehicle)
        assertTrue(text(R.string.settings_wheel_keys) in vehicle)
        assertTrue(text(R.string.settings_navigation_wheel_volume) in advanced)
        assertFalse(text(R.string.settings_navigation_wheel_volume) in audio)
        assertFalse(text(R.string.settings_navigation_wheel_volume) in vehicle)
        assertTrue(text(R.string.settings_ambient_title) in advanced)
        assertFalse(text(R.string.settings_ambient_title) in audio)
        assertFalse(text(R.string.settings_ambient_title) in vehicle)
        assertFalse(text(R.string.settings_ambient_title) in display)
        assertTrue(text(R.string.settings_home_card_media) in advanced)
        assertFalse(text(R.string.settings_home_card_media) in display)
        assertTrue(text(R.string.side_panel) in advanced)
        assertFalse(display.any { it.startsWith(text(R.string.settings_app_appearance)) })
        assertFalse(audio.any { it.startsWith(text(R.string.settings_app_appearance)) })
        assertFalse(vehicle.any { it.startsWith(text(R.string.settings_app_appearance)) })
        assertFalse(advanced.any { it.startsWith(text(R.string.settings_app_appearance)) })
        listOf(R.string.main_buffered_audio, R.string.efficient_video, R.string.smooth_video, R.string.settings_direct_video_output, R.string.settings_low_latency_decoder, R.string.call_echo_cancellation, R.string.call_voice_filter, R.string.settings_disable_media_key_audio_focus, R.string.right_hand_drive, R.string.car_button_in_carplay,
            R.string.side_panel, R.string.split_screen_areas, R.string.carplay_rotation).forEach {
            assertFalse(text(it), text(it) in display)
        }
    }

    @Test fun backgroundStartDependsOnBootAutoStartAndPreservesItsChoice() {
        AirPlayPersistence.saveBackgroundStartOnBoot(context, true)
        AirPlayPersistence.saveAutoStartOnBoot(context, false)
        val screen = openSettings(AppLocale.SIMPLIFIED_CHINESE)
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.CONNECTION)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        fun control(id: Int) = descendants(screen.window.decorView).filterIsInstance<Switch>()
            .single { it.contentDescription == screen.getString(id) }
        val background = control(R.string.settings_background_start)
        assertFalse(background.isEnabled)
        assertTrue(background.isChecked)
        (background.parent as View).performClick()
        assertTrue(AirPlayPersistence.loadBackgroundStartOnBoot(context))
        (control(R.string.open_after_the_car_starts).parent as View).performClick()
        assertTrue(control(R.string.settings_background_start).isEnabled)
        assertTrue(control(R.string.settings_background_start).isChecked)
        (control(R.string.open_after_the_car_starts).parent as View).performClick()
        assertFalse(control(R.string.settings_background_start).isEnabled)
        assertTrue(AirPlayPersistence.loadBackgroundStartOnBoot(context))
    }

    @Test fun navigationAttenuationSliderSavesAndUpdatesActiveAudioWithoutReconnect() {
        val screen = openSettings()
        val session = mock(CarPlayController::class.java)
        val sink = mock(AndroidMediaSink::class.java)
        var disconnects = 0
        CarPlayBackgroundSession.store(session, sink, 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) { disconnects++ }
        CarPlayBackgroundSession.active = true
        try {
            PendingReconnect.clear()
            ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.AUDIO)
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            val slider = openSlider(screen, R.string.settings_navigation_attenuation)
            assertEquals(20, slider.max)
            assertEquals(20, slider.progress)
            val listener = SeekBar::class.java.getDeclaredField("mOnSeekBarChangeListener")
                .apply { isAccessible = true }.get(slider) as SeekBar.OnSeekBarChangeListener
            slider.progress = 7
            listener.onProgressChanged(slider, 7, true)
            assertEquals(-13, AirPlayPersistence.loadNavigationAudioAttenuationDb(context))
            verify(sink).setNavigationAttenuationDb(-13)
            assertFalse(PendingReconnect.isPending(session))
            assertEquals(0, disconnects)
            assertSame(session, CarPlayBackgroundSession.snapshot()?.controller)
        } finally {
            CarPlayBackgroundSession.clear()
            PendingReconnect.clear()
        }
    }

    @Test @Config(sdk = [29], qualifiers = "zh-rCN-w320dp-h600dp")
    fun navigationSliderScreenshotCompactChineseLargeFont() =
        captureNavigationSlider("compact-zh", 1.3f, AppLocale.SIMPLIFIED_CHINESE)

    @Test @Config(sdk = [29], qualifiers = "en-w1000dp-h700dp")
    fun navigationSliderScreenshotExpandedLargeFont() = captureNavigationSlider("expanded-en", 1.3f)

    @Test @Config(sdk = [29], qualifiers = "zh-rCN-w320dp-h600dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun clusterCompatibilityScreenshotCompactChineseLargeFont() =
        captureClusterCompatibility("compact-zh", AppLocale.SIMPLIFIED_CHINESE)

    @Test @Config(sdk = [29], qualifiers = "en-w1000dp-h700dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun clusterCompatibilityScreenshotExpandedEnglishLargeFont() =
        captureClusterCompatibility("expanded-en", AppLocale.ENGLISH)

    @Test @Config(sdk = [29], qualifiers = "zh-rCN-w1320dp-h600dp-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun clusterCompatibilityScreenshotHuaweiPhone() =
        captureClusterCompatibility("huawei-2640x1200-zh", AppLocale.SIMPLIFIED_CHINESE, 1f)

    @Test @Config(sdk = [29], qualifiers = "zh-rCN-w960dp-h540dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun clusterSettingsScreenshotLincolnChinese() =
        captureClusterCompatibility("lincoln-1920x1080-zh", AppLocale.SIMPLIFIED_CHINESE)

    private fun captureClusterCompatibility(name: String, language: String, fontScale: Float = 1.3f) {
        RuntimeEnvironment.setFontScale(fontScale)
        com.shilapi.xcertplay.lincoln.LincolnClusterSettings.setRotateRoad(context, false)
        val screen = openSettings(language)
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.NAVIGATION)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        layoutRoot(screen)
        val title = screen.getString(R.string.settings_lincoln_cluster_enhanced_navigation)
        val switch = texts(screen).single { it.text == title }
        val layout = requireNotNull(switch.layout)
        assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.settings_lincoln_cluster_navigation) })
        val road = texts(screen).single { it.text == screen.getString(R.string.settings_lincoln_rotate_road) }
        assertFalse(texts(screen).any { it.text.toString().contains("navSent=") })
        assertFalse(texts(screen).any { it.text.toString().contains("com.baidu.xiaoduos.instrumentcluster") })
        val scroll = ReflectionHelpers.getField<ScrollView>(screen, "rootScroll")
        val content = scroll.getChildAt(0)
        val bitmap = Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888)
        try {
            content.draw(Canvas(bitmap))
            val output = Paths.get("build/reports/lincoln-cluster-ui/$name.png")
            Files.createDirectories(output.parent)
            Files.newOutputStream(output).use { stream ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally { bitmap.recycle() }
        val card = road.parent.parent.parent as View
        val cardImage = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
        try {
            card.draw(Canvas(cardImage))
            val output = Paths.get("build/reports/lincoln-cluster-ui/$name-card.png")
            Files.createDirectories(output.parent)
            Files.newOutputStream(output).use { stream ->
                assertTrue(cardImage.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally { cardImage.recycle() }
    }

    @Test fun clusterSettingsShowControlsWithoutDiagnosticCounters() {
        val screen = openSettings(AppLocale.SIMPLIFIED_CHINESE)
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.NAVIGATION)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        for (id in listOf(R.string.settings_lincoln_cluster_navigation, R.string.settings_lincoln_rotate_road,
            R.string.settings_lincoln_cluster_enhanced_navigation, R.string.settings_lincoln_cluster_music,
            R.string.settings_lincoln_cluster_remaining)) {
            assertTrue("Missing cluster control ${screen.getString(id)}", texts(screen).any { it.text == screen.getString(id) })
        }
        assertFalse(texts(screen).any { it.text.toString().contains("navSent=") })
        assertFalse(texts(screen).any { it.text.toString().contains("com.baidu.xiaoduos.instrumentcluster") })
    }

    @Test @Config(sdk = [29], qualifiers = "zh-rCN-w960dp-h540dp-land-xhdpi")
    fun simplifiedChineseSettingsUseCleanTitles() = verifyCleanSettingsTitles(
        AppLocale.SIMPLIFIED_CHINESE, "独立音乐窗口", "独立音乐窗口字号",
        "长路名分段显示", "仪表剩余里程/时间",
    )

    @Test @Config(sdk = [29], qualifiers = "en-w1000dp-h700dp")
    fun englishSettingsUseCleanTitles() = verifyCleanSettingsTitles(
        AppLocale.ENGLISH, "Independent music window", "Independent music window text size",
        "Rotate long road names", "Cluster remaining distance/time",
    )

    private fun verifyCleanSettingsTitles(
        language: String, music: String, musicSize: String, road: String, remaining: String,
    ) {
        val screen = openSettings(language)
        val unwantedSuffix = Regex("(?:（[^）]*实验性[^）]*）|\\([^)]*experimental[^)]*\\))$", RegexOption.IGNORE_CASE)
        val genericRemark = Regex("实验性|\\bexperimental\\b", RegexOption.IGNORE_CASE)
        for (category in SettingsCategory.entries) {
            ReflectionHelpers.setField(screen, "settingsCategory", category)
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            descendants(screen.window.decorView).forEach { view ->
                listOf((view as? TextView)?.text, view.contentDescription).filterNotNull().forEach { label ->
                    assertFalse("Unexpected experimental suffix in $category: $label", unwantedSuffix.containsMatchIn(label))
                    if (category != SettingsCategory.ABOUT) {
                        assertFalse("Unexpected generic remark in $category: $label", genericRemark.containsMatchIn(label))
                    }
                }
            }
        }

        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.NAVIGATION)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        assertTrue(texts(screen).any { it.text.toString() == road })
        assertTrue(texts(screen).any { it.text.toString() == remaining })
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.ADVANCED)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        assertTrue(texts(screen).any { it.text.toString() == music })
        assertTrue(texts(screen).any { it.text.toString().startsWith("$musicSize · ") })
        val index = ReflectionHelpers.callInstanceMethod<List<DiPlayActivity.SettingsSearchResult>>(screen, "buildSettingsSearchIndex")
        assertTrue(index.any { it.title == music && it.category == SettingsCategory.ADVANCED })
    }

    @Test fun longRoadRotationIsAnIndependentImmediatelySavedClusterSetting() {
        com.shilapi.xcertplay.lincoln.LincolnClusterSettings.setRotateRoad(context, false)
        val screen = openSettings(AppLocale.SIMPLIFIED_CHINESE)
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.NAVIGATION)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        val setting = descendants(screen.window.decorView).filterIsInstance<Switch>()
            .single { it.contentDescription == screen.getString(R.string.settings_lincoln_rotate_road) }
        assertFalse(setting.isChecked)
        setting.performClick()
        assertTrue(com.shilapi.xcertplay.lincoln.LincolnClusterSettings.rotateRoad(context))
        assertFalse(com.shilapi.xcertplay.lincoln.LincolnClusterSettings.enhancedNavigation(context))
        com.shilapi.xcertplay.lincoln.LincolnClusterSettings.setRotateRoad(context, false)
    }

    @Test fun musicWindowPreferenceWaitsForReconnectWithoutStoppingTheSession() {
        MusicWindowSettings.setEnabled(context, false)
        SidePanelSettings.setEnabled(context, false)
        val screen = openSettings(AppLocale.SIMPLIFIED_CHINESE)
        val session = mock(CarPlayController::class.java)
        var stops = 0
        CarPlayBackgroundSession.store(session, mock(AndroidMediaSink::class.java), 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) { stops++ }
        CarPlayBackgroundSession.active = true
        try {
            PendingReconnect.clear()
            ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.ADVANCED)
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            val setting = descendants(screen.window.decorView).filterIsInstance<Switch>()
                .single { it.contentDescription == screen.getString(R.string.settings_music_window) }
            assertFalse(setting.isChecked)
            setting.performClick()
            assertTrue(MusicWindowSettings.enabled(context))
            assertFalse(SidePanelSettings.enabled(context))
            assertTrue(PendingReconnect.isPending(session))
            assertEquals(0, stops)
            assertSame(session, CarPlayBackgroundSession.snapshot()?.controller)
        } finally {
            MusicWindowSettings.setEnabled(context, false)
            CarPlayBackgroundSession.clear()
            PendingReconnect.clear()
        }
    }

    @Test @Config(sdk = [29], qualifiers = "zh-rCN-w320dp-h600dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun musicWindowSettingsScreenshotCompactChineseLargeFont() =
        captureMusicWindowSettings("compact-zh", AppLocale.SIMPLIFIED_CHINESE)

    @Test @Config(sdk = [29], qualifiers = "en-w1000dp-h700dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun musicWindowSettingsScreenshotExpandedEnglishLargeFont() =
        captureMusicWindowSettings("expanded-en", AppLocale.ENGLISH)

    @Test @Config(sdk = [29], qualifiers = "zh-rCN-w960dp-h540dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun musicWindowSettingsScreenshotLincolnChinese() =
        captureMusicWindowSettings("lincoln-1920x1080-zh", AppLocale.SIMPLIFIED_CHINESE)

    private fun captureMusicWindowSettings(name: String, language: String) {
        RuntimeEnvironment.setFontScale(1.3f)
        MusicWindowSettings.setEnabled(context, false)
        MusicWindowSettings.setTextScaleStep(context, 2)
        val screen = openSettings(language)
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.ADVANCED)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        layoutRoot(screen)
        val title = texts(screen).single { it.text == screen.getString(R.string.settings_music_window) }
        val layout = requireNotNull(title.layout)
        assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
        assertTrue(texts(screen).any { it.text.startsWith(screen.getString(R.string.settings_music_window_text_size) + " · ") })
        val row = title.parent.parent as View
        val card = row.parent as View
        val content = ReflectionHelpers.getField<ScrollView>(screen, "rootScroll").getChildAt(0)
        for ((suffix, view) in listOf("page" to content, "control" to row, "card" to card)) {
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(bitmap))
                val output = Paths.get("build/reports/music-window-settings-ui/$name-$suffix.png")
                Files.createDirectories(output.parent)
                Files.newOutputStream(output).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        }
    }

    @Test @Config(sdk = [29], qualifiers = "zh-rCN-w320dp-h600dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cornerRadiusScreenshotCompactLargeFont() =
        captureCornerRadius("compact-zh", AppLocale.SIMPLIFIED_CHINESE)

    @Test @Config(sdk = [29], qualifiers = "en-w1000dp-h700dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun cornerRadiusScreenshotExpandedLargeFont() = captureCornerRadius("expanded-en")

    private fun captureCornerRadius(name: String, language: String = AppLocale.ENGLISH) {
        RuntimeEnvironment.setFontScale(1.3f)
        val screen = openSettings(language)
        for ((category, titleId, prefix) in listOf(
            Triple(SettingsCategory.DISPLAY, R.string.settings_carplay_corner_radius, "corner"),
            Triple(SettingsCategory.ADVANCED, R.string.settings_home_card_media, "home-card"),
        )) {
            ReflectionHelpers.setField(screen, "settingsCategory", category)
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            layoutRoot(screen)
            val title = texts(screen).single { if (prefix == "corner") it is Button && it.text.startsWith(screen.getString(titleId) + " · ") else it.text == screen.getString(titleId) }
            val scroll = ReflectionHelpers.getField<ScrollView>(screen, "rootScroll")
            val content = scroll.getChildAt(0)
            val layout = requireNotNull(title.layout)
            assertTrue("The setting title must wrap without truncation",
                (0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
            // Capture the entire scroll content: Robolectric's scroll shadow does not render
            // the viewport offset. The second image shows the new control at its actual size.
            val control = if (prefix == "corner") title else title.parent.parent as View
            for ((suffix, view) in listOf("page" to content, "control" to control)) {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(bitmap))
                    val output = Paths.get("build/reports/corner-radius-ui/$prefix-$name-$suffix.png")
                    Files.createDirectories(output.parent)
                    Files.newOutputStream(output).use { stream ->
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                    }
                } finally { bitmap.recycle() }
            }
        }
    }

    private fun openSlider(screen: DiPlayActivity, title: Int): SeekBar {
        descendants(screen.window.decorView).filterIsInstance<Button>().single {
            it.text.startsWith(screen.getString(title) + " · ")
        }.performClick()
        return descendants(ShadowAlertDialog.getLatestAlertDialog().window!!.decorView).filterIsInstance<SeekBar>().single()
    }

    private fun captureNavigationSlider(
        name: String,
        fontScale: Float,
        language: String = AppLocale.ENGLISH,
    ) {
        RuntimeEnvironment.setFontScale(fontScale)
        val screen = openSettings(language)
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.AUDIO)
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        layoutRoot(screen)
        val slider = openSlider(screen, R.string.settings_navigation_attenuation)
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val decor = dialog.window!!.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(screen.resources.displayMetrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(screen.resources.displayMetrics.heightPixels, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        val rectangle = Rect()
        assertTrue("Navigation volume slider should be visible", slider.getGlobalVisibleRect(rectangle))
        assertTrue(rectangle.height() >= slider.height / 2)
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        try {
            decor.draw(Canvas(bitmap))
            val output = Paths.get("build/reports/navigation-audio-ui/$name.png")
            Files.createDirectories(output.parent)
            Files.newOutputStream(output).use { stream ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test @Config(sdk = [29], qualifiers = "zh-rCN-w320dp-h600dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reconnectBannerScreenshotCompactChineseLargeFont() =
        captureReconnectBanner("compact-zh", AppLocale.SIMPLIFIED_CHINESE, 100)

    @Test @Config(sdk = [29], qualifiers = "en-w1000dp-h700dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun reconnectBannerScreenshotExpandedEnglishLargeFont() =
        captureReconnectBanner("expanded-en", AppLocale.ENGLISH, 64)

    private fun captureReconnectBanner(name: String, language: String, maximumHeightDp: Int) {
        RuntimeEnvironment.setFontScale(1.3f)
        val screen = openSettings(language)
        val session = mock(CarPlayController::class.java)
        CarPlayBackgroundSession.store(session, mock(AndroidMediaSink::class.java), 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) {}
        CarPlayBackgroundSession.active = true
        try {
            PendingReconnect.mark(session)
            ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.DISPLAY)
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            layoutRoot(screen)
            val bar = ReflectionHelpers.getField<LinearLayout>(screen, "reconnectBar")
            val action = descendants(bar).filterIsInstance<Button>().single()
            val message = descendants(bar).filterIsInstance<TextView>().single { it !is Button }
            assertEquals(screen.getString(R.string.settings_reconnect_pending), message.text.toString())
            assertEquals(screen.getString(R.string.settings_reconnect_now), action.text.toString())
            assertEquals(1, action.layout.lineCount)
            assertTrue("Reconnect banner is too tall: ${bar.height}",
                bar.height <= maximumHeightDp * screen.resources.displayMetrics.density)
            val bitmap = Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888)
            try {
                bar.draw(Canvas(bitmap))
                val output = Paths.get("build/reports/reconnect-banner-ui/$name.png")
                Files.createDirectories(output.parent)
                Files.newOutputStream(output).use { stream ->
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream))
                }
            } finally { bitmap.recycle() }
        } finally {
            CarPlayBackgroundSession.clear()
            PendingReconnect.clear()
        }
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h600dp-port-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun usbAutoConfirmCompactLargeText() = usbAutoConfirmUi("compact")

    @Test @Config(qualifiers = "zh-rCN-w960dp-h540dp-land-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun usbAutoConfirmLincolnLargeText() = usbAutoConfirmUi("lincoln")

    private fun usbAutoConfirmUi(profile: String) {
        RuntimeEnvironment.setFontScale(1.3f)
        val resolver = context.contentResolver
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        val screen = openSettings(AppLocale.SIMPLIFIED_CHINESE)
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.CONNECTION)
        fun renderSettings() {
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            layoutRoot(screen)
        }
        fun control() = descendants(screen.window.decorView).filterIsInstance<Switch>()
            .single { it.contentDescription == screen.getString(R.string.usb_auto_confirm_title) }
        fun text(id: Int) = texts(screen).firstOrNull { it.text == screen.getString(id) }
        fun capture(state: String) {
            val row = requireNotNull(text(R.string.usb_auto_confirm_title)).parent.parent as View
            val card = row.parent as View
            val bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888)
            try {
                card.draw(Canvas(bitmap))
                val file = Paths.get("build/reports/usb-auto-confirm/$profile-$state.png")
                Files.createDirectories(file.parent)
                Files.newOutputStream(file).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        }
        renderSettings()
        assertTrue(control().isChecked)
        assertNull(text(R.string.usb_auto_confirm_active_hint))
        val pending = requireNotNull(text(R.string.usb_auto_confirm_pending))
        capture("pending")
        pending.performClick()
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, shadowOf(screen).nextStartedActivity.action)
        control().isChecked = false
        assertFalse(DiPlayPreferences.autoConfirmUsb(context))
        Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "${context.packageName}/${UsbAutoConfirmService::class.java.name}")
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        renderSettings()
        assertFalse(control().isChecked)
        assertNull(text(R.string.usb_auto_confirm_active_hint))
        assertNull(text(R.string.usb_auto_confirm_pending))
        control().isChecked = true
        renderSettings()
        assertTrue(control().isChecked)
        assertEquals(1, requireNotNull(text(R.string.usb_auto_confirm_active_hint)).lineCount)
        assertNull(text(R.string.usb_auto_confirm_pending))
        capture("active")
        Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        renderSettings()
        assertTrue(control().isChecked)
        assertTrue(text(R.string.usb_auto_confirm_pending) != null)
        assertNull(text(R.string.usb_auto_confirm_active_hint))
    }

    @Test fun usbChargingIsSavedForTheNextWiredConnectionWithoutDroppingTheSession() {
        AirPlayPersistence.saveWirelessEnabled(context, false)
        val screen = openSettings()
        val session = mock(CarPlayController::class.java)
        var stops = 0
        CarPlayBackgroundSession.store(session, mock(AndroidMediaSink::class.java), 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) { stops++ }
        CarPlayBackgroundSession.active = true
        try {
            PendingReconnect.clear()
            ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.CONNECTION)
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            val row = texts(screen).single { it.text.startsWith(screen.getString(R.string.settings_usb_charging)) }
            assertEquals("${screen.getString(R.string.settings_usb_charging)} · ${screen.getString(R.string.settings_usb_charging_normal)}", row.text.toString())
            row.performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(screen.getString(R.string.save), dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
            shadowOf(dialog).clickOnItem(UsbChargingCurrent.entries.indexOf(UsbChargingCurrent.LOW))
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()

            assertEquals(UsbChargingCurrent.LOW, AirPlayPersistence.loadUsbChargingCurrent(context))
            assertTrue(PendingReconnect.isPending(session))
            assertEquals(0, stops)
            assertSame(session, CarPlayBackgroundSession.snapshot()?.controller)
        } finally {
            CarPlayBackgroundSession.clear()
            PendingReconnect.clear()
        }
    }

    @Test
    @Config(sdk = [28, 33])
    fun experimentalCallProcessingIsOptInAndMarksTheActiveSessionForReconnect() {
        assertFalse(AirPlayPersistence.loadCallEchoCancellation(context))
        assertFalse(AirPlayPersistence.loadCallVoiceFilter(context))
        val screen = openSettings()
        val session = mock(CarPlayController::class.java)
        var stops = 0
        CarPlayBackgroundSession.store(session, mock(AndroidMediaSink::class.java), 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) { stops++ }
        CarPlayBackgroundSession.active = true
        try {
            ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.ADVANCED)
            listOf(R.string.call_echo_cancellation, R.string.call_voice_filter).forEach { title ->
                PendingReconnect.clear()
                ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
                val setting = descendants(screen.window.decorView).filterIsInstance<Switch>()
                    .single { it.contentDescription == screen.getString(title) }
                assertFalse(setting.isChecked)
                setting.performClick()

                assertTrue(PendingReconnect.isPending(session))
                assertEquals(View.VISIBLE, ReflectionHelpers.getField<View>(screen, "reconnectBar").visibility)
                assertSame(session, CarPlayBackgroundSession.snapshot()?.controller)
                assertEquals(0, stops)
                assertEquals(null, shadowOf(screen).nextStartedActivity)
            }
            assertTrue(AirPlayPersistence.loadCallEchoCancellation(context))
            assertTrue(AirPlayPersistence.loadCallVoiceFilter(context))
        } finally {
            CarPlayBackgroundSession.clear()
            PendingReconnect.clear()
        }
    }

    @Test
    @Config(sdk = [28])
    fun mtkDecoderTuningAppearsOnlyForMtkAndMarksReconnect() {
        AirPlayPersistence.saveMtkDecoderTuning(context, false)
        val screen = openSettings()
        ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.ADVANCED)
        screen.selectedMtkDecoderName = { null }
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.settings_mtk_decoder_tuning) })

        val decoderName = "OMX.MTK.VIDEO.DECODER.HEVC"
        screen.selectedMtkDecoderName = { decoderName }
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
        assertTrue(texts(screen).any {
            it.text == screen.getString(R.string.settings_mtk_decoder_tuning_description, decoderName)
        })

        val session = mock(CarPlayController::class.java)
        CarPlayBackgroundSession.store(session, mock(AndroidMediaSink::class.java), 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) {}
        CarPlayBackgroundSession.active = true
        try {
            val setting = descendants(screen.window.decorView).filterIsInstance<Switch>()
                .single { it.contentDescription == screen.getString(R.string.settings_mtk_decoder_tuning) }
            assertFalse(setting.isChecked)
            setting.performClick()

            assertTrue(AirPlayPersistence.loadMtkDecoderTuning(context))
            assertTrue(PendingReconnect.isPending(session))
            assertSame(session, CarPlayBackgroundSession.snapshot()?.controller)
        } finally {
            AirPlayPersistence.saveMtkDecoderTuning(context, false)
            CarPlayBackgroundSession.clear()
            PendingReconnect.clear()
        }
    }

    @Test
    @Config(sdk = [28, 33])
    fun disablingMediaKeyAudioFocusIsOptInAndMarksTheActiveSessionForReconnect() {
        AirPlayPersistence.saveDisableMediaKeyAudioFocus(context, false)
        val screen = openSettings()
        val session = mock(CarPlayController::class.java)
        var stops = 0
        CarPlayBackgroundSession.store(session, mock(AndroidMediaSink::class.java), 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) { stops++ }
        CarPlayBackgroundSession.active = true
        try {
            ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.ADVANCED)
            PendingReconnect.clear()
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            val setting = descendants(screen.window.decorView).filterIsInstance<Switch>()
                .single { it.contentDescription == screen.getString(R.string.settings_disable_media_key_audio_focus) }
            assertFalse(setting.isChecked)

            setting.performClick()

            assertTrue(AirPlayPersistence.loadDisableMediaKeyAudioFocus(context))
            assertTrue(PendingReconnect.isPending(session))
            assertEquals(View.VISIBLE, ReflectionHelpers.getField<View>(screen, "reconnectBar").visibility)
            assertSame(session, CarPlayBackgroundSession.snapshot()?.controller)
            assertEquals(0, stops)
            assertEquals(null, shadowOf(screen).nextStartedActivity)
        } finally {
            AirPlayPersistence.saveDisableMediaKeyAudioFocus(context, false)
            CarPlayBackgroundSession.clear()
            PendingReconnect.clear()
        }
    }

    @Test
    @Config(sdk = [28, 33])
    fun theAudioFocusAutoYieldSwitchMarksTheActiveSessionForReconnect() {
        // The sink reads this flag once, when it is built, so the change lands on the next session.
        AirPlayPersistence.saveAudioFocusEnabled(context, true)
        assertTrue(AirPlayPersistence.loadAudioFocusAutoYield(context))
        val screen = openSettings()
        val session = mock(CarPlayController::class.java)
        var stops = 0
        CarPlayBackgroundSession.store(session, mock(AndroidMediaSink::class.java), 800, 480, Any(),
            CarPlaySessionDisplay(800, 480, Surface.ROTATION_0, false, false, 800, 480)) { stops++ }
        CarPlayBackgroundSession.active = true
        try {
            ReflectionHelpers.setField(screen, "settingsCategory", SettingsCategory.ADVANCED)
            PendingReconnect.clear()
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
            val setting = descendants(screen.window.decorView).filterIsInstance<Switch>()
                .single { it.contentDescription == screen.getString(R.string.audio_focus_auto_yield) }
            assertTrue(setting.isChecked)
            setting.performClick()

            assertFalse(AirPlayPersistence.loadAudioFocusAutoYield(context))
            assertTrue(PendingReconnect.isPending(session))
            assertEquals(View.VISIBLE, ReflectionHelpers.getField<View>(screen, "reconnectBar").visibility)
            assertSame(session, CarPlayBackgroundSession.snapshot()?.controller)
            assertEquals(0, stops)
            assertEquals(null, shadowOf(screen).nextStartedActivity)
        } finally {
            CarPlayBackgroundSession.clear()
            PendingReconnect.clear()
        }
    }

    @Test
    @Config(sdk = [29], qualifiers = "en-w1000dp-h700dp")
    fun expandedRailStaysOutsideTheScrollingCategory() {
        val screen = openSettings()
        val categoryScroll = ReflectionHelpers.getField<ScrollView>(screen, "rootScroll")
        val railDestination = descendants(screen.window.decorView).first {
            it.contentDescription == screen.getString(R.string.settings_open_category,
                screen.getString(R.string.settings_display)) &&
                descendants(it).filterIsInstance<ImageView>().count() == 1
        }

        assertTrue(texts(screen).any { it.text == screen.getString(R.string.settings_quick_settings) && isInside(it, categoryScroll) })
        assertFalse(isInside(railDestination, categoryScroll))
    }

    @Test
    @Config(sdk = [29], qualifiers = "en-w1000dp-h700dp")
    fun expandedRailUsesAnIconForEveryDestination() {
        val screen = openSettings()
        val rail = ReflectionHelpers.getField<ScrollView>(screen, "settingsRailScroll")
        val destinations = descendants(rail).filter { destination ->
            destination.contentDescription?.startsWith("Open ") == true &&
                destination.contentDescription?.endsWith(" settings") == true &&
                descendants(destination).filterIsInstance<ImageView>().count() == 1
        }.toList()
        assertEquals(10, destinations.size)
        destinations.forEach { destination ->
            assertEquals(1, descendants(destination).filterIsInstance<ImageView>().count())
        }
    }

    @Test fun compactOverviewCategoriesHaveIcons() {
        val screen = openSettings()
        listOf(SettingsCategory.CONNECTION, SettingsCategory.DISPLAY, SettingsCategory.AUDIO,
            SettingsCategory.NAVIGATION, SettingsCategory.VEHICLE).forEach { category ->
            val title = ReflectionHelpers.callInstanceMethod<String>(screen, "settingsCategoryTitle",
                ReflectionHelpers.ClassParameter(SettingsCategory::class.java, category))
            val destination = descendants(screen.window.decorView).single {
                it.contentDescription == screen.getString(R.string.settings_open_category, title)
            }
            assertEquals(1, descendants(destination).filterIsInstance<ImageView>().count())
        }
    }

    @Test fun overviewLinksToEveryOtherCategory() {
        val screen = openSettings()
        (SettingsCategory.entries - SettingsCategory.OVERVIEW).forEach { category ->
            val title = ReflectionHelpers.callInstanceMethod<String>(screen, "settingsCategoryTitle",
                ReflectionHelpers.ClassParameter(SettingsCategory::class.java, category))
            assertTrue(category.name, descendants(screen.window.decorView).any {
                it.contentDescription == screen.getString(R.string.settings_open_category, title)
            })
        }
    }

    @Test fun headerActionsShareOneHeight() = assertHeaderActionsShareOneHeight()

    @Test
    @Config(sdk = [29], qualifiers = "en-w400dp-h700dp-port")
    fun compactHeaderActionsShareOneHeight() = assertHeaderActionsShareOneHeight()

    private fun assertHeaderActionsShareOneHeight() {
        val screen = openSettings()
        val search = descendants(screen.window.decorView).single { it.contentDescription == screen.getString(R.string.settings_search) }
        val actions = (search.parent as ViewGroup).let { header ->
            (0 until header.childCount).map(header::getChildAt)
                .filter { it is android.widget.Button || it is android.widget.ImageButton || it is EditText }
        }
        assertTrue(actions.size >= 2)
        assertEquals(1, actions.map { it.layoutParams.height }.toSet().size)
    }

    @Test fun compactLanguageAndAboutDestinationsWork() {
        verifyLanguageAndAboutDestinations(expanded = false)
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h700dp")
    fun expandedLanguageAndAboutDestinationsWork() {
        verifyLanguageAndAboutDestinations(expanded = true)
    }

    private fun verifyLanguageAndAboutDestinations(expanded: Boolean) {
        val screen = openSettings()
        val categoryScroll = ReflectionHelpers.getField<ScrollView>(screen, "rootScroll")
        val languageDestination = descendants(categoryScroll).single {
            it.contentDescription == screen.getString(R.string.settings_open_category,
                screen.getString(R.string.language_section_title))
        }
        assertTrue(isInside(languageDestination, categoryScroll))
        run {
            val titles = descendants(categoryScroll).mapNotNull { it.contentDescription?.toString() }.toList()
            val vehicle = screen.getString(R.string.settings_open_category, screen.getString(R.string.settings_vehicle))
            val language = screen.getString(R.string.settings_open_category, screen.getString(R.string.language_section_title))
            val about = screen.getString(R.string.settings_open_category, screen.getString(R.string.about))
            assertEquals(titles.indexOf(vehicle) + 1, titles.indexOf(language))
            assertEquals(titles.indexOf(language) + 1, titles.indexOf(about))
        }
        fun open(title: Int) {
            descendants(screen.window.decorView).first {
                it.contentDescription == screen.getString(R.string.settings_open_category, screen.getString(title))
            }.performClick()
        }
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.language_app_language) })
        open(R.string.language_section_title)
        assertEquals(SettingsCategory.LANGUAGE, ReflectionHelpers.getField<SettingsCategory>(screen, "settingsCategory"))
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.language_hint) })
        assertFalse(texts(screen).any { it.text == VehicleBranding.text(screen, R.string.settings_language_summary) })
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "openSettingsCategory",
            ReflectionHelpers.ClassParameter(SettingsCategory::class.java, SettingsCategory.OVERVIEW))
        open(R.string.about)
        assertEquals(SettingsCategory.ABOUT, ReflectionHelpers.getField<SettingsCategory>(screen, "settingsCategory"))
        assertTrue(texts(screen).any { it.text == VehicleBranding.text(screen, R.string.about_diplay) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.carplay_at_home_in_your_car) })
        screen.onBackPressedDispatcher.onBackPressed()
        if (expanded) {
            assertEquals("home", ReflectionHelpers.getField<String>(screen, "page"))
        } else {
            assertEquals("settings", ReflectionHelpers.getField<String>(screen, "page"))
            assertEquals(SettingsCategory.OVERVIEW, ReflectionHelpers.getField<SettingsCategory>(screen, "settingsCategory"))
        }
    }

    @Test
    @Config(sdk = [29], qualifiers = "en-w1000dp-h400dp")
    fun selectingTheBottomRailDestinationKeepsItVisibleAndFocusedOnAShortScreen() {
        val screen = openSettings()
        val density = screen.resources.displayMetrics.density
        fun layout() {
            val root = screen.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val width = Math.round(1000 * density)
            val height = Math.round(400 * density)
            root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            root.layout(0, 0, width, height)
        }
        fun rail() = ReflectionHelpers.getField<ScrollView>(screen, "settingsRailScroll")
        fun advanced(scroll: ScrollView) = descendants(scroll).single {
            it.contentDescription == screen.getString(R.string.settings_open_category,
                screen.getString(R.string.settings_advanced))
        }
        layout()
        val previousRail = rail()
        previousRail.scrollTo(0, previousRail.getChildAt(0).height)
        assertTrue("This window must require rail scrolling", previousRail.scrollY > 0)
        val destination = advanced(previousRail)
        assertTrue(destination.requestFocus())
        assertTrue(previousRail.hasFocus())

        destination.performClick()
        layout()

        val currentRail = rail()
        val selected = advanced(currentRail)
        assertFalse(previousRail === currentRail)
        assertTrue(selected.isSelected)
        assertTrue("D-pad focus must follow the selected category", selected.isFocused)
        assertTrue(currentRail.scrollY > 0)
        val top = selected.top + currentRail.getChildAt(0).top
        assertTrue("Selected row starts inside the rail viewport", top >= currentRail.scrollY)
        assertTrue("Selected row ends inside the rail viewport",
            top + selected.height <= currentRail.scrollY + currentRail.height)
        assertEquals("Category scrolling remains independent", 0,
            ReflectionHelpers.getField<ScrollView>(screen, "rootScroll").scrollY)
        val railContent = currentRail.getChildAt(0) as ViewGroup
        val railPanel = railContent.getChildAt(0)
        currentRail.scrollTo(0, railContent.height)
        val panelBottom = railContent.top + railPanel.bottom - currentRail.scrollY
        assertEquals("Bottom spacing is reachable inside the scroll content",
            Math.round(12 * density), currentRail.height - panelBottom)
    }

    @Test fun overviewUtilitiesFollowAboutAsSeparateCategoryCards() {
        val screen = openSettings()
        fun categoryCard(category: Int) = descendants(screen.window.decorView).single { candidate ->
            candidate.contentDescription == screen.getString(
                R.string.settings_open_category,
                screen.getString(category),
            ) && descendants(candidate).filterIsInstance<TextView>().count() == 2
        }
        val about = categoryCard(R.string.about)
        val diagnostics = categoryCard(R.string.diagnostics)
        val advanced = categoryCard(R.string.settings_advanced)
        assertSame(about.parent, diagnostics.parent)
        assertSame(diagnostics.parent, advanced.parent)
        val categories = about.parent as LinearLayout
        assertEquals(categories.indexOfChild(about) + 1, categories.indexOfChild(diagnostics))
        assertEquals(categories.indexOfChild(diagnostics) + 1, categories.indexOfChild(advanced))
        val gap = Math.round(16 * screen.resources.displayMetrics.density)
        assertEquals(gap, (diagnostics.layoutParams as LinearLayout.LayoutParams).bottomMargin)
        assertEquals(gap, (advanced.layoutParams as LinearLayout.LayoutParams).bottomMargin)
    }
    private fun installBydSettingsPackage() {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = "com.byd.carsettings"
            applicationInfo = ApplicationInfo().apply {
                packageName = "com.byd.carsettings"
                flags = ApplicationInfo.FLAG_SYSTEM
            }
        })
    }

    @Implements(CarHotspotSetup::class, isInAndroidSdk = false)
    class HotspotSearchProbe {
        @Implementation fun check(context: Context, adb: LocalAdb): LocalAdb.Access {
            workers += Thread.currentThread()
            entered.countDown()
            return LocalAdb.Access.READY
        }

        companion object {
            val workers = CopyOnWriteArrayList<Thread>()
            var entered = CountDownLatch(1)
        }
    }

    // The report is troubleshooting evidence: its way onto a phone starts in Diagnostics and returns there.
    @Test fun diagnosticsOpensThePhonePageAndBackReturnsToDiagnostics() {
        val screen = openSettings()
        descendants(screen.window.decorView).first { candidate ->
            candidate.contentDescription == screen.getString(R.string.settings_open_category, screen.getString(R.string.diagnostics))
        }.performClick()
        texts(screen).first { it.text == screen.getString(R.string.settings_report_on_phone) }.performClick()
        // The phone page, under the name the driver tapped.
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.settings_report_on_phone) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.backup_title) })
        assertFalse(texts(screen).any { it.text == screen.getString(R.string.save_diagnostic_report) })
        screen.onBackPressedDispatcher.onBackPressed()
        assertTrue(texts(screen).any { it.text == screen.getString(R.string.save_diagnostic_report) })
    }

    private fun openSettings(language: String = AppLocale.ENGLISH): DiPlayActivity {
        AppLocale.save(context, language)
        return Robolectric.buildActivity(
            DiPlayActivity::class.java,
            Intent(context, DiPlayActivity::class.java).putExtra("page", "settings"),
        ).setup().get().also { activity = it }
    }

    private fun openConnectionSetupFromSettings(): DiPlayActivity = openSettings().also { screen ->
        descendants(screen.window.decorView)
            .single { it.contentDescription == screen.getString(R.string.settings_open_category,
                screen.getString(R.string.connection)) }
            .performClick()
        texts(screen).single { it.text == screen.getString(R.string.open_connection_setup) }.performClick()
        assertEquals("connection", ReflectionHelpers.getField<String>(screen, "page"))
    }

    private fun layoutRoot(screen: DiPlayActivity) {
        val root = screen.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val metrics = screen.resources.displayMetrics
        root.measure(
            View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun isInside(view: View, ancestor: View): Boolean =
        generateSequence(view.parent) { it.parent }.any { it === ancestor }

    private fun texts(screen: DiPlayActivity) = descendants(screen.window.decorView).filterIsInstance<TextView>()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
