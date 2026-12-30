package org.melodist.data.diag

import java.util.Locale

/**
 * 诊断日志脱敏与曲目标识格式化工具。
 */
object DiagnosticSanitizer {
    private val urlWithQueryRegex = Regex("""(https?://[^\s?#]+)\?[^\s"'<>]+""")
    private val sensitiveHeaderRegex =
        Regex(
            """(?i)\b(cookie|authorization|x-auth-token|set-cookie)\s*[:=]\s*[^\r\n;,]+""",
        )
    private val bearerTokenRegex = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")
    private val sensitiveParamRegex =
        Regex(
            """(?i)\b(vkey|uin|qm_keyst|qqmusic_key|pskey|p_skey|skey|guid|token|access_token|refresh_token|password|passwd|secret|apikey|api_key)\s*[:=]\s*[^\s&;,\]"'}]+""",
        )
    private val localPathRegex =
        Regex(
            """(?:/storage/emulated/\d+|/sdcard|/data/(?:user/\d+|data)/[^/\s]+)/[^\s"'<>]+""",
        )
    private val fileUriRegex = Regex("""file://[^\s"'<>]+""")

    /**
     * 将曲目来源格式化为不含隐私信息的摘要标识。
     */
    fun summarizeTrackRef(
        songMid: String?,
        isLocal: Boolean = false,
        isWebDav: Boolean = false,
        localFilePath: String? = null,
    ): String {
        val mid = songMid.orEmpty().trim()
        val ext = extractSafeExtension(localFilePath)
        val isLocalTrack =
            isLocal ||
                mid.startsWith("local_") ||
                mid.startsWith("pc_local_") ||
                !localFilePath.isNullOrBlank()
        return when {
            isWebDav || mid.startsWith("webdav_") -> if (ext.isNotEmpty()) "webdav:.$ext" else "webdav"
            isLocalTrack -> if (ext.isNotEmpty()) "local:.$ext" else "local"
            mid.isNotBlank() -> mid
            else -> "none"
        }
    }

    /**
     * 对诊断文本执行隐私脱敏，剥离 URL 查询参数、认证凭据与本地路径。
     */
    fun sanitize(text: String): String {
        if (text.isEmpty()) return text
        var result = urlWithQueryRegex.replace(text) { "${it.groupValues[1]}?<redacted>" }
        result = bearerTokenRegex.replace(result, "Bearer <redacted>")
        result = sensitiveHeaderRegex.replace(result) { "${it.groupValues[1]}=<redacted>" }
        result = sensitiveParamRegex.replace(result) { "${it.groupValues[1]}=<redacted>" }
        result = fileUriRegex.replace(result, "file://<redacted>")
        result = localPathRegex.replace(result, "<local_path>")
        return result
    }

    private fun extractSafeExtension(path: String?): String {
        if (path.isNullOrBlank()) return ""
        val clean = path.substringBefore('?').substringBefore('#')
        val name = clean.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot >= name.length - 1) return ""
        val ext = name.substring(dot + 1).lowercase(Locale.US)
        return if (ext.length in 1..8 && ext.all { it.isLetterOrDigit() }) ext else ""
    }
}
