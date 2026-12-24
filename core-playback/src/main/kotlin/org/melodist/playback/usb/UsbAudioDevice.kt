package org.melodist.playback.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log

/**
 * Manages the lifecycle of a USB Audio Class device for bit-perfect output.
 *
 * Responsibilities:
 * - Discover connected USB audio devices
 * - Request user permission via [UsbManager.requestPermission]
 * - Open the device and extract endpoint/interface info
 * - Provide the file descriptor and endpoint addresses to [UsbAudioStream]
 *
 * This class does NOT perform audio I/O — that's handled by the native layer
 * via [UsbAudioStream].
 *
 * @author DecentPlayer project
 */
class UsbAudioDevice private constructor(
    private val context: Context,
) {
    private val deviceLock = Any()
    private var usbManager: UsbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager

    @Volatile
    private var connection: UsbDeviceConnection? = null

    @Volatile
    private var currentDevice: UsbDevice? = null
    private var claimedInterface: UsbInterface? = null
    private var activeControlInterface: UsbInterface? = null
    private var activeStreamingInterface: UsbInterface? = null
    private var activePermissionReceiver: BroadcastReceiver? = null
    private var altEndpointInfoMap: Map<Int, Triple<Int, Int, Int>> = emptyMap()

    val isOpened: Boolean get() = connection != null
    val activeDevice: UsbDevice? get() = currentDevice

    companion object {
        private const val TAG = "UsbAudioDevice"
        private const val ACTION_USB_PERMISSION_SUFFIX = ".USB_AUDIO_PERMISSION"

        init {
            try {
                System.loadLibrary("melodist_usb_audio")
            } catch (e: UnsatisfiedLinkError) {
                Log.w("UsbAudioDevice", "Failed to load melodist_usb_audio", e)
            }
        }

        @Volatile
        private var instance: UsbAudioDevice? = null

        /**
         * Get the singleton instance. All callers share the same connection
         * share the same connection and fd, preventing ENODEV from competing opens.
         */
        fun getInstance(context: Context): UsbAudioDevice =
            instance ?: synchronized(this) {
                instance ?: UsbAudioDevice(context.applicationContext).also { instance = it }
            }
    }

    /**
     * Find the first connected USB audio output device.
     *
     * Scans all USB devices for one with an AudioStreaming interface
     * (class=1, subclass=2) that has an isochronous OUT endpoint.
     *
     * @return The USB device, or null if none found.
     */
    fun findUsbAudioDevice(): UsbDevice? {
        for (device in usbManager.deviceList.values) {
            var hasIsoOut = false
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                    iface.interfaceSubclass == 2
                ) {
                    for (e in 0 until iface.endpointCount) {
                        val ep = iface.getEndpoint(e)
                        if (ep.type == UsbConstants.USB_ENDPOINT_XFER_ISOC &&
                            ep.direction == UsbConstants.USB_DIR_OUT
                        ) {
                            hasIsoOut = true
                            break
                        }
                    }
                }
                if (hasIsoOut) break
            }
            if (hasIsoOut) {
                Log.i(
                    TAG,
                    "Found USB audio device: ${device.productName} " +
                        "(vendor=0x${device.vendorId.toString(16)}, " +
                        "product=0x${device.productId.toString(16)})",
                )
                return device
            }
        }
        Log.d(TAG, "No USB audio device found")
        return null
    }

    /**
     * Check if we already have permission to access the device.
     */
    fun hasPermission(device: UsbDevice): Boolean = usbManager.hasPermission(device)

    /**
     * Request permission from the user to access the USB device.
     *
     * @param device   The USB device to request access for.
     * @param callback Called with true if permission granted, false otherwise.
     */
    fun requestPermission(
        device: UsbDevice,
        callback: (Boolean) -> Unit,
    ) {
        if (usbManager.hasPermission(device)) {
            Log.i(TAG, "Permission already granted for ${device.productName}")
            callback(true)
            return
        }

        val intent = Intent(context.packageName + ACTION_USB_PERMISSION_SUFFIX)
        intent.setPackage(context.packageName)
        val permissionIntent =
            PendingIntent.getBroadcast(
                context,
                0,
                intent,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    ctx: Context,
                    intent: Intent,
                ) {
                    if (intent.action == context.packageName + ACTION_USB_PERMISSION_SUFFIX) {
                        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        Log.i(TAG, "USB permission result: granted=$granted for ${device.productName}")
                        unregisterPermissionReceiver(this)
                        callback(granted)
                    }
                }
            }

        synchronized(deviceLock) {
            activePermissionReceiver?.let { previous ->
                try {
                    context.unregisterReceiver(previous)
                } catch (_: IllegalArgumentException) {
                }
            }
            activePermissionReceiver = receiver
        }

        val filter = IntentFilter(context.packageName + ACTION_USB_PERMISSION_SUFFIX)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }

        usbManager.requestPermission(device, permissionIntent)
        Log.i(TAG, "Permission requested for ${device.productName}")
    }

    private fun unregisterPermissionReceiver(target: BroadcastReceiver? = null) {
        val toUnregister =
            synchronized(deviceLock) {
                val current = activePermissionReceiver
                if (target == null || current === target) {
                    activePermissionReceiver = null
                    current
                } else {
                    target
                }
            }
        if (toUnregister != null) {
            try {
                context.unregisterReceiver(toUnregister)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    /** Cached device info from the last successful openDevice() call. */
    private var cachedDeviceInfo: UsbAudioDeviceInfo? = null

    /**
     * Open the USB device and extract all information needed for audio I/O.
     *
     * Finds the AudioStreaming interface, locates the isochronous OUT and
     * feedback IN endpoints, and returns everything the native layer needs.
     *
     * @param device The USB audio device to open.
     * @return Device info with fd and endpoint addresses, or null on failure.
     */
    fun openDevice(device: UsbDevice): UsbAudioDeviceInfo? =
        synchronized(deviceLock) {
            val cached = cachedDeviceInfo
            val curr = currentDevice
            if (cached != null && connection != null && curr != null && curr.deviceId == device.deviceId) {
                Log.i(TAG, "Device ${device.productName} already open, reusing fd=${cached.fd}")
                return@synchronized cached
            }
            Log.i(TAG, "Opening USB device: ${device.productName} (previous: ${curr?.productName})")
            closeDevice()
            val conn = usbManager.openDevice(device)
            if (conn == null) {
                Log.e(TAG, "Failed to open device ${device.productName}")
                return@synchronized null
            }

            var ownershipTransferred = false
            try {
                // Find the playback AudioStreaming interface (must have an ISO OUT endpoint)
                var streamingInterface: UsbInterface? = null
                var endpointOut = -1
                var endpointFeedback = -1
                var maxPacketSize = 0
                var altSettingCount = 0
                val endpointMap = mutableMapOf<Int, Triple<Int, Int, Int>>()

                for (i in 0 until device.interfaceCount) {
                    val iface = device.getInterface(i)
                    if (iface.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                        iface.interfaceSubclass == 2 &&
                        iface.endpointCount > 0
                    ) {
                        var candidateOut = -1
                        var candidateFb = -1
                        var candidateMaxPkt = 0
                        for (e in 0 until iface.endpointCount) {
                            val ep = iface.getEndpoint(e)
                            when {
                                ep.type == UsbConstants.USB_ENDPOINT_XFER_ISOC &&
                                    ep.direction == UsbConstants.USB_DIR_OUT -> {
                                    candidateOut = ep.address
                                    candidateMaxPkt = ep.maxPacketSize
                                }

                                ep.type == UsbConstants.USB_ENDPOINT_XFER_ISOC &&
                                    ep.direction == UsbConstants.USB_DIR_IN -> {
                                    candidateFb = ep.address
                                }
                            }
                        }
                        if (candidateOut >= 0) {
                            if (streamingInterface == null) {
                                streamingInterface = iface
                                endpointOut = candidateOut
                                endpointFeedback = candidateFb
                                maxPacketSize = candidateMaxPkt
                                Log.i(
                                    TAG,
                                    "Found ISO OUT endpoint: iface=${iface.id}, alt=${iface.alternateSetting}, " +
                                        "address=0x${endpointOut.toString(16)}, maxPacket=$maxPacketSize",
                                )
                                if (endpointFeedback >= 0) {
                                    Log.i(
                                        TAG,
                                        "Found ISO IN (feedback) endpoint: address=0x${endpointFeedback.toString(16)}",
                                    )
                                }
                            }
                            if (iface.id == streamingInterface.id) {
                                endpointMap[iface.alternateSetting] = Triple(candidateOut, candidateFb, candidateMaxPkt)
                            }
                        }
                    }
                }

                if (streamingInterface == null || endpointOut < 0) {
                    Log.e(TAG, "No suitable AudioStreaming interface/endpoint found")
                    return@synchronized null
                }

                val targetStreamingId = streamingInterface.id
                for (i in 0 until device.interfaceCount) {
                    val iface = device.getInterface(i)
                    if (iface.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                        iface.interfaceSubclass == 2 &&
                        iface.id == targetStreamingId
                    ) {
                        altSettingCount++
                    }
                }
                altEndpointInfoMap = endpointMap

                // Claim the AudioControl interface (0) with force=true to disconnect kernel driver
                val controlInterface =
                    (0 until device.interfaceCount)
                        .map { device.getInterface(it) }
                        .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_AUDIO && it.interfaceSubclass == 1 }

                if (controlInterface != null) {
                    val claimed = conn.claimInterface(controlInterface, true)
                    Log.i(TAG, "Claimed AudioControl interface ${controlInterface.id} force=true: $claimed")
                }

                // Claim the AudioStreaming interface with force=true to disconnect kernel driver (snd-usb-audio)
                // NOTE: We claim the zero-bandwidth alt setting (alt=0). The actual streaming alt setting
                // will be activated later via setInterface() which allocates USB bandwidth.
                val claimed = conn.claimInterface(streamingInterface, true)
                Log.i(
                    TAG,
                    "Claimed AudioStreaming interface ${streamingInterface.id} force=true: $claimed " +
                        "(alt=${streamingInterface.alternateSetting}, endpoints=${streamingInterface.endpointCount})",
                )
                if (!claimed) {
                    Log.e(TAG, "Failed to claim streaming interface — kernel driver may still be active")
                    return@synchronized null
                }
                claimedInterface = streamingInterface
                activeControlInterface = controlInterface
                activeStreamingInterface = streamingInterface

                // Force alt=0 on the playback streaming interface to stop any streaming left by kernel driver
                val zeroAlt =
                    (0 until device.interfaceCount)
                        .map { device.getInterface(it) }
                        .firstOrNull {
                            it.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                                it.interfaceSubclass == 2 &&
                                it.id == targetStreamingId &&
                                it.alternateSetting == 0
                        }
                if (zeroAlt != null) {
                    conn.setInterface(zeroAlt)
                    Log.i(TAG, "Reset streaming to alt=0 (zero-bandwidth)")
                }
                Thread.sleep(100)

                // Log all available alt settings for debugging
                for (i in 0 until device.interfaceCount) {
                    val iface = device.getInterface(i)
                    if (iface.interfaceClass == UsbConstants.USB_CLASS_AUDIO && iface.interfaceSubclass == 2) {
                        Log.d(
                            TAG,
                            "  AudioStreaming alt=${iface.alternateSetting}: " +
                                "id=${iface.id}, endpoints=${iface.endpointCount}",
                        )
                    }
                }

                val fd = conn.fileDescriptor
                val interfaceId = streamingInterface.id

                Log.i(
                    TAG,
                    "Device opened: ${device.productName}, fd=$fd, " +
                        "iface=$interfaceId, epOut=0x${endpointOut.toString(16)}, " +
                        "epFb=0x${endpointFeedback.toString(16)}, " +
                        "maxPacket=$maxPacketSize, altSettings=$altSettingCount",
                )

                connection = conn
                currentDevice = device
                ownershipTransferred = true

                // Auto-detect Clock Source ID and best alt setting from USB descriptors
                val clockSourceId = parseClockSourceId(conn)
                val (bestAlt, bestBits) = parseBestAltSetting(conn, interfaceId)
                Log.i(
                    TAG,
                    "Auto-detected: clockSourceId=0x${clockSourceId.toString(16)}, " +
                        "bestAlt=$bestAlt, bestBits=$bestBits",
                )

                val info =
                    UsbAudioDeviceInfo(
                        connection = conn,
                        fd = fd,
                        deviceName = device.productName ?: "USB Audio Device",
                        controlInterfaceId = controlInterface?.id ?: 1,
                        interfaceId = interfaceId,
                        endpointOutAddress = endpointOut,
                        endpointFeedbackAddress = endpointFeedback,
                        maxPacketSize = maxPacketSize,
                        altSettingCount = altSettingCount,
                        clockSourceId = clockSourceId,
                        bestAltSetting = bestAlt,
                        bestBitDepth = bestBits,
                    )
                cachedDeviceInfo = info
                info
            } catch (e: Exception) {
                Log.e(TAG, "Failed while configuring USB device ${device.productName}", e)
                if (ownershipTransferred) {
                    closeDevice()
                }
                null
            } finally {
                if (!ownershipTransferred) {
                    try {
                        conn.close()
                    } catch (_: Exception) {
                    }
                    claimedInterface = null
                    activeControlInterface = null
                    activeStreamingInterface = null
                }
            }
        }

    /**
     * Perform a USB device reset via native ioctl, then close and reopen.
     * This clears any stale clock/endpoint state left by the kernel driver.
     * After reset, the DAC reinitializes and will accept our SET_CUR.
     */
    fun resetAndReopen() =
        synchronized(deviceLock) {
            val conn = connection ?: return@synchronized
            val fd = conn.fileDescriptor

            Log.i(TAG, "Performing REAL USBDEVFS_RESET on fd=$fd...")

            // Real USB port reset via native ioctl — resets DAC clock state
            val ret = UsbAudioStream.nativeUsbReset(fd)
            Log.i(TAG, "USBDEVFS_RESET result: $ret")

            // Reset releases all interface claims. The fd remains valid.
            // Clear cache so openDevice re-claims, but KEEP the connection
            // so the same fd is reused (native claims are on this fd).
            cachedDeviceInfo = null
            claimedInterface = null
            // DO NOT close connection — the fd from reset+native claim must be reused
            // The next openDevice() will see connection != null and skip re-opening
        }

    /**
     * Parse raw USB descriptors to find the UAC2 Clock Source entity ID.
     * This is the entity that controls the DAC's sample rate.
     *
     * Scans the AudioControl interface descriptors for a CLOCK_SOURCE
     * descriptor (bDescriptorSubtype = 0x0A) and returns its bClockID.
     *
     * @return Clock Source entity ID, or -1 if not found.
     */
    private fun parseClockSourceId(conn: UsbDeviceConnection): Int {
        val raw = conn.rawDescriptors ?: return -1

        var i = 0
        var inAudioControl = false

        while (i + 1 < raw.size) {
            val bLength = raw[i].toInt() and 0xFF
            if (bLength < 2) break
            if (i + bLength > raw.size) break

            val bDescriptorType = raw[i + 1].toInt() and 0xFF

            // Interface descriptor (0x04)
            if (bDescriptorType == 0x04 && bLength >= 9) {
                val bInterfaceClass = raw[i + 5].toInt() and 0xFF
                val bInterfaceSubClass = raw[i + 6].toInt() and 0xFF
                // AudioControl = class 1, subclass 1
                inAudioControl = (bInterfaceClass == 1 && bInterfaceSubClass == 1)
            }

            // CS_INTERFACE descriptor (0x24) inside AudioControl
            if (inAudioControl && bDescriptorType == 0x24 && bLength >= 3) {
                val bDescriptorSubtype = raw[i + 2].toInt() and 0xFF
                // CLOCK_SOURCE = 0x0A
                if (bDescriptorSubtype == 0x0A && bLength >= 5) {
                    val bClockID = raw[i + 3].toInt() and 0xFF
                    Log.i(TAG, "parseClockSourceId: found CLOCK_SOURCE bClockID=0x${bClockID.toString(16)}")
                    return bClockID
                }
            }

            i += bLength
        }

        Log.w(TAG, "parseClockSourceId: no CLOCK_SOURCE descriptor found")
        return -1
    }

    /** Parsed alt setting: (altNumber, bitResolution) */
    private var parsedAltSettings: List<Pair<Int, Int>> = emptyList()

    /**
     * Parse raw USB descriptors to find the best (highest bit depth) alt setting
     * for the AudioStreaming interface.
     *
     * Scans AS Format Type I descriptors (CS_INTERFACE 0x02) for bBitResolution
     * and returns the alt setting with the highest value.
     *
     * @return Pair(altSetting, bitDepth), or Pair(1, 16) as default.
     */
    private fun parseBestAltSetting(
        conn: UsbDeviceConnection,
        targetInterfaceId: Int = -1,
    ): Pair<Int, Int> {
        val raw = conn.rawDescriptors ?: return Pair(1, 16)
        val altSettings = mutableListOf<Pair<Int, Int>>()

        var i = 0
        var currentAlt = 0
        var inAudioStreaming = false
        var bestAlt = 1
        var bestBits = 16

        while (i + 1 < raw.size) {
            val bLength = raw[i].toInt() and 0xFF
            if (bLength < 2) break
            if (i + bLength > raw.size) break

            val bDescriptorType = raw[i + 1].toInt() and 0xFF

            // Interface descriptor (0x04)
            if (bDescriptorType == 0x04 && bLength >= 9) {
                val bInterfaceNumber = raw[i + 2].toInt() and 0xFF
                val bInterfaceClass = raw[i + 5].toInt() and 0xFF
                val bInterfaceSubClass = raw[i + 6].toInt() and 0xFF
                val bAlternateSetting = raw[i + 3].toInt() and 0xFF
                val matchesTarget = targetInterfaceId < 0 || bInterfaceNumber == targetInterfaceId
                inAudioStreaming = (bInterfaceClass == 1 && bInterfaceSubClass == 2 && matchesTarget)
                if (inAudioStreaming) currentAlt = bAlternateSetting
            }

            // CS_INTERFACE (0x24) in AudioStreaming — Format Type I (subtype 0x02)
            if (inAudioStreaming && bDescriptorType == 0x24 && bLength >= 6) {
                val bDescriptorSubtype = raw[i + 2].toInt() and 0xFF
                if (bDescriptorSubtype == 0x02) {
                    val bitResolution =
                        if (bLength >= 8 && raw[i + 6].toInt() and 0xFF in 8..32) {
                            raw[i + 6].toInt() and 0xFF
                        } else {
                            val b5 = raw[i + 5].toInt() and 0xFF
                            if (b5 in 8..32) b5 else ((raw[i + 4].toInt() and 0xFF) * 8).coerceIn(16, 32)
                        }
                    Log.i(TAG, "parseBestAltSetting: alt=$currentAlt bitResolution=$bitResolution (rawLen=$bLength)")

                    if (currentAlt > 0) {
                        altSettings.add(Pair(currentAlt, bitResolution))
                    }
                    if (bitResolution > bestBits && currentAlt > 0) {
                        bestBits = bitResolution
                        bestAlt = currentAlt
                    }
                }
            }

            i += bLength
        }

        parsedAltSettings = altSettings
        Log.i(TAG, "parseBestAltSetting: best alt=$bestAlt bits=$bestBits, all=$altSettings")
        return Pair(bestAlt, bestBits)
    }

    /**
     * Find the alt setting that matches the given source bit depth exactly.
     * If no exact match, returns the next higher bit depth.
     * Fallback: returns the best (highest) alt setting.
     *
     * @return Pair(altSetting, bitDepth)
     */
    fun findAltSettingForBitDepth(targetBitDepth: Int): Pair<Int, Int> {
        if (parsedAltSettings.isEmpty()) {
            val info = cachedDeviceInfo ?: return Pair(1, 16)
            return Pair(info.bestAltSetting, info.bestBitDepth)
        }

        // Exact match
        val exact = parsedAltSettings.firstOrNull { it.second == targetBitDepth }
        if (exact != null) {
            Log.i(TAG, "findAltSettingForBitDepth($targetBitDepth): exact match alt=${exact.first}")
            return exact
        }

        // Next higher
        val higher =
            parsedAltSettings
                .filter { it.second > targetBitDepth }
                .minByOrNull { it.second }
        if (higher != null) {
            Log.i(TAG, "findAltSettingForBitDepth($targetBitDepth): next higher alt=${higher.first} bits=${higher.second}")
            return higher
        }

        // Fallback to best
        val best = parsedAltSettings.maxByOrNull { it.second } ?: Pair(1, 16)
        Log.i(TAG, "findAltSettingForBitDepth($targetBitDepth): fallback to best alt=${best.first} bits=${best.second}")
        return best
    }

    /**
     * Returns (endpointOut, endpointFeedback, maxPacketSize) for the given alternate setting
     * of the active playback streaming interface, if discovered during [openDevice].
     */
    fun getEndpointInfoForAltSetting(altSetting: Int): Triple<Int, Int, Int>? =
        synchronized(deviceLock) {
            altEndpointInfoMap[altSetting]
        }

    /**
     * Close the USB device and release all resources.
     */
    fun closeDevice() =
        synchronized(deviceLock) {
            unregisterPermissionReceiver()
            cachedDeviceInfo = null
            altEndpointInfoMap = emptyMap()
            val conn = connection
            val fd = conn?.fileDescriptor ?: -1
            val cIfno = activeControlInterface?.id ?: -1
            val sIfno = activeStreamingInterface?.id ?: -1

            if (fd >= 0) {
                try {
                    nativeReleaseAndResetDevice(fd, cIfno, sIfno)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed nativeReleaseAndResetDevice", e)
                }
            }

            activeControlInterface?.let { iface ->
                try {
                    conn?.releaseInterface(iface)
                } catch (_: Exception) {
                }
            }
            activeStreamingInterface?.let { iface ->
                try {
                    conn?.releaseInterface(iface)
                } catch (_: Exception) {
                }
            }
            activeControlInterface = null
            activeStreamingInterface = null
            claimedInterface = null

            try {
                conn?.close()
            } catch (_: Exception) {
            }
            connection = null
            currentDevice = null
            parsedAltSettings = emptyList()
            Log.i(TAG, "USB device closed and reset for system takeover")
        }

    private external fun nativeReleaseAndResetDevice(
        fd: Int,
        controlIfno: Int,
        streamingIfno: Int,
    )

    var onDeviceDetachedListener: (() -> Unit)? = null

    /**
     * Handle USB device detachment event.
     */
    fun onDeviceDetached(device: UsbDevice) {
        val shouldDetach =
            synchronized(deviceLock) {
                val curr = currentDevice
                curr != null && (curr.deviceId == device.deviceId || curr.deviceName == device.deviceName)
            }
        if (shouldDetach) {
            Log.i(TAG, "Current USB audio device detached: ${device.productName}, stopping stream before closing")
            onDeviceDetachedListener?.invoke()
            closeDevice()
        }
    }

    /**
     * Set the sample rate on a UAC2 Clock Source entity via SET_CUR control transfer.
     *
     * Tries multiple common clock source entity IDs since we can't easily read
     * the AudioControl descriptors from userspace on Android.
     *
     * UAC2 SET_CUR format:
     *   bmRequestType = 0x21 (Host-to-Device, Class, Interface)
     *   bRequest = 0x01 (SET_CUR)
     *   wValue = (CS_SAM_FREQ_CONTROL << 8) | 0 = 0x0100
     *   wIndex = (clockSourceEntityId << 8) | audioControlInterfaceNumber
     *   data = 4-byte LE sample rate
     */
    fun setSampleRate(sampleRateHz: Int): Boolean {
        val conn = connection ?: return false

        val data = ByteArray(4)
        data[0] = (sampleRateHz and 0xFF).toByte()
        data[1] = ((sampleRateHz shr 8) and 0xFF).toByte()
        data[2] = ((sampleRateHz shr 16) and 0xFF).toByte()
        data[3] = ((sampleRateHz shr 24) and 0xFF).toByte()

        // Use auto-detected clock source ID from USB descriptors.
        // If not available, fall back to brute-force trying common IDs.
        val detectedId = cachedDeviceInfo?.clockSourceId ?: -1
        val candidateCsIds =
            if (detectedId > 0) {
                intArrayOf(
                    detectedId,
                    0x01,
                    0x05,
                    0x09,
                    0x0A,
                    0x0B,
                    0x0C,
                    0x0D,
                    0x28,
                    0x29,
                    0x2A,
                    0x06,
                    0x07,
                    0x08,
                    0x10,
                    0x11,
                    0x12,
                    0x20,
                    0x21,
                    0x22,
                ).distinct().toIntArray()
            } else {
                intArrayOf(
                    0x01,
                    0x05,
                    0x09,
                    0x0A,
                    0x0B,
                    0x0C,
                    0x0D,
                    0x28,
                    0x29,
                    0x2A,
                    0x06,
                    0x07,
                    0x08,
                    0x10,
                    0x11,
                    0x12,
                    0x20,
                    0x21,
                    0x22,
                )
            }

        val ctrlIfaceId = cachedDeviceInfo?.controlInterfaceId ?: 1
        val ifaceIds = intArrayOf(ctrlIfaceId, 1, 0).distinct().toIntArray()

        for (ifaceId in ifaceIds) {
            for (csId in candidateCsIds) {
                val wIndex = (csId shl 8) or (ifaceId and 0xFF)
                val ret =
                    conn.controlTransfer(
                        0x21, // bmRequestType: Host-to-Device, Class, Interface
                        0x01, // bRequest: SET_CUR
                        0x0100, // wValue: CS_SAM_FREQ_CONTROL
                        wIndex,
                        data,
                        data.size,
                        1000, // timeout ms
                    )
                if (ret >= 0) {
                    Log.i(
                        TAG,
                        "setSampleRate($sampleRateHz Hz): SUCCESS with clockSourceId=0x${csId.toString(
                            16,
                        )} iface=$ifaceId (wIndex=0x${wIndex.toString(16)}, ret=$ret)",
                    )
                    return true
                }
            }
        }

        // Fallback for UAC1: Set sample rate on the Isochronous OUT endpoint
        val epOut = cachedDeviceInfo?.endpointOutAddress ?: -1
        if (epOut > 0) {
            val uac1Data = ByteArray(3)
            uac1Data[0] = (sampleRateHz and 0xFF).toByte()
            uac1Data[1] = ((sampleRateHz shr 8) and 0xFF).toByte()
            uac1Data[2] = ((sampleRateHz shr 16) and 0xFF).toByte()

            val ret =
                conn.controlTransfer(
                    0x22, // bmRequestType: Host-to-Device, Class, Endpoint
                    0x01, // bRequest: SET_CUR
                    0x0100, // wValue: SAMPLING_FREQ_CONTROL
                    epOut, // wIndex: Endpoint address
                    uac1Data,
                    uac1Data.size,
                    1000,
                )
            if (ret >= 0) {
                Log.i(TAG, "setSampleRate($sampleRateHz Hz): SUCCESS via UAC1 endpoint control (ep=0x${epOut.toString(16)}, ret=$ret)")
                return true
            }
        }

        Log.w(TAG, "setSampleRate($sampleRateHz Hz): all UAC2 clock source IDs and UAC1 endpoint control failed, DAC may auto-detect")
        return false
    }

    /**
     * Read the current sample rate from the DAC via UAC2 GET_CUR.
     * This verifies whether our SET_CUR actually took effect.
     */
    fun readSampleRate(): Int {
        val conn = connection ?: return -1
        val data = ByteArray(4)

        val detectedId = cachedDeviceInfo?.clockSourceId ?: -1
        val candidateCsIds =
            if (detectedId > 0) {
                intArrayOf(detectedId, 0x01, 0x05, 0x09, 0x0A, 0x0B, 0x0C, 0x28, 0x29).distinct().toIntArray()
            } else {
                intArrayOf(0x01, 0x05, 0x09, 0x0A, 0x0B, 0x0C, 0x28, 0x29)
            }
        val ctrlIfaceId = cachedDeviceInfo?.controlInterfaceId ?: 1
        val ifaceIds = intArrayOf(ctrlIfaceId, 1, 0).distinct().toIntArray()

        for (ifaceId in ifaceIds) {
            for (csId in candidateCsIds) {
                val wIndex = (csId shl 8) or (ifaceId and 0xFF)
                val ret =
                    conn.controlTransfer(
                        0xA1, // bmRequestType: Device-to-Host, Class, Interface
                        0x01, // bRequest: GET_CUR (actually CUR is 0x01 for both)
                        0x0100, // wValue: CS_SAM_FREQ_CONTROL
                        wIndex,
                        data,
                        data.size,
                        1000,
                    )
                if (ret >= 4) {
                    val rate =
                        (data[0].toInt() and 0xFF) or
                            ((data[1].toInt() and 0xFF) shl 8) or
                            ((data[2].toInt() and 0xFF) shl 16) or
                            ((data[3].toInt() and 0xFF) shl 24)
                    Log.i(
                        TAG,
                        "readSampleRate: GET_CUR clockSourceId=0x${csId.toString(16)} iface=$ifaceId " +
                            "returned $rate Hz (raw=${data.joinToString(",") { "0x${(it.toInt() and 0xFF).toString(16)}" }})",
                    )
                    return rate
                }
            }
        }

        // Fallback for UAC1: GET_CUR from Isochronous OUT endpoint
        val epOut = cachedDeviceInfo?.endpointOutAddress ?: -1
        if (epOut > 0) {
            val uac1Data = ByteArray(3)
            val ret =
                conn.controlTransfer(
                    0xA2, // bmRequestType: Device-to-Host, Class, Endpoint
                    0x81, // bRequest: GET_CUR
                    0x0100, // wValue: SAMPLING_FREQ_CONTROL
                    epOut, // wIndex: Endpoint address
                    uac1Data,
                    uac1Data.size,
                    1000,
                )
            if (ret >= 3) {
                val rate =
                    (uac1Data[0].toInt() and 0xFF) or
                        ((uac1Data[1].toInt() and 0xFF) shl 8) or
                        ((uac1Data[2].toInt() and 0xFF) shl 16)
                Log.i(TAG, "readSampleRate: SUCCESS via UAC1 endpoint (ep=0x${epOut.toString(16)}, rate=$rate Hz)")
                return rate
            }
        }

        Log.w(TAG, "readSampleRate: all GET_CUR attempts failed")
        return -1
    }

    /**
     * Read the CLOCK_VALID control from the DAC via UAC2 GET_CUR.
     * This checks whether the Clock Source entity's clock is locked and stable
     * after a sample rate change. Standard practice per UAC2 spec: verify clock after SET_CUR before proceeding.
     *
     * UAC2 spec: Clock Source descriptor, CS = 0x02 (CUR_CLOCK_VALID_CONTROL)
     * Returns: true if clock is valid, false if not or on error.
     */
    fun readClockValid(): Boolean {
        val conn = connection ?: return false
        val data = ByteArray(1)

        val detectedId = cachedDeviceInfo?.clockSourceId ?: -1
        val candidateCsIds =
            if (detectedId > 0) {
                intArrayOf(detectedId, 0x01, 0x05, 0x09, 0x0A, 0x0B, 0x0C, 0x28, 0x29).distinct().toIntArray()
            } else {
                intArrayOf(0x01, 0x05, 0x09, 0x0A, 0x0B, 0x0C, 0x28, 0x29)
            }
        val ctrlIfaceId = cachedDeviceInfo?.controlInterfaceId ?: 1
        val ifaceIds = intArrayOf(ctrlIfaceId, 1, 0).distinct().toIntArray()

        for (ifaceId in ifaceIds) {
            for (csId in candidateCsIds) {
                val wIndex = (csId shl 8) or (ifaceId and 0xFF)
                val ret =
                    conn.controlTransfer(
                        0xA1, // bmRequestType: Device-to-Host, Class, Interface
                        0x01, // bRequest: GET_CUR
                        0x0200, // wValue: CS_CLOCK_VALID_CONTROL
                        wIndex,
                        data,
                        data.size,
                        1000,
                    )
                if (ret >= 1) {
                    val valid = data[0].toInt() != 0
                    Log.i(TAG, "readClockValid: clockSourceId=0x${csId.toString(16)} iface=$ifaceId valid=$valid")
                    return valid
                }
            }
        }
        Log.w(TAG, "readClockValid: all GET_CUR attempts failed")
        return false
    }

    /**
     * Set the alternate setting on the streaming interface via Java API.
     * This may properly allocate USB bandwidth, which the native ioctl might not.
     */
    fun setAltSetting(altSetting: Int): Boolean {
        val conn = connection ?: return false
        val device = currentDevice ?: return false

        val targetStreamingId = activeStreamingInterface?.id ?: cachedDeviceInfo?.interfaceId ?: -1

        // Find the UsbInterface with the matching playback interface ID and alt setting
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                iface.interfaceSubclass == 2 &&
                (targetStreamingId < 0 || iface.id == targetStreamingId) &&
                iface.alternateSetting == altSetting
            ) {
                val result = conn.setInterface(iface)
                Log.i(
                    TAG,
                    "setAltSetting($altSetting) via Java API: $result " +
                        "(iface id=${iface.id}, endpoints=${iface.endpointCount})",
                )
                return result
            }
        }

        Log.w(
            TAG,
            "setAltSetting($altSetting): no matching UsbInterface found, " +
                "trying all AudioStreaming interfaces...",
        )

        // Fallback: try any AudioStreaming interface with matching alt
        for (i in 0 until device.interfaceCount) {
            val iface = device.getInterface(i)
            if (iface.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                iface.interfaceSubclass == 2
            ) {
                Log.d(
                    TAG,
                    "  interface $i: id=${iface.id} alt=${iface.alternateSetting} " +
                        "endpoints=${iface.endpointCount}",
                )
            }
        }

        return false
    }
}
