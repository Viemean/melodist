package org.melodist.mobile.hyper

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

internal enum class ShizukuAuthStatus {
    UNAVAILABLE,
    NOT_GRANTED,
    GRANTED,
}

/**
 * 被动式 Shizuku XMSF 网络阻断辅助器，仅在 Shizuku 已运行且已授权时生效。
 */
internal object ShizukuXmsfBypass {
    private const val TAG = "HyperShizukuXmsf"
    private const val XMSF_PACKAGE = "com.xiaomi.xmsf"
    private const val PREFS_NAME = "hyper_xmsf_state"
    private const val KEY_BLOCKED = "xmsf_networking_blocked"
    private const val OEM_DENY_CHAIN = 9
    private const val RULE_DEFAULT = 0
    private const val RULE_DENY = 2
    private const val REQ_CODE_SHIZUKU = 3603

    @Volatile
    private var hiddenApiExempted = false

    fun getAuthStatus(): ShizukuAuthStatus =
        runCatching {
            when {
                !Shizuku.pingBinder() -> ShizukuAuthStatus.UNAVAILABLE
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuAuthStatus.GRANTED
                else -> ShizukuAuthStatus.NOT_GRANTED
            }
        }.getOrDefault(ShizukuAuthStatus.UNAVAILABLE)

    fun isShizukuReady(): Boolean = getAuthStatus() == ShizukuAuthStatus.GRANTED

    fun requestPermission(onResult: (Boolean) -> Unit) {
        when (getAuthStatus()) {
            ShizukuAuthStatus.GRANTED -> {
                onResult(true)
            }

            ShizukuAuthStatus.UNAVAILABLE -> {
                onResult(false)
            }

            ShizukuAuthStatus.NOT_GRANTED -> {
                if (runCatching { Shizuku.isPreV11() }.getOrDefault(false)) {
                    onResult(false)
                    return
                }
                val listener =
                    object : Shizuku.OnRequestPermissionResultListener {
                        override fun onRequestPermissionResult(
                            requestCode: Int,
                            grantResult: Int,
                        ) {
                            if (requestCode != REQ_CODE_SHIZUKU) return
                            Shizuku.removeRequestPermissionResultListener(this)
                            onResult(grantResult == PackageManager.PERMISSION_GRANTED)
                        }
                    }
                Shizuku.addRequestPermissionResultListener(listener)
                runCatching {
                    Shizuku.requestPermission(REQ_CODE_SHIZUKU)
                }.onFailure { error ->
                    Shizuku.removeRequestPermissionResultListener(listener)
                    Log.w(TAG, "Failed to request Shizuku permission", error)
                    onResult(false)
                }
            }
        }
    }

    fun isMarkedBlocked(context: Context): Boolean = prefs(context).getBoolean(KEY_BLOCKED, false)

    suspend fun recoverIfNeeded(context: Context) {
        if (!isMarkedBlocked(context)) return
        if (!isShizukuReady()) return
        Log.i(TAG, "Restoring XMSF networking left blocked by a previous process")
        setXmsfNetworkingEnabled(context, enabled = true)
    }

    suspend fun setXmsfNetworkingEnabled(
        context: Context,
        enabled: Boolean,
    ): Boolean {
        val appContext = context.applicationContext
        val uid =
            runCatching {
                appContext.packageManager.getPackageUid(XMSF_PACKAGE, 0)
            }.getOrNull()

        return if (uid == null) {
            markBlocked(appContext, false)
            false
        } else if (!isShizukuReady()) {
            false
        } else {
            withContext(Dispatchers.IO) {
                if (!enabled) {
                    markBlocked(appContext, true)
                }
                val succeeded =
                    runCatching {
                        installHiddenApiExemptions()
                        applyFirewallRule(uid = uid, enabled = enabled)
                        true
                    }.onFailure { error ->
                        Log.w(TAG, "Failed to ${if (enabled) "restore" else "block"} XMSF networking", error)
                    }.getOrDefault(false)

                if (succeeded && enabled) {
                    markBlocked(appContext, false)
                } else if (!succeeded && !enabled) {
                    markBlocked(appContext, false)
                }
                succeeded
            }
        }
    }

