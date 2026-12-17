package com.tme.vivowidget

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Parcel
import android.widget.RemoteViews
import org.json.JSONArray
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 适配 OriginOS 桌面与智慧桌面（负一屏）下发的 `material_bundle` 系统实时毛玻璃参数。
 */
internal object VivoMaterialHelper {
    private const val WIDGET_TYPE_RADIUS = 8
    private const val WIDGET_TYPE_MATERIAL = 10
    private const val EXTRA_WIDGET_TYPE = "widget_type"
    private const val EXTRA_APP_WIDGET_IDS = "appWidgetIds"
    private const val EXTRA_MATERIAL_BUNDLE = "material_bundle"
    private const val EXTRA_RADIUS_CHANGED = "RADIUS_CHANGED"

    private const val STATE_HOST = "state_host"
    private const val STATE_BLUR_STYLE = "state_blur_style"
    private const val STATE_NIGHT_MODE = "state_night_mode"
    private const val STATE_HOST_HIBOARD = 2

    private const val SET_MATERIAL = "setMaterial"
    private const val CLEAR_MATERIAL = "clearMaterial"
    private const val SET_MATERIAL_CORNER_RADIUS = "setMaterialCornerRadius"
    private const val SET_MATERIAL_CUSTOMIZED = "setMaterialCustomized"
    private const val ENABLE_MATERIAL_G2STYLE = "enableMaterialG2Style"
    private const val SET_MATERIAL_FORCE_UPDATE_BG = "setMaterialForceUpdateBg"
    private const val SET_MATERIAL_GROUP_ID = "setMaterialGroupID"
    private const val CHOOSE_MATERIAL_BLUR_ITERATION = "chooseMaterialBlurIteration"
    private const val SET_GLASS_MATERIAL = "setGlassMaterial"
    private const val SET_GLASS_EFFECT_LIGHT = "setGlassEffectLight"
    private const val SET_GLASS_EFFECT_CUSTOMIZED = "setGlassEffectCustomized"
    private const val SET_GLASS_EFFECT_INNER_STROKE_LIGHT = "setGlassEffectInnerStrokeLight"
    private const val SET_BLUR_DYNAMIC_COLOR_PARAMS = "setBlurDynamicColorParams"
    private const val MATERIAL_EFFECT_LEVEL = "materialEffectLevel"
    private const val FALLBACK_BLUR_RADIUS = 150.0f
    private const val FALLBACK_DAY_SATURATION = 15.0f
    private const val FALLBACK_NIGHT_SATURATION = 10.0f
    private const val FALLBACK_DAY_MASK1_COLOR = 0xFFFFFFFF.toInt()
    private const val FALLBACK_DAY_MASK2_COLOR = 0xFFF5F5F7.toInt()
    private const val FALLBACK_NIGHT_MASK1_COLOR = 0xFF1C1C1E.toInt()
    private const val FALLBACK_NIGHT_MASK2_COLOR = 0xFF2C2C2E.toInt()

    private const val DEFAULT_CORNER_PX = 48.0f
    private const val BLUR_STYLE_DAY_1 = 1
    private const val BLUR_STYLE_DAY_2 = 2
    private const val BLUR_STYLE_DAY_7 = 7
    private const val BLUR_STYLE_DAY_9 = 9
    private const val BLUR_STYLE_DAY_11 = 11
    private const val BLUR_STYLE_DAY_13 = 13

    private const val MATERIAL_PREFS_NAME = "melodist_origin_material_prefs"
    private const val KEY_LAST_RADIUS_PX = "last_radius_px"
    private const val KEY_RADIUS_PREFIX = "radius_"
    private const val MATERIAL_FILE_PREFIX = "origin_material_"
    private const val MATERIAL_FILE_SUFFIX = ".bin"

    private val widgetBundles = ConcurrentHashMap<Int, Bundle>()
    private val widgetRadii = ConcurrentHashMap<Int, Float>()

