package org.melodist.mobile.benchmark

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
        val targetPackageName =
            InstrumentationRegistry.getArguments().getString("targetPackage")
                ?: BuildConfig.TARGET_PACKAGE

        baselineProfileRule.collect(
            packageName = targetPackageName,
            maxIterations = 3,
            strictStability = false,
            includeInStartupProfile = true,
        ) {
            pressHome()
            startActivityAndWait()

            val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
            device.wait(Until.hasObject(By.pkg(targetPackageName).depth(0)), 5000L)

            val w = device.displayWidth
            val h = device.displayHeight
            // 列表滚动与二级页面（播放页 / 设置页）预热
            device.swipe(w / 2, h * 3 / 4, w / 2, h / 4, 15)
            Thread.sleep(800L)
            device.swipe(w / 2, h / 4, w / 2, h * 3 / 4, 15)
            Thread.sleep(800L)

            // 尝试点击歌曲/播放全部并展开底部播放页
            device.findObject(By.text("播放全部"))?.click() ?: device.click(w / 2, h / 2)
            Thread.sleep(1000L)
            device.click(w / 2, (h * 0.88f).toInt())
            Thread.sleep(1200L)
            device.pressBack()
            Thread.sleep(500L)

            device.findObject(By.text("设置"))?.click()
            Thread.sleep(600L)
            device.pressBack()
            Thread.sleep(400L)
        }
    }
}
