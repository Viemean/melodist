package org.melodist.connect.storage

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.melodist.connect.model.ConnectDevice
import org.melodist.connect.model.DeviceType
import java.util.UUID

class ConnectStorageManager(
    private val context: Context,
    private val defaultDeviceType: DeviceType,
) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val json = org.melodist.model.MelodistJson.withDefaults

    private val _pairedDevicesFlow = MutableStateFlow<List<ConnectDevice>>(loadPairedDevices())
    val pairedDevicesFlow: StateFlow<List<ConnectDevice>> = _pairedDevicesFlow.asStateFlow()

    private val _localMuteFlow = MutableStateFlow(prefs.getBoolean(KEY_LOCAL_MUTE, false))
    val localMuteFlow: StateFlow<Boolean> = _localMuteFlow.asStateFlow()

    private val _tvOfflineProxyFlow = MutableStateFlow(prefs.getBoolean(KEY_TV_OFFLINE_PROXY, false))
    val tvOfflineProxyFlow: StateFlow<Boolean> = _tvOfflineProxyFlow.asStateFlow()

    private val _remoteControlModeFlow = MutableStateFlow(loadRemoteControlMode())
    val remoteControlModeFlow: StateFlow<org.melodist.connect.model.RemoteControlMode> = _remoteControlModeFlow.asStateFlow()

    var customTvIp: String?
        get() = prefs.getString(KEY_CUSTOM_TV_IP, null)
        set(value) {
            if (value.isNullOrBlank()) {
                prefs.edit().remove(KEY_CUSTOM_TV_IP).apply()
            } else {
                prefs.edit().putString(KEY_CUSTOM_TV_IP, value).apply()
            }
        }

    /**
     * 获取或首次生成本机 Connect 设备描述信息（含持久化设备 ID、名称与令牌）。
     *
     * @param fallbackHost 当本机地址未设置时使用的兜底主机地址
     * @return 本机 [ConnectDevice] 描述对象
     */
    fun getOrCreateLocalDevice(fallbackHost: String = ""): ConnectDevice {
        var id = prefs.getString(KEY_LOCAL_DEVICE_ID, null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_LOCAL_DEVICE_ID, id).apply()
        }

        var name = prefs.getString(KEY_LOCAL_DEVICE_NAME, null)
        if (name.isNullOrBlank()) {
            name =
                if (defaultDeviceType == DeviceType.TV) {
                    "Melodist TV (${Build.MODEL})"
                } else {
                    "Melodist Mobile (${Build.MODEL})"
                }
            prefs.edit().putString(KEY_LOCAL_DEVICE_NAME, name).apply()
        }

        var token = prefs.getString(KEY_LOCAL_DEVICE_TOKEN, null)
        if (token.isNullOrBlank()) {
            token = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_LOCAL_DEVICE_TOKEN, token).apply()
        }

        return ConnectDevice(
            id = id,
            name = name,
            type = defaultDeviceType,
            host = fallbackHost,
            token = token,
        )
    }

    /**
     * 检查指定设备 ID 是否已存在于已配对信任列表中。
     *
     * @param deviceId 目标设备 ID
     * @return 已配对返回 `true`，否则返回 `false`
     */
    fun isDevicePaired(deviceId: String): Boolean = _pairedDevicesFlow.value.any { it.id == deviceId }

    /**
     * 检查指定鉴权令牌是否属于任一已配对设备。
     *
     * @param token 设备鉴权令牌
     * @return 令牌有效且受信任返回 `true`
     */
    fun isTokenTrusted(token: String): Boolean {
        if (token.isBlank()) return false
        return _pairedDevicesFlow.value.any { it.token == token }
    }

    /**
     * 校验设备 ID 与其鉴权令牌是否成对匹配。
     *
     * @param deviceId 目标设备 ID
     * @param token 待校验令牌
     * @return 匹配且有效返回 `true`
     */
    fun isDeviceTokenValid(
        deviceId: String,
        token: String,
    ): Boolean {
        if (token.isBlank()) return false
        return _pairedDevicesFlow.value.any { it.id == deviceId && it.token == token }
    }

    /**
     * 保存或更新已配对设备信息并持久化，按设备 ID 或同地址端口去重。
     *
     * @param device 已配对的 [ConnectDevice]
     */
    fun savePairedDevice(device: ConnectDevice) {
        val current = _pairedDevicesFlow.value.toMutableList()
        current.removeAll { isSameEndpoint(it, device) }
        current.add(device)
        persistDevices(current)
    }

    private fun isSameEndpoint(
        a: ConnectDevice,
        b: ConnectDevice,
    ): Boolean {
        if (a.id == b.id) return true
        if (a.host.isNotBlank() && b.host.isNotBlank() && a.host == b.host && a.port == b.port) return true
        return false
    }

    /**
     * 从已配对设备列表中移除指定设备并持久化。
     *
     * @param deviceId 待移除设备 ID
     */
    fun removePairedDevice(deviceId: String) {
        val current = _pairedDevicesFlow.value.toMutableList()
        current.removeAll { it.id == deviceId }
        persistDevices(current)
    }

    /**
     * 清空所有已配对设备记录。
     */
    fun clearAllPairedDevices() {
        persistDevices(emptyList())
    }

    /**
     * 持久化并广播本地静音状态开关。
     *
     * @param enabled 是否开启本地静音
     */
    fun setLocalMute(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LOCAL_MUTE, enabled).apply()
        _localMuteFlow.value = enabled
    }

    /**
     * 持久化并更新 TV 离线代理开关状态。
     *
     * @param enabled 是否开启 TV 离线代理
     */
    fun setTvOfflineProxy(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TV_OFFLINE_PROXY, enabled).apply()
        _tvOfflineProxyFlow.value = enabled
    }

    fun isReceiverModeEnabled(): Boolean = prefs.getBoolean(KEY_RECEIVER_MODE, false)

    fun setReceiverModeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_RECEIVER_MODE, enabled).apply()
    }

    /**
     * 持久化并更新当前远程控制模式。
     *
     * @param mode 目标控制模式
     */
    fun setRemoteControlMode(mode: org.melodist.connect.model.RemoteControlMode) {
        prefs.edit().putString(KEY_REMOTE_CONTROL_MODE, mode.name).apply()
        _remoteControlModeFlow.value = mode
    }

    private fun loadRemoteControlMode(): org.melodist.connect.model.RemoteControlMode {
        val raw = prefs.getString(KEY_REMOTE_CONTROL_MODE, null) ?: return org.melodist.connect.model.RemoteControlMode.BROWSE
        return try {
            org.melodist.connect.model.RemoteControlMode
                .valueOf(raw)
        } catch (_: Exception) {
            org.melodist.connect.model.RemoteControlMode.BROWSE
        }
    }

    private fun loadPairedDevices(): List<ConnectDevice> {
        val raw = prefs.getString(KEY_PAIRED_DEVICES, null) ?: return emptyList()
        val loaded =
            try {
                json.decodeFromString<List<ConnectDevice>>(raw)
            } catch (e: Exception) {
                Log.w("ConnectStorage", "Failed to decode paired devices JSON", e)
                emptyList()
            }
        if (loaded.isEmpty()) return emptyList()
        val deduplicated = mutableListOf<ConnectDevice>()
        for (dev in loaded) {
            deduplicated.removeAll { isSameEndpoint(it, dev) }
            deduplicated.add(dev)
        }
        return deduplicated
    }

    private fun persistDevices(devices: List<ConnectDevice>) {
        val raw = json.encodeToString(devices)
        prefs.edit().putString(KEY_PAIRED_DEVICES, raw).apply()
        _pairedDevicesFlow.value = devices
    }

    /**
     * 读取最近一次成功连接的设备；若无记录则回退至配对列表最后一项。
     *
     * @return 最近连接的 [ConnectDevice]，无可用记录时返回 `null`
     */
    fun getLastConnectedDevice(): ConnectDevice? {
        val raw = prefs.getString(KEY_LAST_CONNECTED_DEVICE, null)
        if (!raw.isNullOrBlank()) {
            try {
                return json.decodeFromString<ConnectDevice>(raw)
            } catch (e: Exception) {
                Log.w("ConnectStorage", "Failed to decode last connected device JSON", e)
            }
        }
        return _pairedDevicesFlow.value.lastOrNull()
    }

    /**
     * 记录最近一次成功连接的设备。
     *
     * @param device 目标 [ConnectDevice]
     */
    fun setLastConnectedDevice(device: ConnectDevice) {
        val raw = json.encodeToString(device)
        prefs.edit().putString(KEY_LAST_CONNECTED_DEVICE, raw).apply()
    }

    companion object {
        private const val PREFS_NAME = "melodist_connect_prefs"
        private const val KEY_LOCAL_DEVICE_ID = "local_device_id"
        private const val KEY_LOCAL_DEVICE_NAME = "local_device_name"
        private const val KEY_LOCAL_DEVICE_TOKEN = "local_device_token"
        private const val KEY_PAIRED_DEVICES = "paired_devices_json"
        private const val KEY_LOCAL_MUTE = "local_mute"
        private const val KEY_TV_OFFLINE_PROXY = "tv_offline_proxy"
        private const val KEY_RECEIVER_MODE = "mobile_receiver_mode"
        private const val KEY_REMOTE_CONTROL_MODE = "remote_control_mode"
        private const val KEY_CUSTOM_TV_IP = "custom_tv_ip"
        private const val KEY_LAST_CONNECTED_DEVICE = "last_connected_device"
    }
}
