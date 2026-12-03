package org.melodist.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.melodist.model.AudioQualityTier
import java.io.File

enum class LyricFontSize(
    val label: String,
    val scaleFactor: Float,
    val titleSp: Int,
    val subSp: Int,
) {
    Small("偏小", 0.85f, 18, 13),
    Normal("标准", 1.0f, 22, 15),
    Large("偏大", 1.18f, 26, 17),
    Custom("自定义", 1.36f, 30, 19),
    ;

    val spValue: Int get() = titleSp
}

data class CacheUsageDetail(
    val imageCacheBytes: Long = 0L,
    val mediaCacheBytes: Long = 0L,
    val lyricsCacheBytes: Long = 0L,
    val otherCacheBytes: Long = 0L,
    val mediaQuotaBytes: Long = 0L,
    val cachedTrackCount: Int = 0,
) {
    val totalBytes: Long get() = imageCacheBytes + mediaCacheBytes + lyricsCacheBytes + otherCacheBytes

    val totalFormatted: String get() = formattedTotal()
    val imageFormatted: String get() = formattedImage()
    val mediaFormatted: String get() = formattedMedia()
    val matchedLyricsFormatted: String get() = formattedLyrics()
    val tempFormatted: String get() = formattedOther()
    val mediaQuotaFormatted: String get() = formatBytes(mediaQuotaBytes)

    val mediaUsageFraction: Float
        get() =
            if (mediaQuotaBytes > 0L) {
                (mediaCacheBytes.toFloat() / mediaQuotaBytes.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }

    fun formattedTotal(): String = formatBytes(totalBytes)

    fun formattedImage(): String = formatBytes(imageCacheBytes)

    fun formattedMedia(): String = formatBytes(mediaCacheBytes)

    fun formattedLyrics(): String = formatBytes(lyricsCacheBytes)

    fun formattedOther(): String = formatBytes(otherCacheBytes)

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return if (mb < 0.1) {
                val kb = bytes.toDouble() / 1024.0
                "%.1f KB".format(kb)
            } else {
                "%.1f MB".format(mb)
            }
        }
    }
}

enum class ScreenSaverTimeout(
    val label: String,
    val minutes: Int,
) {
    Never("关闭", 0),
    Minutes3("3 分钟", 3),
    Minutes5("5 分钟", 5),
    Minutes10("10 分钟", 10),
    Minutes15("15 分钟", 15),
    ;

    val millis: Long get() = minutes * 60 * 1000L
}

enum class ScreenSaverBrightness(
    val label: String,
    val alpha: Float,
) {
    Auto("自动", 0.70f),
    Soft("柔和", 0.45f),
    Standard("标准", 0.70f),
    Bright("明亮", 0.85f),
}

enum class ThemeMode(
    val label: String,
) {
    System("跟随系统"),
    Light("浅色"),
    Dark("深色"),
}

enum class AppColorTheme(
    val label: String,
    val seedColor: Long,
) {
    Default("谷歌蓝 (默认)", 0xFF1A73E8),
    Violet("极光紫", 0xFF7E57C2),
    Emerald("翡翠绿", 0xFF26A69A),
    Amber("琥珀金", 0xFFFFA000),
    Rose("玫瑰红", 0xFFE91E63),
    Custom("自定义", 0L),
}

enum class LyricSaveMode(
    val label: String,
) {
    Embedded("内嵌歌词"),
    LrcFile("LRC文件"),
    Both("同时保存"),
}

