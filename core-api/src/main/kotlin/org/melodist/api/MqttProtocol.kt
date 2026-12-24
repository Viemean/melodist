package org.melodist.api

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

internal object MqttProtocol {
    private const val CONNECT: Byte = 0x10
    private const val CONNACK: Byte = 0x20
    private const val PUBLISH: Byte = 0x30
    private const val PUBACK: Byte = 0x40
    private const val SUBSCRIBE: Byte = (0x82).toByte()
    private const val SUBACK: Byte = (0x90).toByte()
    private const val PINGREQ: Byte = (0xC0).toByte()
    private const val PINGRESP: Byte = (0xD0).toByte()
    private const val DISCONNECT: Byte = (0xE0).toByte()

    private const val AUTH_METHOD: Byte = 0x15
    private const val USER_PROPERTY: Byte = 0x26
    private const val SERVER_REFERENCE: Byte = 0x1C
    private const val REASON_STRING: Byte = 0x1F

    /**
     * 构建 MQTT 5.0 CONNECT 控制报文。
     *
     * @param clientId 客户端唯一标识符
     * @param authMethod 扩展认证方法名称，未启用增强认证时传 `null`
     * @param userProperties 用户自定义属性键值对列表
     * @param keepAlive 保活心跳周期（秒），默认 45 秒
     * @return 编码后的完整二进制报文字节数组
     */
    fun buildConnectPacket(
        clientId: String,
        authMethod: String? = null,
        userProperties: List<Pair<String, String>> = emptyList(),
        keepAlive: Int = 45,
    ): ByteArray {
        val payload = ByteArrayOutputStream()
        val dos = DataOutputStream(payload)

        dos.writeShort(4)
        dos.write("MQTT".toByteArray(Charsets.UTF_8))
        dos.writeByte(5)
        dos.writeByte(0x02)
        dos.writeShort(keepAlive)

        val props = buildProperties(authMethod, userProperties)
        writeVariableByteInt(dos, props.size)
        dos.write(props)

        writeUtf8String(dos, clientId)

        val variableAndPayload = payload.toByteArray()
        val packet = ByteArrayOutputStream()
        packet.write(CONNECT.toInt())
        writeVariableByteInt(DataOutputStream(packet), variableAndPayload.size)
        packet.write(variableAndPayload)
        return packet.toByteArray()
    }

    /**
     * 构建 MQTT 5.0 SUBSCRIBE 订阅报文。
     *
     * @param packetId 报文标识符
     * @param topic 待订阅的主题过滤器字符串
     * @param userProperties 用户自定义属性键值对列表
     * @return 编码后的完整二进制订阅报文字节数组
     */
    fun buildSubscribePacket(
        packetId: Int,
        topic: String,
        userProperties: List<Pair<String, String>> = emptyList(),
    ): ByteArray {
        val payload = ByteArrayOutputStream()
        val dos = DataOutputStream(payload)

        dos.writeShort(packetId)

        val props = buildProperties(null, userProperties)
        writeVariableByteInt(dos, props.size)
        dos.write(props)

        writeUtf8String(dos, topic)
        dos.writeByte(0)

        val variableAndPayload = payload.toByteArray()
        val packet = ByteArrayOutputStream()
        packet.write(SUBSCRIBE.toInt())
        writeVariableByteInt(DataOutputStream(packet), variableAndPayload.size)
        packet.write(variableAndPayload)
        return packet.toByteArray()
    }

    fun buildPingReqPacket(): ByteArray = byteArrayOf(PINGREQ, 0x00)

    fun buildPubAckPacket(packetId: Int): ByteArray =
        byteArrayOf(
            PUBACK,
            0x02,
            ((packetId shr 8) and 0xFF).toByte(),
            (packetId and 0xFF).toByte(),
        )

    data class MqttMessage(
        val type: Byte,
        val serverReference: String? = null,
        val userProperties: Map<String, String> = emptyMap(),
        val payload: ByteArray? = null,
        val packetId: Int? = null,
        val reasonCode: Int = 0,
    )

    /**
     * 解析接收到的 MQTT 协议二进制报文并提取消息结构。
     *
     * @param data 原始字节数组
     * @return 解码后的 [MqttMessage] 实例；当输入为空或解析遇到未识别报文时返回对应的基本消息或 `null`
     */
    fun parsePacket(data: ByteArray): MqttMessage? {
        if (data.isEmpty()) return null
        val buf = ByteBuffer.wrap(data)
        val firstByte = buf.get().toInt() and 0xFF
        val typeByte = (firstByte and 0xF0).toByte()
        val flags = firstByte and 0x0F
        val remainingLength = decodeVariableByteInt(buf)
        if (remainingLength < 0) return null
        val packetEnd = minOf(buf.position() + remainingLength, buf.limit())
        buf.limit(packetEnd)

        return when (typeByte) {
            CONNACK -> parseConnack(buf)
            SUBACK -> MqttMessage(type = SUBACK)
            PINGRESP -> MqttMessage(type = PINGRESP)
            DISCONNECT -> MqttMessage(type = DISCONNECT, reasonCode = if (buf.hasRemaining()) buf.get().toInt() and 0xFF else 0)
            PUBLISH -> parsePublish(buf, qos = (flags and 0x06) shr 1)
            else -> MqttMessage(type = typeByte)
        }
    }

