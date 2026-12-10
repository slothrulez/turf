package com.cycler.app

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.cycler.app.data.RouteStore
import com.cycler.app.data.TurfDemo
import com.cycler.app.track.TrackState
import com.cycler.app.track.TrackingService
import com.cycler.app.ui.CyclerTheme
import com.cycler.app.ui.TurfScreen
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Captures the Turf demo map and leaderboard to app/build/shots for README imagery. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi", application = Application::class)
class TurfShots {
    @get:Rule val rule = createComposeRule()
    private lateinit var vm: MainVm

    @Before fun setUp() {
        RouteStore.resetForTests()
        vm = MainVm(ApplicationProvider.getApplicationContext())
        vm.turf.resetDemo()
        TrackingService.state.value = TrackState()
        TrackingService.setGuide(null)
    }

    private fun show() {
        rule.setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                CyclerTheme("dark") { TurfScreen(vm, null, false) {} }
            }
        }
        repeat(3) { rule.waitForIdle(); Thread.sleep(200) }
        rule.waitForIdle()
    }

    @Test fun map() {
        show()
        rule.onRoot().captureRoboImage("build/shots/turf-map.png")
    }

    @Test fun leaderboard() {
        show()
        rule.onNodeWithText("LEADERBOARD").performClick()
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/shots/turf-leaderboard.png")
    }
}