data class AppSettings(
    // 音频与音质
    val preferredQualityTier: AudioQualityTier = AudioQualityTier.SQ,
    val cellularQualityTier: AudioQualityTier = AudioQualityTier.HQ,
    val enableAudioPassthrough: Boolean = false,
    val enableUsbBitPerfect: Boolean = false,
    val enableUsbVolumeControl: Boolean = true,
    val enableLoudnessNormalization: Boolean = false,
    val enableAutoMatchLyrics: Boolean = true,
    val ignoreEmbeddedLyrics: Boolean = false,
    // 播放与歌词
    val showBilingualLyrics: Boolean = true,
    val islandLyricTransOnly: Boolean = false,
    val enableLiveUpdateLyrics: Boolean = false,
    val enableHyperSuperIsland: Boolean = true,
    val enableWordByWordAnim: Boolean = true,
    val keepScreenOnOnLyrics: Boolean = false,
    val lyricFontSize: LyricFontSize = LyricFontSize.Normal,
    val customLyricFontSizeSp: Int = 30,
    // OLED 屏保与显示保护
    val screenSaverTimeout: ScreenSaverTimeout = ScreenSaverTimeout.Minutes5,
    val screenSaverBrightness: ScreenSaverBrightness = ScreenSaverBrightness.Auto,
    val enablePixelShift: Boolean = true,
    val enableScreenSaverDuringPlayback: Boolean = true,
    val enableScreenSaverLyrics: Boolean = true,
    // 下载与存储
    val downloadDirectory: String = "",
    val lyricSaveMode: LyricSaveMode = LyricSaveMode.Embedded,
    val saveLyricTranslation: Boolean = true,
    // 外观与主题
    val themeMode: ThemeMode = ThemeMode.System,
    val dynamicColor: Boolean = true,
    val colorTheme: AppColorTheme = AppColorTheme.Default,
    val customColorHex: String = "#1A73E8",
    val amoledDark: Boolean = false,
    // 局域网 MCP (AI 联动) 服务
    val enableMcpServer: Boolean = false,
    val mcpAllowDelete: Boolean = false,
    val mcpAuthToken: String = "",
    val mcpServerPort: Int = 8090,
    // TV 端 DLNA DMR 接收
    val enableTvDlnaRenderer: Boolean = true,
    val tvRemoteMaxVolumePercent: Int = 50,
) {
    // 向后兼容旧字段引用
    val enableAtmosPassthrough: Boolean get() = enableAudioPassthrough

    val effectiveLyricTitleSp: Int
        get() =
            if (lyricFontSize == LyricFontSize.Custom) {
                customLyricFontSizeSp.coerceIn(14, 48)
            } else {
                lyricFontSize.titleSp
            }

    val effectiveLyricSubSp: Int
        get() =
            if (lyricFontSize == LyricFontSize.Custom) {
                (effectiveLyricTitleSp * 0.68f).toInt().coerceAtLeast(10)
            } else {
                lyricFontSize.subSp
            }
}

object AppSettingsManager {
    private const val TAG = "AppSettingsManager"
    private const val PREF_NAME = "melodist_app_settings"

    private const val KEY_PREFERRED_TIER = "preferred_tier"
    private const val KEY_CELLULAR_TIER = "cellular_quality_tier"
    private const val KEY_AUDIO_PASSTHROUGH = "audio_passthrough"
    private const val KEY_USB_BIT_PERFECT = "usb_bit_perfect"
    private const val KEY_USB_VOLUME_CONTROL = "usb_volume_control"
    private const val KEY_ENABLE_LOUDNESS_NORMALIZATION = "enable_loudness_normalization"
    private const val KEY_ATMOS_PASSTHROUGH = "atmos_passthrough"
    private const val KEY_AUTO_MATCH_LYRICS = "auto_match_lyrics"
    private const val KEY_IGNORE_EMBEDDED_LYRICS = "ignore_embedded_lyrics"
    private const val KEY_BILINGUAL_TRANS = "bilingual_translation"
    private const val KEY_ISLAND_LYRIC_TRANS_ONLY = "island_lyric_trans_only"
    private const val KEY_LIVE_UPDATE_LYRICS = "live_update_lyrics"
    private const val KEY_HYPER_SUPER_ISLAND = "hyper_super_island"
    private const val KEY_WORD_ANIM = "word_animation"
    private const val KEY_KEEP_SCREEN_ON_ON_LYRICS = "keep_screen_on_on_lyrics"
    private const val KEY_LYRIC_FONT_SIZE = "lyric_font_size"
    private const val KEY_CUSTOM_LYRIC_FONT_SIZE = "custom_lyric_font_size"
    private const val KEY_SCREENSAVER_TIMEOUT = "screensaver_timeout"
    private const val KEY_SCREENSAVER_BRIGHTNESS = "screensaver_brightness"
    private const val KEY_SCREENSAVER_PIXEL_SHIFT = "screensaver_pixel_shift"
    private const val KEY_SCREENSAVER_DURING_PLAYBACK = "screensaver_during_playback"
    private const val KEY_SCREENSAVER_LYRICS = "screensaver_lyrics"
    private const val KEY_DOWNLOAD_DIRECTORY = "download_directory"
    private const val KEY_LYRIC_SAVE_MODE = "lyric_save_mode"
    private const val KEY_SAVE_LYRIC_TRANSLATION = "save_lyric_translation"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_DYNAMIC_COLOR = "dynamic_color"
    private const val KEY_COLOR_THEME = "color_theme"
    private const val KEY_CUSTOM_COLOR_HEX = "custom_color_hex"
    private const val KEY_AMOLED_DARK = "amoled_dark"
    private const val KEY_ENABLE_MCP_SERVER = "enable_mcp_server"
    private const val KEY_MCP_ALLOW_DELETE = "mcp_allow_delete"
    private const val KEY_MCP_AUTH_TOKEN = "mcp_auth_token"
    private const val KEY_MCP_SERVER_PORT = "mcp_server_port"
    private const val KEY_ENABLE_TV_DLNA_RENDERER = "enable_tv_dlna_renderer"
    private const val KEY_TV_REMOTE_MAX_VOLUME_PERCENT = "tv_remote_max_volume_percent"

