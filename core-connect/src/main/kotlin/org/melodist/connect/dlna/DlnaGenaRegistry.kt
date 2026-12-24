package org.melodist.connect.dlna

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.InetAddress
import java.net.URI
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * GENA 事件订阅记录与异步 `NOTIFY` 推送管理器。
 */
class DlnaGenaRegistry {
    data class Subscription(
        val sid: String,
        val path: String,
        val callbackUrls: List<String>,
        @Volatile var expiresAtMs: Long,
        val seq: AtomicLong = AtomicLong(0L),
    )

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val subscriptions = ConcurrentHashMap<String, Subscription>()
    private val client =
        OkHttpClient
            .Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .writeTimeout(3, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

    fun subscribe(
        path: String,
        callbackHeader: String?,
        timeoutSeconds: Int,
        initialPropertySetXml: String?,
    ): Subscription? {
        val urls = parseCallbackUrls(callbackHeader).filter { isSafeCallbackUrl(it) }.take(MAX_CALLBACKS_PER_SUBSCRIPTION)
        if (urls.isEmpty()) return null
        val now = System.currentTimeMillis()
        if (subscriptions.size >= MAX_SUBSCRIPTIONS) {
            subscriptions.entries.removeIf { it.value.expiresAtMs < now }
            if (subscriptions.size >= MAX_SUBSCRIPTIONS) return null
        }
        val boundedTimeout = timeoutSeconds.coerceIn(MIN_TIMEOUT_SEC, MAX_TIMEOUT_SEC)
        val sid = "uuid:${UUID.randomUUID()}"
        val sub =
            Subscription(
                sid = sid,
                path = path,
                callbackUrls = urls,
                expiresAtMs = now + boundedTimeout * MILLIS_PER_SECOND,
            )
        subscriptions[sid] = sub
        if (!initialPropertySetXml.isNullOrBlank()) {
            sendNotifyAsync(sub, initialPropertySetXml)
        }
        return sub
    }

    fun renew(
        sid: String,
        timeoutSeconds: Int,
    ): Subscription? {
        val sub = subscriptions[sid] ?: return null
        val boundedTimeout = timeoutSeconds.coerceIn(MIN_TIMEOUT_SEC, MAX_TIMEOUT_SEC)
        sub.expiresAtMs = System.currentTimeMillis() + boundedTimeout * MILLIS_PER_SECOND
        return sub
    }

    fun unsubscribe(sid: String): Boolean = subscriptions.remove(sid) != null

    fun notifyService(
        path: String,
        propertySetXml: String,
    ) {
        val now = System.currentTimeMillis()
        val iterator = subscriptions.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val sub = entry.value
            if (sub.expiresAtMs < now) {
                iterator.remove()
                continue
            }
            if (sub.path == path) {
                sendNotifyAsync(sub, propertySetXml)
            }
        }
    }

    fun clear() {
        subscriptions.clear()
    }

    private fun sendNotifyAsync(
        sub: Subscription,
        xmlPayload: String,
    ) {
        val seqValue = sub.seq.getAndIncrement()
        scope.launch {
            val body = xmlPayload.toRequestBody("text/xml; charset=utf-8".toMediaType())
            for (url in sub.callbackUrls) {
                try {
                    val request =
                        Request
                            .Builder()
                            .url(url)
                            .method("NOTIFY", body)
                            .addHeader("NT", "upnp:event")
                            .addHeader("NTS", "upnp:propchange")
                            .addHeader("SID", sub.sid)
                            .addHeader("SEQ", seqValue.toString())
                            .build()
                    client.newCall(request).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            Log.d(TAG, "GENA NOTIFY to $url returned ${resp.code}")
                        }
                    }
                    break
                } catch (e: Exception) {
                    Log.d(TAG, "GENA NOTIFY to $url failed", e)
                }
            }
        }
    }

    companion object {
        private const val TAG = "DlnaGenaRegistry"
        private const val MIN_TIMEOUT_SEC = 60
        private const val MAX_TIMEOUT_SEC = 3600
        private const val MILLIS_PER_SECOND = 1000L
        private const val MAX_SUBSCRIPTIONS = 32
        private const val MAX_CALLBACKS_PER_SUBSCRIPTION = 4
        private val CALLBACK_URL_REGEX = Regex("<(http://[^>]+)>", RegexOption.IGNORE_CASE)

        fun parseCallbackUrls(header: String?): List<String> {
            if (header.isNullOrBlank()) return emptyList()
            return CALLBACK_URL_REGEX.findAll(header).map { it.groupValues[1].trim() }.toList()
        }

        internal fun isSafeCallbackUrl(url: String): Boolean {
            val uri = runCatching { URI(url) }.getOrNull() ?: return false
            if (!uri.scheme.equals("http", ignoreCase = true)) return false
            val host = uri.host?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            if (uri.port !in -1..65535 || uri.port == 0) return false
            val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull() ?: return false
            if (addresses.isEmpty()) return false
            return addresses.all { addr ->
                !addr.isLoopbackAddress &&
                    !addr.isAnyLocalAddress &&
                    !addr.isMulticastAddress &&
                    !addr.isLinkLocalAddress &&
                    addr.isSiteLocalAddress
            }
        }

        fun parseTimeoutSeconds(header: String?): Int {
            if (header.isNullOrBlank()) return 1800
            val raw = header.trim().removePrefix("Second-").removePrefix("second-")
            if (raw.equals("infinite", ignoreCase = true)) return MAX_TIMEOUT_SEC
            return raw.toIntOrNull()?.coerceIn(MIN_TIMEOUT_SEC, MAX_TIMEOUT_SEC) ?: 1800
        }
    }
}
