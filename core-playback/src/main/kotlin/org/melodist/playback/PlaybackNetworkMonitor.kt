package org.melodist.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 监听系统默认网络恢复与切换事件，用于触发卡顿或断网播放的自动重连。
 */
internal class PlaybackNetworkMonitor(
    private val scope: CoroutineScope,
    private val onNetworkRecovered: () -> Unit,
) {
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var debounceJob: Job? = null

    @Volatile
    private var registered = false

    @Volatile
    private var hasReceivedInitialState = false

    @Volatile
    private var isNetworkAvailable = false

    @Volatile
    private var activeNetworkHandle: Long? = null

    fun register(context: Context) {
        if (registered) return
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val handle = network.networkHandle
                    val wasUnavailable = !isNetworkAvailable
                    val isNetworkSwitched = activeNetworkHandle != null && activeNetworkHandle != handle
                    isNetworkAvailable = true
                    activeNetworkHandle = handle

                    if (!hasReceivedInitialState) {
                        hasReceivedInitialState = true
                        return
                    }
                    if (wasUnavailable || isNetworkSwitched) {
                        scheduleRecoveryNotify()
                    }
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) {
                    val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    val isValidated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (!hasInternet || !isValidated) return

                    val handle = network.networkHandle
                    val wasUnavailable = !isNetworkAvailable
                    val isNetworkSwitched = activeNetworkHandle != null && activeNetworkHandle != handle
                    isNetworkAvailable = true
                    activeNetworkHandle = handle

                    if (!hasReceivedInitialState) {
                        hasReceivedInitialState = true
                        return
                    }
                    if (wasUnavailable || isNetworkSwitched) {
                        scheduleRecoveryNotify()
                    }
                }

                override fun onLost(network: Network) {
                    if (activeNetworkHandle == network.networkHandle) {
                        isNetworkAvailable = false
                    }
                }

                override fun onUnavailable() {
                    isNetworkAvailable = false
                }
            }

        try {
            hasReceivedInitialState = false
            isNetworkAvailable = false
            activeNetworkHandle = null
            cm.registerDefaultNetworkCallback(callback)
            connectivityManager = cm
            networkCallback = callback
            registered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register playback network monitor", e)
        }
    }

    fun unregister() {
        debounceJob?.cancel()
        debounceJob = null
        val cm = connectivityManager
        val callback = networkCallback
        connectivityManager = null
        networkCallback = null
        registered = false
        hasReceivedInitialState = false
        isNetworkAvailable = false
        activeNetworkHandle = null
        if (cm != null && callback != null) {
            try {
                cm.unregisterNetworkCallback(callback)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to unregister playback network monitor", e)
            }
        }
    }

    private fun scheduleRecoveryNotify() {
        debounceJob?.cancel()
        debounceJob =
            scope.launch(Dispatchers.Main.immediate) {
                delay(RECOVERY_DEBOUNCE_MS)
                onNetworkRecovered()
            }
    }

    companion object {
        private const val TAG = "PlaybackNetworkMonitor"
        private const val RECOVERY_DEBOUNCE_MS = 500L
    }
}