    private var prefs: SharedPreferences? = null
    private var appContext: Context? = null
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _cacheUsage = MutableStateFlow(CacheUsageDetail())
    val cacheUsage: StateFlow<CacheUsageDetail> = _cacheUsage.asStateFlow()

    var onAudioPassthroughChangedListener: ((Boolean) -> Unit)? = null
    var onUsbBitPerfectChangedListener: ((Boolean) -> Unit)? = null
    var onUsbVolumeControlChangedListener: ((Boolean) -> Unit)? = null

    fun init(context: Context) {
        if (prefs == null) {
            val app = context.applicationContext
            appContext = app
            prefs = app.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            loadSettings()
            refreshCacheUsage()
            cleanStaleInstallersAsync()
        }
    }

    private fun loadSettings() {
        val p = prefs ?: return
        val tierName = p.getString(KEY_PREFERRED_TIER, AudioQualityTier.SQ.name) ?: AudioQualityTier.SQ.name
        val tier = AudioQualityTier.fromTierName(tierName) ?: AudioQualityTier.SQ

        val cellTierName = p.getString(KEY_CELLULAR_TIER, null)
        val cellTier = cellTierName?.let { AudioQualityTier.fromTierName(it) } ?: AudioQualityTier.HQ

        val passthrough =
            if (p.contains(KEY_AUDIO_PASSTHROUGH)) {
                p.getBoolean(KEY_AUDIO_PASSTHROUGH, false)
            } else {
                p.getBoolean(KEY_ATMOS_PASSTHROUGH, false)
            }
        val usbBitPerfect =
            if (p.contains(KEY_USB_BIT_PERFECT)) {
                p.getBoolean(KEY_USB_BIT_PERFECT, false)
            } else {
                false
            }
        val usbVolumeControl = p.getBoolean(KEY_USB_VOLUME_CONTROL, true)
        val loudnessNormalization = p.getBoolean(KEY_ENABLE_LOUDNESS_NORMALIZATION, false)
        val autoLyrics = p.getBoolean(KEY_AUTO_MATCH_LYRICS, true)
        val ignoreEmbedded = p.getBoolean(KEY_IGNORE_EMBEDDED_LYRICS, false)
        val bilingual = p.getBoolean(KEY_BILINGUAL_TRANS, true)
        val islandLyricTransOnly = p.getBoolean(KEY_ISLAND_LYRIC_TRANS_ONLY, false)
        val liveUpdateLyrics = p.getBoolean(KEY_LIVE_UPDATE_LYRICS, false)
        val hyperSuperIsland = p.getBoolean(KEY_HYPER_SUPER_ISLAND, true)
        val wordAnim = p.getBoolean(KEY_WORD_ANIM, true)
        val keepScreenOn = p.getBoolean(KEY_KEEP_SCREEN_ON_ON_LYRICS, false)
        val fontName = p.getString(KEY_LYRIC_FONT_SIZE, LyricFontSize.Normal.name) ?: LyricFontSize.Normal.name
        val font =
            try {
                if (fontName == "ExtraLarge") {
                    LyricFontSize.Custom
                } else {
                    LyricFontSize.valueOf(fontName)
                }
            } catch (_: Exception) {
                LyricFontSize.Normal
            }
        val customFontSize = p.getInt(KEY_CUSTOM_LYRIC_FONT_SIZE, 30).coerceIn(14, 48)

        val timeoutName = p.getString(KEY_SCREENSAVER_TIMEOUT, ScreenSaverTimeout.Minutes5.name) ?: ScreenSaverTimeout.Minutes5.name
        val timeout =
            try {
                ScreenSaverTimeout.valueOf(timeoutName)
            } catch (_: Exception) {
                ScreenSaverTimeout.Minutes5
            }

        val brightnessName = p.getString(KEY_SCREENSAVER_BRIGHTNESS, ScreenSaverBrightness.Auto.name) ?: ScreenSaverBrightness.Auto.name
        val brightness =
            try {
                ScreenSaverBrightness.valueOf(brightnessName)
            } catch (_: Exception) {
                ScreenSaverBrightness.Auto
            }

        val pixelShift = p.getBoolean(KEY_SCREENSAVER_PIXEL_SHIFT, true)
        val duringPlayback = p.getBoolean(KEY_SCREENSAVER_DURING_PLAYBACK, true)
        val screenSaverLyrics = p.getBoolean(KEY_SCREENSAVER_LYRICS, true)
        val downloadDir = p.getString(KEY_DOWNLOAD_DIRECTORY, "") ?: ""
        val lyricSaveModeName = p.getString(KEY_LYRIC_SAVE_MODE, LyricSaveMode.Embedded.name) ?: LyricSaveMode.Embedded.name
        val lyricSaveMode = runCatching { LyricSaveMode.valueOf(lyricSaveModeName) }.getOrDefault(LyricSaveMode.Embedded)
        val saveLyricTranslation = p.getBoolean(KEY_SAVE_LYRIC_TRANSLATION, true)
        val themeModeName = p.getString(KEY_THEME_MODE, ThemeMode.System.name) ?: ThemeMode.System.name
        val themeMode = runCatching { ThemeMode.valueOf(themeModeName) }.getOrDefault(ThemeMode.System)
        val dynamicColor = p.getBoolean(KEY_DYNAMIC_COLOR, true)
        val colorThemeName = p.getString(KEY_COLOR_THEME, AppColorTheme.Default.name) ?: AppColorTheme.Default.name
        val colorTheme = runCatching { AppColorTheme.valueOf(colorThemeName) }.getOrDefault(AppColorTheme.Default)
        val customColorHex = p.getString(KEY_CUSTOM_COLOR_HEX, "#1A73E8") ?: "#1A73E8"
        val amoledDark = p.getBoolean(KEY_AMOLED_DARK, false)
        val enableMcp = p.getBoolean(KEY_ENABLE_MCP_SERVER, false)
        val mcpAllowDelete = p.getBoolean(KEY_MCP_ALLOW_DELETE, false)
        var mcpToken = p.getString(KEY_MCP_AUTH_TOKEN, "") ?: ""
        if (mcpToken.isBlank()) {
            mcpToken = generateSecureToken()
            p.edit().putString(KEY_MCP_AUTH_TOKEN, mcpToken).apply()
        }
        val mcpPort = p.getInt(KEY_MCP_SERVER_PORT, 8090)
        val enableTvDlna = p.getBoolean(KEY_ENABLE_TV_DLNA_RENDERER, true)
        val tvRemoteMaxVol = p.getInt(KEY_TV_REMOTE_MAX_VOLUME_PERCENT, 50).coerceIn(10, 100)

        _settings.value =
            AppSettings(
                preferredQualityTier = tier,
                cellularQualityTier = cellTier,
                enableAudioPassthrough = passthrough,
                enableUsbBitPerfect = usbBitPerfect,
                enableUsbVolumeControl = usbVolumeControl,
                enableLoudnessNormalization = loudnessNormalization,
                enableAutoMatchLyrics = autoLyrics,
                ignoreEmbeddedLyrics = ignoreEmbedded,
                showBilingualLyrics = bilingual,
                islandLyricTransOnly = islandLyricTransOnly,
                enableLiveUpdateLyrics = liveUpdateLyrics,
                enableHyperSuperIsland = hyperSuperIsland,
                enableWordByWordAnim = wordAnim,
                keepScreenOnOnLyrics = keepScreenOn,
                lyricFontSize = font,
                customLyricFontSizeSp = customFontSize,
                screenSaverTimeout = timeout,
                screenSaverBrightness = brightness,
                enablePixelShift = pixelShift,
                enableScreenSaverDuringPlayback = duringPlayback,
                enableScreenSaverLyrics = screenSaverLyrics,
                downloadDirectory = downloadDir,
                lyricSaveMode = lyricSaveMode,
                saveLyricTranslation = saveLyricTranslation,
                themeMode = themeMode,
                dynamicColor = dynamicColor,
                colorTheme = colorTheme,
                customColorHex = customColorHex,
                amoledDark = amoledDark,
                enableMcpServer = enableMcp,
                mcpAllowDelete = mcpAllowDelete,
                mcpAuthToken = mcpToken,
                mcpServerPort = mcpPort,
                enableTvDlnaRenderer = enableTvDlna,
                tvRemoteMaxVolumePercent = tvRemoteMaxVol,
            )
    }

