package org.melodist.mobile.mcp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.melodist.connect.mcp.McpHttpServer
import org.melodist.connect.mcp.McpJsonRpcDispatcher
import org.melodist.data.AppSettingsManager
import org.melodist.playback.PlaybackManager

object McpServerManager {
    private const val TAG = "McpServerManager"
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val serverMutex = Mutex()

    @Volatile
    private var server: McpHttpServer? = null
    private var configuredPort: Int = -1
    private var appContext: Context? = null

    private val _isServerRunning = MutableStateFlow(false)
    val isServerRunning: StateFlow<Boolean> = _isServerRunning.asStateFlow()

    private val _serverUrl = MutableStateFlow("")
    val serverUrl: StateFlow<String> = _serverUrl.asStateFlow()

    private val _actualPort = MutableStateFlow(8090)
    val actualPort: StateFlow<Int> = _actualPort.asStateFlow()

    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app

        setupNetworkListener(app)

        scope.launch {
            AppSettingsManager.settings
                .map { it.enableMcpServer to it.mcpServerPort }
                .distinctUntilChanged()
                .collect { (enabled, port) ->
                    syncServerState(enabled, port)
                }
        }

        scope.launch {
            AppSettingsManager.settings
                .map { it.mcpAuthToken }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    server?.invalidateSessions()
                }
        }
    }

    private fun setupNetworkListener(context: Context) {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return

        val request =
            NetworkRequest
                .Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()

        cm.registerNetworkCallback(
            request,
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    updateServerUrl()
                }

                override fun onLost(network: Network) {
                    updateServerUrl()
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) {
                    updateServerUrl()
                }
            },
        )
    }

    private fun updateServerUrl() {
        val s = server ?: return
        if (s.isRunning()) {
            _serverUrl.value = s.serverUrl
        }
    }

    private suspend fun syncServerState(
        enabled: Boolean,
        port: Int,
    ) {
        serverMutex.withLock {
            if (!enabled) {
                stopServerInternal()
                return
            }
            if (server?.isRunning() == true && configuredPort == port) {
                return
            }
            stopServerInternal()
            startServerInternal(port)
        }
    }

    private fun startServerInternal(targetPort: Int) {
        val playbackHandler = McpPlaybackHandlerImpl()
        val dispatcher =
            McpJsonRpcDispatcher(
                playbackHandler = playbackHandler,
                isDeleteAllowedProvider = { AppSettingsManager.settings.value.mcpAllowDelete },
                getCurrentPlayingMid = { PlaybackManager.currentSong.value?.songMid },
            )

        val s =
            McpHttpServer(
                dispatcher = dispatcher,
                authTokenProvider = { AppSettingsManager.settings.value.mcpAuthToken },
                preferredPort = targetPort,
            )

        val boundPort = s.start()
        if (boundPort > 0) {
            server = s
            configuredPort = targetPort
            _actualPort.value = boundPort
            _isServerRunning.value = true
            _serverUrl.value = s.serverUrl
            Log.i(TAG, "McpHttpServer is active at ${s.serverUrl}")
        } else {
            configuredPort = -1
            _isServerRunning.value = false
            _serverUrl.value = ""
        }
    }

    private fun stopServerInternal() {
        server?.stop()
        server = null
        configuredPort = -1
        _isServerRunning.value = false
        _serverUrl.value = ""
    }
}
