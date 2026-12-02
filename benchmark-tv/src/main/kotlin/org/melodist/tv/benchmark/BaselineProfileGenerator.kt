package org.melodist.tv.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Test
    fun generateBaselineProfile() {
        baselineProfileRule.collect(
            packageName = "org.melodist.tv",
            maxIterations = 5,
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()

            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            device.wait(Until.hasObject(By.pkg("org.melodist.tv").depth(0)), 5000L)

            repeat(4) {
                device.pressDPadDown()
                Thread.sleep(400)
                device.pressDPadRight()
                Thread.sleep(400)
            }
            repeat(2) {
                device.pressDPadUp()
                Thread.sleep(400)
                device.pressDPadLeft()
                Thread.sleep(400)
            }

            // 进入歌单 -> 播放页（覆盖二级页面与内嵌播放器/歌词热路径）
            device.findObject(By.text("每日推荐"))?.click()
            device.wait(Until.hasObject(By.text("播放全部")), 3000L)
            device.findObject(By.text("播放全部"))?.click()
            Thread.sleep(1500L)
            device.pressBack()
            Thread.sleep(500L)
            device.pressBack()
            Thread.sleep(500L)

            // 进入设置页
            device.findObject(By.text("设置"))?.click()
            Thread.sleep(600L)
            device.pressBack()
            Thread.sleep(400L)
        }
    }
}
