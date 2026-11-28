package com.metrolist.baselineprofile

import android.os.SystemClock
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Records the startup, Home scrolling, tab switching, search and player journeys.
 *
 * Run with: ./gradlew :app:generateFossReleaseBaselineProfile
 * The emulator should already be signed in / have content for the most representative profile.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() {
        val targetPackage =
            InstrumentationRegistry.getArguments().getString("targetAppId")
                ?: error("targetAppId not passed as instrumentation runner arg")

        rule.collect(
            packageName = targetPackage,
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()
            skipSetupWizardIfShown(device)

            // Home: wait for content, then scroll down and back up.
            device.waitForIdle()
            val scrollable = device.wait(Until.findObject(By.scrollable(true)), 5_000)
            scrollable?.let {
                it.setGestureMargin(device.displayWidth / 5)
                repeat(3) { _ -> it.fling(Direction.DOWN) }
                device.waitForIdle()
                repeat(3) { _ -> it.fling(Direction.UP) }
                device.waitForIdle()
            }

            // Library and back to Home.
            clickNavItem(device, "Library")
            SystemClock.sleep(1_500)
            device.wait(Until.findObject(By.scrollable(true)), 3_000)
                ?.also {
                    it.setGestureMargin(device.displayWidth / 5)
                    it.fling(Direction.DOWN)
                    it.fling(Direction.UP)
                }
            clickNavItem(device, "Home")
            SystemClock.sleep(1_000)

            // Search screen.
            clickNavItem(device, "Search")
            SystemClock.sleep(1_500)
            clickNavItem(device, "Home")

            // Mini player: expand then collapse, only when a song is loaded.
            val playPause =
                device.findObject(By.desc("Pause")) ?: device.findObject(By.desc("Play"))
            if (playPause != null) {
                val bounds = playPause.visibleBounds
                // Tap the title area of the mini player (left of the play/pause button).
                device.click(device.displayWidth / 3, bounds.centerY())
                SystemClock.sleep(1_500)
                device.pressBack()
                device.waitForIdle()
            }
        }
    }

    private fun skipSetupWizardIfShown(device: UiDevice) {
        device.wait(Until.findObject(By.text("Skip")), 3_000)?.click()
        device.waitForIdle()
    }

    private fun clickNavItem(device: UiDevice, label: String) {
        val item = device.wait(Until.findObject(By.text(label)), 3_000)
        if (item != null) {
            item.click()
        } else {
            device.wait(Until.findObject(By.desc(label)), 1_000)?.click()
        }
        device.waitForIdle()
    }
}
