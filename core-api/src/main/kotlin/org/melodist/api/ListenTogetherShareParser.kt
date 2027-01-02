package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

private val DURATION_IMG_TAG_REGEX = Regex("""<img\b[^>]*>.*?</img>""", RegexOption.IGNORE_CASE)
private val DURATION_ANY_TAG_REGEX = Regex("""<[^>]+>""")

/**
 * 清理一起听心跳返回的 `durationText` 富文本标记（例如 `<weListen>...</weListen><img>...</img>`）。
 */
internal fun cleanListenTogetherDurationText(raw: String): String {
    if (raw.isBlank()) return ""
    return raw
        .replace(DURATION_IMG_TAG_REGEX, "")
        .replace(DURATION_ANY_TAG_REGEX, "")
        .trim()
}

private fun parseFromListenTogetherHttpUrl(urlString: String): Triple<String, String, Long> {
    val httpUrl = urlString.toHttpUrlOrNull() ?: return Triple("", "", 0L)
    val showId = httpUrl.queryParameter("showid").orEmpty()
    val encUin =
        httpUrl.queryParameter("share_encrypt_uin")?.ifBlank { null }
            ?: httpUrl.queryParameter("hosteuin").orEmpty()
    val songId = httpUrl.queryParameter("songid")?.toLongOrNull() ?: 0L
    return Triple(showId, encUin, songId)
}

/**
 * 解析并还原一起听分享文本，支持识别落地页 URL、原始房间号以及短链接重定向。
 *
 * @param rawText 用户输入的文本
 * @return Triple(showId, encUin, songId)
 */
suspend fun MusicApiService.resolveListenTogetherShareTarget(rawText: String): Triple<String, String, Long> =
    withContext(Dispatchers.IO) {
        if (rawText.isBlank()) return@withContext Triple("", "", 0L)

        val cleanText = rawText.trim()

        val urlRegex = Regex("https?://[a-zA-Z0-9\\-._~:/?#\\[\\]@!$&'*+,;=%]+")
        var matchedUrl = urlRegex.find(cleanText)?.value
        if (matchedUrl == null) {
            val domainRegex = Regex("(?:[a-zA-Z0-9-]+\\.)*y\\.qq\\.com/[a-zA-Z0-9\\-._~:/?#\\[\\]@!$&'*+,;=%]+")
            val domainMatch = domainRegex.find(cleanText)?.value
            if (domainMatch != null) {
                matchedUrl = "https://$domainMatch"
            }
        }

        if (matchedUrl != null) {
            val trimmedUrl = matchedUrl.trimEnd(',', '.', ';', ')', '，', '。')
            val initialParsed = parseFromListenTogetherHttpUrl(trimmedUrl)
            if (initialParsed.first.isNotBlank()) {
                return@withContext initialParsed
            }

            // 若直接解析未获得 showId，发起网络探测获取 302 重定向落地页
            try {
                val redirectClient =
                    client
                        .newBuilder()
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .build()

                val request =
                    Request
                        .Builder()
                        .url(trimmedUrl)
                        .header("User-Agent", MusicApiService.WEB_USER_AGENT)
                        .build()

                redirectClient.newCall(request).execute().use { response ->
                    val location = response.header("Location")
                    if (!location.isNullOrBlank()) {
                        val resolvedHttpUrl =
                            response.request.url
                                .resolve(location)
                                ?.toString() ?: location
                        val resolved = parseFromListenTogetherHttpUrl(resolvedHttpUrl)
                        if (resolved.first.isNotBlank()) {
                            return@withContext resolved
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiListenTogether", "resolve short url redirect failed", e)
            }
        }

        val lugcMatch = Regex("LUGC[0-9a-zA-Z]+").find(cleanText)
        if (lugcMatch != null) {
            return@withContext Triple(lugcMatch.value, "", 0L)
        }

        Triple("", "", 0L)
    }