    private fun parseConnack(buf: ByteBuffer): MqttMessage {
        if (buf.remaining() < 2) return MqttMessage(CONNACK)
        buf.get()
        val reasonCode = buf.get().toInt() and 0xFF

        if (!buf.hasRemaining()) return MqttMessage(CONNACK, reasonCode = reasonCode)

        val propsLen = decodeVariableByteInt(buf)
        if (propsLen < 0) return MqttMessage(CONNACK, reasonCode = reasonCode)
        val propsEnd = minOf(buf.position() + propsLen, buf.limit())
        var serverRef: String? = null
        val userProps = mutableMapOf<String, String>()

        while (buf.position() < propsEnd && buf.hasRemaining()) {
            val propId = buf.get().toInt() and 0xFF
            when (propId) {
                SERVER_REFERENCE.toInt() -> {
                    serverRef = readUtf8String(buf)
                }

                REASON_STRING.toInt() -> {
                    readUtf8String(buf)
                }

                USER_PROPERTY.toInt() -> {
                    val k = readUtf8String(buf)
                    val v = readUtf8String(buf)
                    userProps[k] = v
                }

                else -> {
                    if (!skipPropertyValue(buf, propId, propsEnd)) {
                        buf.position(propsEnd)
                        break
                    }
                }
            }
        }
        buf.position(propsEnd)

        if ((reasonCode == 0x9D || reasonCode == 0x9C) && !serverRef.isNullOrBlank()) {
            return MqttMessage(CONNACK, serverReference = serverRef, userProperties = userProps, reasonCode = reasonCode)
        }
        return MqttMessage(CONNACK, userProperties = userProps, reasonCode = reasonCode)
    }

    private fun parsePublish(
        buf: ByteBuffer,
        qos: Int,
    ): MqttMessage {
        readUtf8String(buf)
        val packetId =
            if (qos > 0 && buf.remaining() >= 2) {
                buf.short.toInt() and 0xFFFF
            } else {
                null
            }
        val propsLen = if (buf.hasRemaining()) decodeVariableByteInt(buf) else 0
        if (propsLen < 0) return MqttMessage(PUBLISH, null, emptyMap(), ByteArray(0), packetId = packetId)
        val propsEnd = minOf(buf.position() + propsLen, buf.limit())
        val userProps = mutableMapOf<String, String>()

        while (buf.position() < propsEnd && buf.hasRemaining()) {
            val propId = buf.get().toInt() and 0xFF
            when (propId) {
                USER_PROPERTY.toInt() -> {
                    val key = readUtf8String(buf)
                    val value = readUtf8String(buf)
                    userProps[key] = value
                }

                else -> {
                    if (!skipPropertyValue(buf, propId, propsEnd)) {
                        buf.position(propsEnd)
                        break
                    }
                }
            }
        }
        buf.position(propsEnd)
        val payload = ByteArray(buf.remaining())
        buf.get(payload)
        return MqttMessage(PUBLISH, null, userProps, payload, packetId = packetId)
    }

    private fun skipPropertyValue(
        buf: ByteBuffer,
        propId: Int,
        propsEnd: Int,
    ): Boolean {
        val remaining = propsEnd - buf.position()
        return when (propId) {
            // 1-byte integer properties
            0x01, 0x17, 0x19, 0x24, 0x25, 0x28, 0x29, 0x2A -> {
                if (remaining < 1) return false
                buf.get()
                true
            }

            // 2-byte integer properties
            0x13, 0x21, 0x22, 0x23 -> {
                if (remaining < 2) return false
                buf.short
                true
            }

            // 4-byte integer properties
            0x02, 0x11, 0x18, 0x27 -> {
                if (remaining < 4) return false
                buf.int
                true
            }

            // Variable byte integer
            0x0B -> {
                decodeVariableByteInt(buf) >= 0
            }

            // UTF-8 string or binary data (2-byte length prefix)
            0x03, 0x08, 0x09, 0x12, 0x15, 0x16, 0x1A, 0x1C, 0x1F -> {
                if (remaining < 2) return false
                val len = buf.short.toInt() and 0xFFFF
                if (buf.position() + len > propsEnd) return false
                buf.position(buf.position() + len)
                true
            }

            // UTF-8 string pair
            0x26 -> {
                readUtf8String(buf)
                readUtf8String(buf)
                true
            }

            else -> {
                false
            }
        }
    }

    private fun buildProperties(
        authMethod: String?,
        userProperties: List<Pair<String, String>>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val dos = DataOutputStream(out)
        if (authMethod != null) {
            dos.writeByte(AUTH_METHOD.toInt())
            writeUtf8String(dos, authMethod)
        }
        for ((key, value) in userProperties) {
            dos.writeByte(USER_PROPERTY.toInt())
            writeUtf8String(dos, key)
            writeUtf8String(dos, value)
        }
        return out.toByteArray()
    }

    private fun writeUtf8String(
        dos: DataOutputStream,
        value: String,
    ) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        dos.writeShort(bytes.size)
        dos.write(bytes)
    }

    private fun writeVariableByteInt(
        dos: DataOutputStream,
        value: Int,
    ) {
        var v = value
        do {
            var byte = v % 128
            v /= 128
            if (v > 0) byte = byte or 0x80
            dos.writeByte(byte)
        } while (v > 0)
    }

    private fun decodeVariableByteInt(buf: ByteBuffer): Int {
        var value = 0
        var multiplier = 1
        var bytesRead = 0
        var byte: Int
        do {
            if (!buf.hasRemaining() || bytesRead >= 4) return -1
            byte = buf.get().toInt() and 0xFF
            value += (byte and 0x7F) * multiplier
            multiplier *= 128
            bytesRead++
        } while (byte and 0x80 != 0)
        return value
    }

    private fun readUtf8String(buf: ByteBuffer): String {
        if (buf.remaining() < 2) {
            buf.position(buf.limit())
            return ""
        }
        val len = buf.short.toInt() and 0xFFFF
        if (buf.remaining() < len) {
            buf.position(buf.limit())
            return ""
        }
        val bytes = ByteArray(len)
        buf.get(bytes)
        return String(bytes, Charsets.UTF_8)
    }
}