    @Volatile
    private var radiiLoaded = false

    @Volatile
    private var lastRadiusPx: Float = DEFAULT_CORNER_PX

    fun handleMaterialUpdate(
        context: Context,
        intent: Intent,
    ): IntArray? {
        val widgetType = intent.getIntExtra(EXTRA_WIDGET_TYPE, -1)
        if (widgetType != WIDGET_TYPE_MATERIAL && widgetType != WIDGET_TYPE_RADIUS) {
            return null
        }
        val extras = intent.extras ?: return null
        val appWidgetIds = extras.getIntArray(EXTRA_APP_WIDGET_IDS) ?: return null
        ensureRadiiLoaded(context)

        val radiusJson = extras.getString(EXTRA_RADIUS_CHANGED)
        if (!radiusJson.isNullOrBlank()) {
            parseOuterCornerRadii(context, radiusJson, appWidgetIds)
        }

        if (widgetType == WIDGET_TYPE_MATERIAL) {
            val bundle = extras.getBundle(EXTRA_MATERIAL_BUNDLE)
            if (bundle != null) {
                for (id in appWidgetIds) {
                    widgetBundles[id] = bundle
                    saveMaterialBundle(context, id, bundle)
                }
            }
        }
        return appWidgetIds
    }

    fun getMaterialBundle(
        context: Context,
        widgetId: Int,
    ): Bundle? {
        ensureRadiiLoaded(context)
        widgetBundles[widgetId]?.let { return it }
        val loaded = loadMaterialBundle(context, widgetId) ?: return null
        widgetBundles[widgetId] = loaded
        return loaded
    }

    fun applyMaterialToRoot(
        views: RemoteViews,
        rootViewId: Int,
        widgetId: Int,
        bundle: Bundle,
        isSystemNight: Boolean = false,
    ): Boolean {
        val setMaterialBundle = bundle.getBundle(SET_MATERIAL) ?: return false

        views.setBundle(rootViewId, CLEAR_MATERIAL, Bundle())
        views.setBundle(rootViewId, SET_MATERIAL, setMaterialBundle)

        if (bundle.containsKey(SET_MATERIAL_FORCE_UPDATE_BG)) {
            views.setBoolean(
                rootViewId,
                SET_MATERIAL_FORCE_UPDATE_BG,
                bundle.getBoolean(SET_MATERIAL_FORCE_UPDATE_BG),
            )
        }
        if (bundle.containsKey(SET_MATERIAL_GROUP_ID)) {
            views.setInt(rootViewId, SET_MATERIAL_GROUP_ID, bundle.getInt(SET_MATERIAL_GROUP_ID))
        }
        if (bundle.containsKey(ENABLE_MATERIAL_G2STYLE)) {
            views.setBoolean(
                rootViewId,
                ENABLE_MATERIAL_G2STYLE,
                bundle.getBoolean(ENABLE_MATERIAL_G2STYLE),
            )
        }

        val customized = bundle.getBundle(SET_MATERIAL_CUSTOMIZED)
        if (customized != null) {
            views.setBundle(rootViewId, SET_MATERIAL_CUSTOMIZED, Bundle(customized))
        } else if (setMaterialBundle.getInt("style", 0) == 0) {
            // OriginOS 7 hiboard passes a 15-element array to RemoteViewsUtils (which only accepts 8/10/13),
            // dropping setMaterialCustomized and leaving style=0 fully transparent unless synthesized.
            views.setBundle(
                rootViewId,
                SET_MATERIAL_CUSTOMIZED,
                buildFallbackCustomizedBundle(isDarkBlurSurface(bundle, isSystemNight)),
            )
        }

        if (bundle.containsKey(SET_BLUR_DYNAMIC_COLOR_PARAMS)) {
            views.setInt(
                rootViewId,
                SET_BLUR_DYNAMIC_COLOR_PARAMS,
                bundle.getInt(SET_BLUR_DYNAMIC_COLOR_PARAMS),
            )
        }
        if (bundle.containsKey(CHOOSE_MATERIAL_BLUR_ITERATION)) {
            views.setInt(
                rootViewId,
                CHOOSE_MATERIAL_BLUR_ITERATION,
                bundle.getInt(CHOOSE_MATERIAL_BLUR_ITERATION),
            )
        }

        val bundleRadius = bundle.getFloat(SET_MATERIAL_CORNER_RADIUS, -1f)
        val radius = if (bundleRadius > 0f) bundleRadius else (widgetRadii[widgetId] ?: lastRadiusPx)
        views.setFloat(rootViewId, SET_MATERIAL_CORNER_RADIUS, radius)

        val glassCustomized = bundle.getBundle(SET_GLASS_EFFECT_CUSTOMIZED)
        if (glassCustomized != null) {
            views.setBundle(rootViewId, SET_GLASS_EFFECT_CUSTOMIZED, Bundle(glassCustomized))
        }
        val glassInnerStroke = bundle.getBundle(SET_GLASS_EFFECT_INNER_STROKE_LIGHT)
        if (glassInnerStroke != null) {
            views.setBundle(rootViewId, SET_GLASS_EFFECT_INNER_STROKE_LIGHT, Bundle(glassInnerStroke))
        }

        if (bundle.containsKey(SET_GLASS_MATERIAL)) {
            val level = bundle.getInt(MATERIAL_EFFECT_LEVEL, 2)
            if (level == 0 || level == 1) {
                views.setBundle(rootViewId, SET_GLASS_MATERIAL, bundle.getBundle(SET_GLASS_MATERIAL))
                views.setBundle(
                    rootViewId,
                    SET_GLASS_EFFECT_LIGHT,
                    bundle.getBundle(SET_GLASS_EFFECT_LIGHT),
                )
            }
        }
        return true
    }

