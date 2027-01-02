package org.melodist.api

import java.net.URLEncoder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 腾讯云 COS V5 请求签名生成器。
 */
internal object CosV5Signer {
    fun buildAuthorization(
        secretId: String,
        secretKey: String,
        keyTime: String,
        method: String,
        canonicalUri: String,
        host: String,
        securityToken: String = "",
    ): String {
        val signKey = hmacSha1Hex(secretKey, keyTime)
        val normalizedUri = if (canonicalUri.startsWith("/")) canonicalUri else "/$canonicalUri"
        val headers =
            buildList {
                add("host" to cosUrlEncode(host.lowercase()))
                if (securityToken.isNotBlank()) {
                    add("x-cos-security-token" to cosUrlEncode(securityToken))
                }
            }.sortedBy { it.first }
        val headerList = headers.joinToString(";") { it.first }
        val httpHeaders = headers.joinToString("&") { "${it.first}=${it.second}" }
        val httpString = "${method.lowercase()}\n$normalizedUri\n\n$httpHeaders\n"
        val stringToSign = "sha1\n$keyTime\n${sha1Hex(httpString.toByteArray(Charsets.UTF_8))}\n"
        val signature = hmacSha1Hex(signKey, stringToSign)
        return "q-sign-algorithm=sha1" +
            "&q-ak=$secretId" +
            "&q-sign-time=$keyTime" +
            "&q-key-time=$keyTime" +
            "&q-header-list=$headerList" +
            "&q-url-param-list=" +
            "&q-signature=$signature"
    }

    private fun cosUrlEncode(value: String): String =
        URLEncoder
            .encode(value, "UTF-8")
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")

    internal fun sha1Hex(data: ByteArray): String =
        MessageDigest
            .getInstance("SHA-1")
            .digest(data)
            .joinToString("") { "%02x".format(it) }

    private fun hmacSha1Hex(
        key: String,
        data: String,
    ): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        return mac
            .doFinal(data.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}
