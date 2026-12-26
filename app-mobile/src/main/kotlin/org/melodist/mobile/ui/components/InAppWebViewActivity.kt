package org.melodist.mobile.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import org.melodist.api.UserSession
import org.melodist.data.AppColorTheme
import org.melodist.data.AppSettingsManager
import org.melodist.data.ThemeMode
import org.melodist.mobile.ui.theme.MelodistMobileTheme

/**
 * 运行在独立 `:web` 子进程中的应用内网页容器。
 * 退出页面后在空闲超时后自动终止子进程，避免 Chromium 运行时长期驻留主进程内存。
 */
class InAppWebViewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onActivityEntered()
        WindowCompat.enableEdgeToEdge(window)

        val url = intent.getStringExtra(EXTRA_URL).orEmpty()
        if (url.isBlank()) {
            finish()
            return
        }
        val themeModeName = intent.getStringExtra(EXTRA_THEME_MODE)
        val themeMode = ThemeMode.entries.firstOrNull { it.name == themeModeName } ?: ThemeMode.System
        val dynamicColor = intent.getBooleanExtra(EXTRA_DYNAMIC_COLOR, true)
        val colorThemeName = intent.getStringExtra(EXTRA_COLOR_THEME)
        val colorTheme = AppColorTheme.entries.firstOrNull { it.name == colorThemeName } ?: AppColorTheme.Default
        val customColorHex = intent.getStringExtra(EXTRA_CUSTOM_COLOR_HEX) ?: "#6366F1"
        val amoledDark = intent.getBooleanExtra(EXTRA_AMOLED_DARK, false)
        val qqCookies = decodeCookies(intent.getStringArrayListExtra(EXTRA_QQ_COOKIES))
        if (qqCookies.isNotEmpty() && !UserSession.isLoggedIn) {
            val uin = qqCookies["uin"] ?: qqCookies["qqmusic_uin"] ?: ""
            val musicKey = qqCookies["qm_keyst"] ?: qqCookies["qqmusic_key"] ?: qqCookies["musickey"] ?: ""
            if (uin.isNotBlank() && musicKey.isNotBlank()) {
                UserSession.update(
                    uin = uin,
                    nick = "",
                    musicKey = musicKey,
                    cookies = qqCookies,
                )
            }
        }

        setContent {
            MelodistMobileTheme(
                themeMode = themeMode,
                dynamicColor = dynamicColor,
                colorTheme = colorTheme,
                customColorHex = customColorHex,
                amoledDark = amoledDark,
            ) {
                InAppWebViewScreen(
                    url = url,
                    qqCookies = qqCookies,
                    onClose = { finish() },
                    onInterceptQqMusicLink = { interceptedUrl ->
                        setResult(
                            Activity.RESULT_OK,
                            Intent().putExtra(EXTRA_INTERCEPTED_URL, interceptedUrl),
                        )
                        finish()
                    },
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        onActivityExited()
    }

    companion object {
        const val EXTRA_INTERCEPTED_URL = "extra_intercepted_url"

        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_THEME_MODE = "extra_theme_mode"
        private const val EXTRA_DYNAMIC_COLOR = "extra_dynamic_color"
        private const val EXTRA_COLOR_THEME = "extra_color_theme"
        private const val EXTRA_CUSTOM_COLOR_HEX = "extra_custom_color_hex"
        private const val EXTRA_AMOLED_DARK = "extra_amoled_dark"
        private const val EXTRA_QQ_COOKIES = "extra_qq_cookies"

        private const val IDLE_PROCESS_KILL_DELAY_MS = 30_000L

        private val mainHandler = Handler(Looper.getMainLooper())
        private var activeActivityCount = 0
        private val killProcessRunnable =
            Runnable {
                if (activeActivityCount <= 0) {
                    Process.killProcess(Process.myPid())
                }
            }

        private fun onActivityEntered() {
            mainHandler.removeCallbacks(killProcessRunnable)
            activeActivityCount++
        }

        private fun onActivityExited() {
            activeActivityCount = (activeActivityCount - 1).coerceAtLeast(0)
            if (activeActivityCount == 0) {
                mainHandler.removeCallbacks(killProcessRunnable)
                mainHandler.postDelayed(killProcessRunnable, IDLE_PROCESS_KILL_DELAY_MS)
            }
        }

        fun createIntent(
            context: Context,
            url: String,
        ): Intent {
            val settings = AppSettingsManager.settings.value
            val intent =
                Intent(context, InAppWebViewActivity::class.java)
                    .putExtra(EXTRA_URL, url)
                    .putExtra(EXTRA_THEME_MODE, settings.themeMode.name)
                    .putExtra(EXTRA_DYNAMIC_COLOR, settings.dynamicColor)
                    .putExtra(EXTRA_COLOR_THEME, settings.colorTheme.name)
                    .putExtra(EXTRA_CUSTOM_COLOR_HEX, settings.customColorHex)
                    .putExtra(EXTRA_AMOLED_DARK, settings.amoledDark)
            val encodedCookies = collectQqCookiesForMainProcess()
            if (encodedCookies.isNotEmpty()) {
                intent.putStringArrayListExtra(EXTRA_QQ_COOKIES, encodedCookies)
            }
            return intent
        }

        private fun collectQqCookiesForMainProcess(): ArrayList<String> {
            if (!UserSession.isLoggedIn) return arrayListOf()
            val profile = UserSession.profile
            val merged = linkedMapOf<String, String>()
            merged.putAll(profile.cookies)
            if (profile.uin.isNotBlank()) {
                merged.putIfAbsent("uin", profile.uin)
                merged.putIfAbsent("qqmusic_uin", profile.uin)
            }
            if (profile.musicKey.isNotBlank()) {
                merged.putIfAbsent("qm_keyst", profile.musicKey)
                merged.putIfAbsent("qqmusic_key", profile.musicKey)
                merged.putIfAbsent("musickey", profile.musicKey)
            }
            if (profile.encryptedUin.isNotBlank()) {
                merged.putIfAbsent("euin", profile.encryptedUin)
            }
            val result = ArrayList<String>(merged.size)
            merged.forEach { (k, v) ->
                if (k.isNotBlank() && v.isNotBlank()) {
                    result.add("$k=$v")
                }
            }
            return result
        }

        private fun decodeCookies(encoded: List<String>?): Map<String, String> {
            if (encoded.isNullOrEmpty()) return emptyMap()
            val result = linkedMapOf<String, String>()
            encoded.forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val key = pair.substring(0, idx)
                    val value = pair.substring(idx + 1)
                    if (key.isNotBlank() && value.isNotBlank()) {
                        result[key] = value
                    }
                }
            }
            return result
        }
    }
}