    private fun buildFallbackCustomizedBundle(isDark: Boolean): Bundle =
        Bundle().apply {
            putFloat("blurRadius", FALLBACK_BLUR_RADIUS)
            putFloat("saturation", if (isDark) FALLBACK_NIGHT_SATURATION else FALLBACK_DAY_SATURATION)
            putInt("maskColor1", if (isDark) FALLBACK_NIGHT_MASK1_COLOR else FALLBACK_DAY_MASK1_COLOR)
            putFloat("maskOpacity1", if (isDark) 0.50f else 0.12f)
            putInt("maskFusion1", if (isDark) 11 else 10)
            putInt("maskColor2", if (isDark) FALLBACK_NIGHT_MASK2_COLOR else FALLBACK_DAY_MASK2_COLOR)
            putFloat("maskOpacity2", if (isDark) 0.25f else 0.45f)
            putInt("maskFusion2", 0)
            putInt("maskColor3", 0)
            putFloat("maskOpacity3", 0.0f)
            putInt("maskFusion3", 0)
            putFloat("finalOpacity", 1.0f)
            putInt("finalFusion", 0)
        }

    fun isDarkBlurSurface(
        bundle: Bundle,
        isSystemNight: Boolean,
    ): Boolean {
        if (bundle.getBoolean(STATE_NIGHT_MODE, false)) {
            return true
        }
        return when (bundle.getInt(STATE_BLUR_STYLE, -1)) {
            BLUR_STYLE_DAY_1,
            BLUR_STYLE_DAY_2,
            BLUR_STYLE_DAY_7,
            BLUR_STYLE_DAY_9,
            BLUR_STYLE_DAY_11,
            BLUR_STYLE_DAY_13,
            -> false

            -1 -> isSystemNight

            else -> if (bundle.getInt(STATE_HOST) == STATE_HOST_HIBOARD) isSystemNight else true
        }
    }