    private fun applyFirewallRule(
        uid: Int,
        enabled: Boolean,
    ) {
        val rule = if (enabled) RULE_DEFAULT else RULE_DENY
        val connectivityResult =
            runCatching {
                val service =
                    getWrappedInterface(
                        serviceName = "connectivity",
                        stubClassName = "android.net.IConnectivityManager\$Stub",
                    )
                if (!enabled) {
                    invokeChainEnable(service, OEM_DENY_CHAIN, true)
                }
                invokeUidRule(service, OEM_DENY_CHAIN, uid, rule)
            }
        if (connectivityResult.isSuccess) return

        val netMgmtService =
            getWrappedInterface(
                serviceName = "network_management",
                stubClassName = "android.os.INetworkManagementService\$Stub",
            )
        if (!enabled) {
            invokeChainEnable(netMgmtService, OEM_DENY_CHAIN, true)
        }
        invokeUidRule(netMgmtService, OEM_DENY_CHAIN, uid, rule)
    }

    private fun getWrappedInterface(
        serviceName: String,
        stubClassName: String,
    ): Any {
        val rawBinder =
            SystemServiceHelper.getSystemService(serviceName)
                ?: error("System service unavailable: $serviceName")
        val wrappedBinder = ShizukuBinderWrapper(rawBinder)
        val stubClass = Class.forName(stubClassName)
        val asInterface = stubClass.getMethod("asInterface", IBinder::class.java)
        return asInterface.invoke(null, wrappedBinder)
            ?: error("asInterface returned null for $stubClassName")
    }

    private fun invokeChainEnable(
        service: Any,
        chain: Int,
        enable: Boolean,
    ) {
        val method =
            service.javaClass.methods.firstOrNull { candidate ->
                candidate.name == "setFirewallChainEnabled" &&
                    candidate.parameterTypes.size == 2 &&
                    candidate.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    candidate.parameterTypes[1] == Boolean::class.javaPrimitiveType
            } ?: return
        method.invoke(service, chain, enable)
    }

    private fun invokeUidRule(
        service: Any,
        chain: Int,
        uid: Int,
        rule: Int,
    ) {
        val singleRuleNames = setOf("setUidFirewallRule", "setFirewallUidRule")
        val chainedMethod =
            service.javaClass.methods.firstOrNull { candidate ->
                candidate.name in singleRuleNames &&
                    candidate.parameterTypes.size == 3 &&
                    candidate.parameterTypes.all { it == Int::class.javaPrimitiveType }
            }
        if (chainedMethod != null) {
            chainedMethod.invoke(service, chain, uid, rule)
            return
        }

        val batchRuleNames = setOf("setUidFirewallRules", "setFirewallUidRules")
        val batchChainedMethod =
            service.javaClass.methods.firstOrNull { candidate ->
                candidate.name in batchRuleNames &&
                    candidate.parameterTypes.size == 3 &&
                    candidate.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    candidate.parameterTypes[1] == IntArray::class.java &&
                    candidate.parameterTypes[2] == IntArray::class.java
            }
        if (batchChainedMethod != null) {
            batchChainedMethod.invoke(service, chain, intArrayOf(uid), intArrayOf(rule))
            return
        }

        val legacyMethod =
            service.javaClass.methods.firstOrNull { candidate ->
                candidate.name in singleRuleNames &&
                    candidate.parameterTypes.size == 2 &&
                    candidate.parameterTypes.all { it == Int::class.javaPrimitiveType }
            } ?: error("No compatible setUidFirewallRule method found on ${service.javaClass.name}")
        legacyMethod.invoke(service, uid, rule)
    }

    private fun installHiddenApiExemptions() {
        if (hiddenApiExempted || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        try {
            HiddenApiBypass.addHiddenApiExemptions("")
            hiddenApiExempted = true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to install hidden API exemptions", t)
        }
    }

    private fun markBlocked(
        context: Context,
        blocked: Boolean,
    ) {
        prefs(context).edit {
            putBoolean(KEY_BLOCKED, blocked)
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(
            PREFS_NAME,
            Context.MODE_PRIVATE,
        )
}
