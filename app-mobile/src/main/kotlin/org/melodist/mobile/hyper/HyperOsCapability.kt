package org.melodist.mobile.hyper

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * ROM 类型识别与 HyperOS 3 焦点通知/实况通知能力检测。
 */
internal object HyperOsCapability {
    private const val FOCUS_PROTOCOL_SETTING = "notification_focus_protocol"
    private const val PROTOCOL_HYPER_OS_3 = 3
    private const val HYPER_LIVE_UPDATE_MAJOR = 3
    private const val HYPER_LIVE_UPDATE_MINOR = 0
    private const val HYPER_LIVE_UPDATE_PATCH = 300
    private const val CAPSULE_UNITS_COMPACT = 8
    private const val CAPSULE_UNITS_CUSTOM_ROM = 16
    private const val ONE_UI_CAPSULE_ALPHA = 160
    private const val ONE_UI_CAPSULE_RGB = 24
    private const val PROP_FEATURE_ISLAND = "persist.sys.feature.island"
    private const val PROP_HYPER_OS_VERSION = "ro.mi.os.version.name"
    private const val FOCUS_PUBLIC_URI = "content://miui.statusbar.notification.public"
    private const val METHOD_CAN_SHOW_FOCUS = "canShowFocus"

    fun isHyperOs3(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return false
        }
        val islandProp = getSystemProperty(PROP_FEATURE_ISLAND).trim().lowercase()
        if (islandProp == "false" || islandProp == "0") {
            return false
        }
        val protocol =
            runCatching {
                Settings.System.getInt(context.contentResolver, FOCUS_PROTOCOL_SETTING, 0)
            }.getOrDefault(0)
        if (protocol >= PROTOCOL_HYPER_OS_3) {
            return true
        }
        if (!isXiaomiDevice()) {
            return false
        }
        if (islandProp == "true" || islandProp == "1" || getSystemPropertyBoolean(PROP_FEATURE_ISLAND, false)) {
            return true
        }
        val hyperOsVersion = getSystemProperty(PROP_HYPER_OS_VERSION)
        return hyperOsVersion.isNotEmpty() && isVersionAtLeast(hyperOsVersion, PROTOCOL_HYPER_OS_3, 0, 0)
    }

    fun isLiveUpdateSupported(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
        if (getRomType() == "HyperOS") {
            return isHyperOsVersionAtLeast(
                HYPER_LIVE_UPDATE_MAJOR,
                HYPER_LIVE_UPDATE_MINOR,
                HYPER_LIVE_UPDATE_PATCH,
            )
        }
        return true
    }

    fun usesCompactProgressBarCapsule(): Boolean =
        when (getRomType()) {
            "AOSP", "OneUI" -> true
            else -> false
        }

    fun resolveLiveUpdateCapsuleMaxUnits(): Int =
        when (getRomType()) {
            "AOSP", "OneUI" -> CAPSULE_UNITS_COMPACT
            else -> CAPSULE_UNITS_CUSTOM_ROM
        }

    fun resolveLiveUpdateNotificationColor(accentColor: Int): Int =
        if (getRomType() == "OneUI") {
            Color.argb(ONE_UI_CAPSULE_ALPHA, ONE_UI_CAPSULE_RGB, ONE_UI_CAPSULE_RGB, ONE_UI_CAPSULE_RGB)
        } else {
            accentColor
        }

    fun getRomType(): String {
        val isHyper =
            getSystemProperty("ro.mi.os.version.name").isNotEmpty() ||
                getSystemProperty("ro.miui.ui.version.name").isNotEmpty()
        val isOneUi =
            getSystemProperty("ro.build.version.sem").isNotEmpty() ||
                getSystemProperty("ro.build.version.sep").isNotEmpty() ||
                Build.MANUFACTURER.equals("samsung", ignoreCase = true)
        return when {
            isHyper -> "HyperOS"
            getSystemProperty("ro.build.version.opporom").isNotEmpty() -> "ColorOS"
            getSystemProperty("ro.vivo.os.version").isNotEmpty() -> "OriginOS"
            getSystemProperty("ro.flyme.ui.version.name").isNotEmpty() -> "Flyme"
            isOneUi -> "OneUI"
            getSystemProperty("ro.build.version.magic").isNotEmpty() -> "MagicOS"
            getSystemProperty("ro.build.version.realmerom").isNotEmpty() -> "RealmeUI"
            else -> "AOSP"
        }
    }

    fun hasFocusPermission(context: Context): Boolean =
        runCatching {
            val uri = Uri.parse(FOCUS_PUBLIC_URI)
            val extras = Bundle().apply { putString("package", context.packageName) }
            val result =
                context.contentResolver
                    .acquireUnstableContentProviderClient(uri)
                    ?.use { client ->
                        client.call(METHOD_CAN_SHOW_FOCUS, null, extras)
                    }
            result?.getBoolean(METHOD_CAN_SHOW_FOCUS, false) ?: false
        }.getOrDefault(false)

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun isHyperOsVersionAtLeast(
        major: Int,
        minor: Int,
        patch: Int,
    ): Boolean {
        val hyperOsVersion = getSystemProperty("ro.mi.os.version.name")
        if (hyperOsVersion.isNotEmpty() && isVersionAtLeast(hyperOsVersion, major, minor, patch)) {
            return true
        }
        val incremental = getSystemProperty("ro.build.version.incremental")
        return incremental.isNotEmpty() && isVersionAtLeast(incremental, major, minor, patch)
    }

    private fun isVersionAtLeast(
        versionStr: String,
        major: Int,
        minor: Int,
        patch: Int,
    ): Boolean {
        val parts = versionStr.removePrefix("OS").trim().split(".")
        if (parts.isEmpty()) return false
        val vMajor = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val vMinor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val vPatch = parts.getOrNull(2)?.toIntOrNull() ?: 0
        return vMajor > major ||
            (vMajor == major && vMinor > minor) ||
            (vMajor == major && vMinor == minor && vPatch >= patch)
    }

    private fun isXiaomiDevice(): Boolean =
        getRomType() == "HyperOS" ||
            Build.MANUFACTURER.equals("xiaomi", ignoreCase = true) ||
            Build.BRAND.equals("xiaomi", ignoreCase = true) ||
            Build.BRAND.equals("redmi", ignoreCase = true) ||
            Build.BRAND.equals("poco", ignoreCase = true)

    @SuppressLint("PrivateApi")
    private fun getSystemProperty(key: String): String =
        runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val getMethod = clazz.getMethod("get", String::class.java)
            (getMethod.invoke(null, key) as? String).orEmpty()
        }.getOrDefault("")

    @SuppressLint("PrivateApi")
    private fun getSystemPropertyBoolean(
        key: String,
        defaultValue: Boolean,
    ): Boolean =
        runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val getBooleanMethod =
                clazz.getMethod("getBoolean", String::class.java, Boolean::class.javaPrimitiveType)
            (getBooleanMethod.invoke(null, key, defaultValue) as? Boolean) ?: defaultValue
        }.getOrDefault(defaultValue)
}
