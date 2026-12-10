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

            // 1. 首页（每日推荐）列表滚动预热
            device.swipe(w / 2, h * 3 / 4, w / 2, h / 4, 15)
            Thread.sleep(600L)
            device.swipe(w / 2, h / 4, w / 2, h * 3 / 4, 15)
            Thread.sleep(600L)

            // 2. 我的收藏 -> 我的喜欢（长歌曲列表滚动与二级歌单页预热）
            device.findObject(By.text("我的收藏"))?.click()
            Thread.sleep(800L)
            if (device.findObject(By.text("我的喜欢"))?.also { it.click() } != null) {
                Thread.sleep(1000L)
                device.swipe(w / 2, h * 3 / 4, w / 2, h / 4, 12)
                Thread.sleep(600L)
                device.swipe(w / 2, h / 4, w / 2, h * 3 / 4, 12)
                Thread.sleep(600L)
                device.pressBack()
                Thread.sleep(500L)
            }

            // 3. 最近播放列表预热
            device.findObject(By.text("最近播放"))?.click()
            Thread.sleep(800L)
            device.swipe(w / 2, h * 3 / 4, w / 2, h / 4, 15)
            Thread.sleep(500L)

            // 4. 搜索页预热
            device.findObject(By.textContains("搜索歌曲"))?.click()
            Thread.sleep(800L)
            device.pressBack()
            Thread.sleep(400L)
            device.pressBack()
            Thread.sleep(400L)

            // 5. 底部迷你播放栏 -> 全屏播放页预热
            device.click(w / 2, (h * 0.90f).toInt())
            Thread.sleep(1000L)
            device.pressBack()
            Thread.sleep(500L)

            // 6. 设置页预热
            (device.findObject(By.desc("设置")) ?: device.findObject(By.text("设置")))?.let {
                it.click()
                Thread.sleep(800L)
                device.swipe(w / 2, h * 3 / 4, w / 2, h / 4, 15)
                Thread.sleep(500L)
                device.pressBack()
                Thread.sleep(400L)
            }
        }
    }
}