    private fun parseOuterCornerRadii(
        context: Context,
        raw: String,
        appWidgetIds: IntArray,
    ) {
        try {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("[")) {
                val single = trimmed.toFloatOrNull()?.takeIf { it > 0f } ?: return
                lastRadiusPx = single
                for (id in appWidgetIds) {
                    widgetRadii[id] = single
                }
                saveRadii(context, appWidgetIds, single)
                return
            }
            val arr = JSONArray(trimmed)
            val updatedIds = mutableListOf<Int>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val value = obj.optDouble("outerCornerValue", -1.0).toFloat()
                if (value <= 0f) continue
                lastRadiusPx = value
                val id = obj.optInt("id", -1)
                if (id > 0) {
                    widgetRadii[id] = value
                    updatedIds.add(id)
                } else {
                    for (targetId in appWidgetIds) {
                        widgetRadii[targetId] = value
                        updatedIds.add(targetId)
                    }
                }
            }
            if (updatedIds.isNotEmpty()) {
                saveRadiiMap(context, updatedIds)
            }
        } catch (_: Exception) {
            // Ignore malformed corner radius payload.
        }
    }

    private fun ensureRadiiLoaded(context: Context) {
        if (radiiLoaded) return
        synchronized(this) {
            if (radiiLoaded) return
            val prefs = context.applicationContext.getSharedPreferences(MATERIAL_PREFS_NAME, Context.MODE_PRIVATE)
            lastRadiusPx = prefs.getFloat(KEY_LAST_RADIUS_PX, DEFAULT_CORNER_PX)
            for ((key, value) in prefs.all) {
                if (key.startsWith(KEY_RADIUS_PREFIX) && value is Float && value > 0f) {
                    val widgetId = key.removePrefix(KEY_RADIUS_PREFIX).toIntOrNull() ?: continue
                    widgetRadii[widgetId] = value
                }
            }
            radiiLoaded = true
        }
    }

    private fun saveRadii(
        context: Context,
        appWidgetIds: IntArray,
        radius: Float,
    ) {
        val prefs = context.applicationContext.getSharedPreferences(MATERIAL_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            putFloat(KEY_LAST_RADIUS_PX, lastRadiusPx)
            for (id in appWidgetIds) {
                putFloat("$KEY_RADIUS_PREFIX$id", radius)
            }
            apply()
        }
    }

    private fun saveRadiiMap(
        context: Context,
        widgetIds: List<Int>,
    ) {
        val prefs = context.applicationContext.getSharedPreferences(MATERIAL_PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            putFloat(KEY_LAST_RADIUS_PX, lastRadiusPx)
            for (id in widgetIds) {
                widgetRadii[id]?.let { putFloat("$KEY_RADIUS_PREFIX$id", it) }
            }
            apply()
        }
    }

    private fun saveMaterialBundle(
        context: Context,
        widgetId: Int,
        bundle: Bundle,
    ) {
        val parcel = Parcel.obtain()
        try {
            bundle.writeToParcel(parcel, 0)
            val bytes = parcel.marshall()
            val file = File(context.applicationContext.filesDir, "$MATERIAL_FILE_PREFIX$widgetId$MATERIAL_FILE_SUFFIX")
            file.writeBytes(bytes)
        } catch (_: Exception) {
            // Ignore non-parcelable or disk write errors.
        } finally {
            parcel.recycle()
        }
    }

    private fun loadMaterialBundle(
        context: Context,
        widgetId: Int,
    ): Bundle? {
        val file = File(context.applicationContext.filesDir, "$MATERIAL_FILE_PREFIX$widgetId$MATERIAL_FILE_SUFFIX")
        if (!file.exists()) return null
        val parcel = Parcel.obtain()
        return try {
            val bytes = file.readBytes()
            parcel.unmarshall(bytes, 0, bytes.size)
            parcel.setDataPosition(0)
            Bundle.CREATOR.createFromParcel(parcel).apply {
                classLoader = context.applicationContext.classLoader
            }
        } catch (_: Exception) {
            null
        } finally {
            parcel.recycle()
        }
    }
}