    fun getDefaultDownloadDirectory(): String =
        try {
            val musicDir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MUSIC)
            File(musicDir, "Melodist").absolutePath
        } catch (_: Exception) {
            "/storage/emulated/0/Music/Melodist"
        }

    fun getEffectiveDownloadDirectory(): File {
        val configured = _settings.value.downloadDirectory.trim()
        val targetDir =
            if (configured.isNotBlank()) {
                File(configured)
            } else {
                File(getDefaultDownloadDirectory())
            }
        if (!targetDir.exists()) {
            targetDir.mkdirs()
        }
        return targetDir
    }

    fun setDownloadDirectory(dirPath: String) {
        val normalized = dirPath.trim()
        _settings.value = _settings.value.copy(downloadDirectory = normalized)
        prefs?.edit()?.putString(KEY_DOWNLOAD_DIRECTORY, normalized)?.apply()
    }

    fun setLyricSaveMode(mode: LyricSaveMode) {
        _settings.value = _settings.value.copy(lyricSaveMode = mode)
        prefs?.edit()?.putString(KEY_LYRIC_SAVE_MODE, mode.name)?.apply()
    }

    fun setSaveLyricTranslation(enable: Boolean) {
        _settings.value = _settings.value.copy(saveLyricTranslation = enable)
        prefs?.edit()?.putBoolean(KEY_SAVE_LYRIC_TRANSLATION, enable)?.apply()
    }

    fun setPreferredQualityTier(tier: AudioQualityTier) {
        _settings.value = _settings.value.copy(preferredQualityTier = tier)
        prefs?.edit()?.putString(KEY_PREFERRED_TIER, tier.name)?.apply()
    }

    fun updatePreferredQualityTier(tier: AudioQualityTier) = setPreferredQualityTier(tier)

    fun setCellularQualityTier(tier: AudioQualityTier) {
        _settings.value = _settings.value.copy(cellularQualityTier = tier)
        prefs?.edit()?.putString(KEY_CELLULAR_TIER, tier.name)?.apply()
    }

    fun setEnableAudioPassthrough(enable: Boolean) {
        _settings.value = _settings.value.copy(enableAudioPassthrough = enable)
        prefs?.edit()?.putBoolean(KEY_AUDIO_PASSTHROUGH, enable)?.apply()
        onAudioPassthroughChangedListener?.invoke(enable)
    }

    fun updateAudioPassthrough(enable: Boolean) = setEnableAudioPassthrough(enable)

    fun setEnableUsbBitPerfect(enable: Boolean) {
        _settings.value = _settings.value.copy(enableUsbBitPerfect = enable)
        prefs?.edit()?.putBoolean(KEY_USB_BIT_PERFECT, enable)?.apply()
        onUsbBitPerfectChangedListener?.invoke(enable)
    }

    fun setEnableUsbVolumeControl(enable: Boolean) {
        _settings.value = _settings.value.copy(enableUsbVolumeControl = enable)
        prefs?.edit()?.putBoolean(KEY_USB_VOLUME_CONTROL, enable)?.apply()
        onUsbVolumeControlChangedListener?.invoke(enable)
    }

    fun setEnableAutoMatchLyrics(enable: Boolean) {
        _settings.value = _settings.value.copy(enableAutoMatchLyrics = enable)
        prefs?.edit()?.putBoolean(KEY_AUTO_MATCH_LYRICS, enable)?.apply()
    }

    fun updateAutoMatchLyrics(enable: Boolean) = setEnableAutoMatchLyrics(enable)

    fun setIgnoreEmbeddedLyrics(enable: Boolean) {
        _settings.value = _settings.value.copy(ignoreEmbeddedLyrics = enable)
        prefs?.edit()?.putBoolean(KEY_IGNORE_EMBEDDED_LYRICS, enable)?.apply()
    }

    fun updateIgnoreEmbeddedLyrics(enable: Boolean) = setIgnoreEmbeddedLyrics(enable)

    fun setShowBilingualTranslation(enable: Boolean) {
        _settings.value = _settings.value.copy(showBilingualLyrics = enable)
        prefs?.edit()?.putBoolean(KEY_BILINGUAL_TRANS, enable)?.apply()
    }

    fun updateShowBilingualLyrics(enable: Boolean) = setShowBilingualTranslation(enable)

    fun setIslandLyricTransOnly(enable: Boolean) {
        _settings.value = _settings.value.copy(islandLyricTransOnly = enable)
        prefs?.edit()?.putBoolean(KEY_ISLAND_LYRIC_TRANS_ONLY, enable)?.apply()
    }

    fun setEnableLiveUpdateLyrics(enable: Boolean) {
        _settings.value = _settings.value.copy(enableLiveUpdateLyrics = enable)
        prefs?.edit()?.putBoolean(KEY_LIVE_UPDATE_LYRICS, enable)?.apply()
    }

    fun setEnableHyperSuperIsland(enable: Boolean) {
        _settings.value = _settings.value.copy(enableHyperSuperIsland = enable)
        prefs?.edit()?.putBoolean(KEY_HYPER_SUPER_ISLAND, enable)?.apply()
    }

    fun setEnableWordByWordAnimation(enable: Boolean) {
        _settings.value = _settings.value.copy(enableWordByWordAnim = enable)
        prefs?.edit()?.putBoolean(KEY_WORD_ANIM, enable)?.apply()
    }

    fun setKeepScreenOnOnLyrics(enable: Boolean) {
        _settings.value = _settings.value.copy(keepScreenOnOnLyrics = enable)
        prefs?.edit()?.putBoolean(KEY_KEEP_SCREEN_ON_ON_LYRICS, enable)?.apply()
    }

    fun setLyricFontSize(size: LyricFontSize) {
        _settings.value = _settings.value.copy(lyricFontSize = size)
        prefs?.edit()?.putString(KEY_LYRIC_FONT_SIZE, size.name)?.apply()
    }

    fun updateLyricFontSize(size: LyricFontSize) = setLyricFontSize(size)

    fun setCustomLyricFontSize(sizeSp: Int) {
        val clamped = sizeSp.coerceIn(14, 48)
        _settings.value =
            _settings.value.copy(
                customLyricFontSizeSp = clamped,
                lyricFontSize = LyricFontSize.Custom,
            )
        prefs
            ?.edit()
            ?.putInt(KEY_CUSTOM_LYRIC_FONT_SIZE, clamped)
            ?.putString(KEY_LYRIC_FONT_SIZE, LyricFontSize.Custom.name)
            ?.apply()
    }

    fun updateCustomLyricFontSize(sizeSp: Int) = setCustomLyricFontSize(sizeSp)

    fun setScreenSaverTimeout(timeout: ScreenSaverTimeout) {
        _settings.value = _settings.value.copy(screenSaverTimeout = timeout)
        prefs?.edit()?.putString(KEY_SCREENSAVER_TIMEOUT, timeout.name)?.apply()
    }

    fun updateScreenSaverTimeout(timeout: ScreenSaverTimeout) = setScreenSaverTimeout(timeout)

    fun setScreenSaverBrightness(brightness: ScreenSaverBrightness) {
        _settings.value = _settings.value.copy(screenSaverBrightness = brightness)
        prefs?.edit()?.putString(KEY_SCREENSAVER_BRIGHTNESS, brightness.name)?.apply()
    }

    fun updateScreenSaverBrightness(brightness: ScreenSaverBrightness) = setScreenSaverBrightness(brightness)

    fun setEnablePixelShift(enable: Boolean) {
        _settings.value = _settings.value.copy(enablePixelShift = enable)
        prefs?.edit()?.putBoolean(KEY_SCREENSAVER_PIXEL_SHIFT, enable)?.apply()
    }

    fun updateEnablePixelShift(enable: Boolean) = setEnablePixelShift(enable)

    fun setEnableScreenSaverDuringPlayback(enable: Boolean) {
        _settings.value = _settings.value.copy(enableScreenSaverDuringPlayback = enable)
        prefs?.edit()?.putBoolean(KEY_SCREENSAVER_DURING_PLAYBACK, enable)?.apply()
    }

    fun updateEnableScreenSaverDuringPlayback(enable: Boolean) = setEnableScreenSaverDuringPlayback(enable)

    fun setEnableScreenSaverLyrics(enable: Boolean) {
        _settings.value = _settings.value.copy(enableScreenSaverLyrics = enable)
        prefs?.edit()?.putBoolean(KEY_SCREENSAVER_LYRICS, enable)?.apply()
    }

    fun updateEnableScreenSaverLyrics(enable: Boolean) = setEnableScreenSaverLyrics(enable)

    fun setThemeMode(mode: ThemeMode) {
        _settings.value = _settings.value.copy(themeMode = mode)
        prefs?.edit()?.putString(KEY_THEME_MODE, mode.name)?.apply()
    }

    fun setDynamicColor(enable: Boolean) {
        _settings.value = _settings.value.copy(dynamicColor = enable)
        prefs?.edit()?.putBoolean(KEY_DYNAMIC_COLOR, enable)?.apply()
    }

    fun setColorTheme(theme: AppColorTheme) {
        _settings.value = _settings.value.copy(colorTheme = theme)
        prefs?.edit()?.putString(KEY_COLOR_THEME, theme.name)?.apply()
    }

    fun setCustomColorHex(hex: String) {
        val trimmed = hex.trim()
        val formatted = if (trimmed.startsWith("#")) trimmed else "#$trimmed"
        _settings.value =
            _settings.value.copy(
                customColorHex = formatted,
                colorTheme = AppColorTheme.Custom,
            )
        prefs
            ?.edit()
            ?.putString(KEY_CUSTOM_COLOR_HEX, formatted)
            ?.putString(KEY_COLOR_THEME, AppColorTheme.Custom.name)
            ?.apply()
    }

    fun setAmoledDark(enable: Boolean) {
        _settings.value = _settings.value.copy(amoledDark = enable)
        prefs?.edit()?.putBoolean(KEY_AMOLED_DARK, enable)?.apply()
    }

    private fun generateSecureToken(): String {
        val chars = "0123456789abcdef"
        val secureRandom = java.security.SecureRandom()
        return (1..16).map { chars[secureRandom.nextInt(chars.length)] }.joinToString("")
    }

    fun setEnableMcpServer(enable: Boolean) {
        _settings.value = _settings.value.copy(enableMcpServer = enable)
        prefs?.edit()?.putBoolean(KEY_ENABLE_MCP_SERVER, enable)?.apply()
    }

    fun setEnableLoudnessNormalization(enable: Boolean) {
        _settings.value = _settings.value.copy(enableLoudnessNormalization = enable)
        prefs?.edit()?.putBoolean(KEY_ENABLE_LOUDNESS_NORMALIZATION, enable)?.apply()
    }

    fun setEnableTvDlnaRenderer(enable: Boolean) {
        _settings.value = _settings.value.copy(enableTvDlnaRenderer = enable)
        prefs?.edit()?.putBoolean(KEY_ENABLE_TV_DLNA_RENDERER, enable)?.apply()
    }

    fun setTvRemoteMaxVolumePercent(percent: Int) {
        val clamped = percent.coerceIn(10, 100)
        _settings.value = _settings.value.copy(tvRemoteMaxVolumePercent = clamped)
        prefs?.edit()?.putInt(KEY_TV_REMOTE_MAX_VOLUME_PERCENT, clamped)?.apply()
    }

    fun setMcpAllowDelete(allow: Boolean) {
        _settings.value = _settings.value.copy(mcpAllowDelete = allow)
        prefs?.edit()?.putBoolean(KEY_MCP_ALLOW_DELETE, allow)?.apply()
    }

    fun setMcpServerPort(port: Int) {
        _settings.value = _settings.value.copy(mcpServerPort = port)
        prefs?.edit()?.putInt(KEY_MCP_SERVER_PORT, port)?.apply()
    }

    fun regenerateMcpAuthToken(): String {
        val newToken = generateSecureToken()
        _settings.value = _settings.value.copy(mcpAuthToken = newToken)
        prefs?.edit()?.putString(KEY_MCP_AUTH_TOKEN, newToken)?.apply()
        return newToken
    }

    var mediaCacheSizeProvider: (() -> Long)? = null
    var mediaQuotaProvider: (() -> Long)? = null
    var cachedTrackCountProvider: (() -> Int)? = null
    var mediaCacheClearAction: (suspend () -> Boolean)? = null
    var imageCacheClearAction: (suspend () -> Boolean)? = null

    fun calculateCacheUsage() = refreshCacheUsage()

    fun clearImageAndTempCache() {
        scope.launch { clearMediaAndImageCache() }
    }

    fun clearAllCaches() {
        scope.launch { clearAllCacheData() }
    }

    fun clearMatchedLyricCache() {
        scope.launch { clearMatchedLyricsCache() }
    }

    /**
     * 异步扫描并统计应用各级缓存目录的磁盘占用（包括图片、流媒体切片、歌词与其他文件）。
     *
     * @param context 可选上下文对象，用于未初始化时触发绑定
     */
    fun refreshCacheUsage(context: Context? = null) {
        if (context != null && appContext == null) {
            init(context)
        }
        val ctx = appContext ?: context?.applicationContext ?: return
        scope.launch(Dispatchers.IO) {
            try {
                var imgBytes = 0L
                var lyricsBytes = 0L
                var mediaBytes = mediaCacheSizeProvider?.invoke() ?: 0L
                var otherBytes = 0L

                val cacheDirs = listOfNotNull(ctx.cacheDir, ctx.externalCacheDir)
                for (cacheDir in cacheDirs) {
                    if (!cacheDir.exists()) continue
                    val mediaDir = File(cacheDir, "media_cache")
                    if (mediaDir.exists()) {
                        mediaBytes = maxOf(mediaBytes, calculateDirSize(mediaDir))
                    }
                    cacheDir.listFiles()?.forEach { file ->
                        when (file.name) {
                            "image_cache", "coil_cache", "local_covers", "covers" -> {
                                imgBytes += calculateDirSize(file)
                            }

                            "matched_lyrics", "lyrics", "cached_lyrics", "lyric_offsets.json" -> {
                                lyricsBytes += calculateDirSize(file)
                            }

                            "media_cache" -> {
                                // 已经通过 maxOf 统计
                            }

                            else -> {
                                if (file.isDirectory) {
                                    otherBytes += calculateDirSize(file)
                                } else {
                                    otherBytes += file.length()
                                }
                            }
                        }
                    }
                }

                val mediaQuota = mediaQuotaProvider?.invoke() ?: 0L
                val trackCount = cachedTrackCountProvider?.invoke() ?: 0

                _cacheUsage.value =
                    CacheUsageDetail(
                        imageCacheBytes = imgBytes,
                        mediaCacheBytes = mediaBytes,
                        lyricsCacheBytes = lyricsBytes,
                        otherCacheBytes = otherBytes,
                        mediaQuotaBytes = mediaQuota,
                        cachedTrackCount = trackCount,
                    )
            } catch (e: Exception) {
                Log.w(TAG, "Error calculating cache usage", e)
            }
        }
    }

    /**
     * 清理媒体音频切片与非必要图片缓存（保留本地/WebDAV 歌曲封面、匹配歌词和登录持久化数据）。
     *
     * @return 清理完成返回 true，发生异常或未初始化返回 false
     */
    suspend fun clearMediaAndImageCache(): Boolean =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: return@withContext false
            try {
                val mediaCleared = mediaCacheClearAction?.invoke() ?: true
                val imageCleared = imageCacheClearAction?.invoke() ?: true

                val cacheDir = ctx.cacheDir
                val preservedFolders =
                    setOf(
                        "covers",
                        "local_covers",
                        "lyrics",
                        "matched_lyrics",
                        "cached_lyrics",
                        "media_cache",
                        "image_cache",
                    )
                val preservedFiles = setOf("lyric_offsets.json")
                cacheDir.listFiles()?.forEach { file ->
                    if (!preservedFolders.contains(file.name) && !preservedFiles.contains(file.name)) {
                        deleteRecursively(file)
                    }
                }
                File(cacheDir, "covers").mkdirs()
                File(cacheDir, "local_covers").mkdirs()
                File(cacheDir, "webdav").mkdirs()
                File(cacheDir, "lyrics").mkdirs()
                File(cacheDir, "matched_lyrics").mkdirs()
                File(cacheDir, "cached_lyrics").mkdirs()
                File(cacheDir, "image_cache").mkdirs()
                File(cacheDir, "media_cache").mkdirs()
                LocalMusicManager.onCacheCleared()
                WebDavManager.onCacheCleared()
                LocalMusicManager.healMissingCovers()
                refreshCacheUsage()
                mediaCleared && imageCleared
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to clear media and image cache", e)
                false
            }
        }

    /**
     * 一键清空全量临时媒体与易失网络缓存（保留轻量 WebP 专辑封面与匹配歌词）。
     *
     * @return 清理完成返回 true，发生异常或未初始化返回 false
     */
    suspend fun clearAllCacheData(): Boolean =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: return@withContext false
            try {
                val mediaCleared = mediaCacheClearAction?.invoke() ?: true
                val imageCleared = imageCacheClearAction?.invoke() ?: true

                val cacheDir = ctx.cacheDir
                val preservedFolders =
                    setOf(
                        "covers",
                        "local_covers",
                        "lyrics",
                        "matched_lyrics",
                        "cached_lyrics",
                        "media_cache",
                        "image_cache",
                    )
                val preservedFiles = setOf("lyric_offsets.json")
                cacheDir.listFiles()?.forEach { file ->
                    if (!preservedFolders.contains(file.name) && !preservedFiles.contains(file.name)) {
                        deleteRecursively(file)
                    }
                }
                File(cacheDir, "covers").mkdirs()
                File(cacheDir, "local_covers").mkdirs()
                File(cacheDir, "webdav").mkdirs()
                File(cacheDir, "lyrics").mkdirs()
                File(cacheDir, "matched_lyrics").mkdirs()
                File(cacheDir, "cached_lyrics").mkdirs()
                File(cacheDir, "image_cache").mkdirs()
                File(cacheDir, "media_cache").mkdirs()
                cleanStaleInstallers()
                LocalMusicManager.onCacheCleared()
                WebDavManager.onCacheCleared()
                LocalMusicManager.healMissingCovers()
                refreshCacheUsage()
                mediaCleared && imageCleared
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to clear all cache", e)
                false
            }
        }

    /**
     * 清空全部已匹配的离线歌词缓存目录并重建空目录。
     *
     * @return 清理完成返回 true，发生异常或未初始化返回 false
     */
    suspend fun clearMatchedLyricsCache(): Boolean =
        withContext(Dispatchers.IO) {
            val ctx = appContext ?: return@withContext false
            try {
                val lyricsDir = File(ctx.cacheDir, "matched_lyrics")
                if (lyricsDir.exists()) {
                    deleteRecursively(lyricsDir)
                    lyricsDir.mkdirs()
                }
                refreshCacheUsage()
                true
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to clear lyrics cache", e)
                false
            }
        }

    private fun calculateDirSize(dir: File): Long {
        var size = 0L
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        dir.listFiles()?.forEach { child ->
            size += if (child.isDirectory) calculateDirSize(child) else child.length()
        }
        return size
    }

    private fun deleteRecursively(file: File) {
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteRecursively(it) }
        }
        file.delete()
    }

    /**
     * 清理应用私有目录中的历史临时 APK 安装包（包括 .apk, .apk.tmp, .apk.download）。
     */
    fun cleanStaleInstallers() {
        val ctx = appContext ?: return
        try {
            val candidateDirs = mutableListOf<File>()
            candidateDirs.add(ctx.cacheDir)
            ctx.externalCacheDir?.let { candidateDirs.add(it) }
            ctx.filesDir?.let { candidateDirs.add(it) }
            ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)?.let { candidateDirs.add(it) }

            for (dir in candidateDirs) {
                if (dir.exists()) {
                    deleteApkFilesRecursively(dir)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clean stale installer files", e)
        }
    }

    fun cleanStaleInstallersAsync() {
        scope.launch(Dispatchers.IO) {
            cleanStaleInstallers()
        }
    }

    private fun deleteApkFilesRecursively(file: File) {
        if (file.isDirectory) {
            file.listFiles()?.forEach { deleteApkFilesRecursively(it) }
        } else if (file.isFile) {
            val name = file.name.lowercase()
            if (name.endsWith(".apk") || name.endsWith(".apk.tmp") || name.endsWith(".apk.download")) {
                file.delete()
            }
        }
    }
}
