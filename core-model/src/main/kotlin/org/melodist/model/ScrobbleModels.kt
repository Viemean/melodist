package org.melodist.model

import kotlinx.serialization.Serializable

/**
 * 听歌记录音源类别。
 */
@Serializable
enum class ScrobbleSourceType(
    val displayName: String,
) {
    QQ_MUSIC("QQ Music"),
    LOCAL("Local"),
    WEBDAV("WebDAV"),
}

/**
 * 听歌记录上报端侧标识。
 */
@Serializable
data class ScrobbleClientInfo(
    val mediaPlayer: String = "Melodist",
    val submissionClient: String = "Melodist Mobile",
)

/**
 * 标准单曲听歌事件模型。
 */
@Serializable
data class ScrobbleTrackEvent(
    val listenedAtEpochSec: Long = 0L,
    val trackName: String = "",
    val artistName: String = "",
    val releaseName: String = "",
    val durationMs: Long = 0L,
    val playedMs: Long = 0L,
    val completed: Boolean = false,
    val sourceType: ScrobbleSourceType = ScrobbleSourceType.QQ_MUSIC,
    val client: ScrobbleClientInfo = ScrobbleClientInfo(),
) {
    companion object {
        const val MIN_SCROBBLE_TRACK_DURATION_MS = 30_000L
        const val MAX_SCROBBLE_THRESHOLD_MS = 240_000L

        private val TRAILING_PAREN_REGEX = Regex("""^(.*?)\s*[(\uFF08]([^()\uFF08\uFF09]+)[)\uFF09]\s*$""")
        private val KANA_REGEX = Regex("""[\u3040-\u30FF]""")
        private val HANGUL_REGEX = Regex("""[\uAC00-\uD7AF]""")
        private val CJK_REGEX = Regex("""[\u4E00-\u9FFF]""")
        private val LATIN_REGEX = Regex("""[A-Za-z]""")
        private val VERSION_KEYWORD_REGEX =
            Regex(
                """(?i)\b(feat|ft|ver|version|live|remix|mix|acoustic|inst|instrumental|demo|edit|size|tv|short|full|piano|cover|remaster|remastered|mono|stereo)\b|(伴奏|纯音乐|现场|翻唱|合唱|重制|原版|完整版|中文版|日文版|英文版|演奏版|吉他版|钢琴版|电音版|混音|试听)""",
            )

        /**
         * 清理 QQ 音乐在歌名末尾附加的中文译名与影视/动画出处括号，保留版本标识与本地/WebDAV 原始标题。
         */
        fun sanitizeTrackName(
            rawTitle: String,
            sourceType: ScrobbleSourceType,
        ): String {
            var current = rawTitle.trim()
            if (sourceType != ScrobbleSourceType.QQ_MUSIC || current.isEmpty()) {
                return current
            }
            while (true) {
                val match = TRAILING_PAREN_REGEX.matchEntire(current) ?: break
                val mainPart = match.groupValues[1].trim()
                val parenContent = match.groupValues[2].trim()
                if (mainPart.isEmpty()) break
                if (isMediaAnnotation(parenContent) || isForeignTrackWithChineseTranslation(mainPart, parenContent)) {
                    current = mainPart
                } else {
                    break
                }
            }
            return current
        }

        private fun isMediaAnnotation(content: String): Boolean = content.contains('《') && content.contains('》')

        private fun isForeignTrackWithChineseTranslation(
            mainPart: String,
            parenContent: String,
        ): Boolean {
            val mainIsForeign =
                KANA_REGEX.containsMatchIn(mainPart) ||
                    HANGUL_REGEX.containsMatchIn(mainPart) ||
                    (!CJK_REGEX.containsMatchIn(mainPart) && LATIN_REGEX.containsMatchIn(mainPart))
            if (!mainIsForeign) return false
            return CJK_REGEX.containsMatchIn(parenContent) &&
                !KANA_REGEX.containsMatchIn(parenContent) &&
                !HANGUL_REGEX.containsMatchIn(parenContent) &&
                !VERSION_KEYWORD_REGEX.containsMatchIn(parenContent)
        }

        /**
         * 有效听歌判定：总时长 >= 30s 时需播放满 50% 或 240s；总时长未知时需播放满 30s。
         */
        fun isQualifiedScrobble(
            durationMs: Long,
            playedMs: Long,
        ): Boolean {
            if (playedMs <= 0L) return false
            if (durationMs <= 0L) {
                return playedMs >= MIN_SCROBBLE_TRACK_DURATION_MS
            }
            if (durationMs < MIN_SCROBBLE_TRACK_DURATION_MS) return false
            val requiredMs = minOf(durationMs / 2L, MAX_SCROBBLE_THRESHOLD_MS)
            return playedMs >= requiredMs
        }

        /**
         * 从 [Song] 构建 [ScrobbleTrackEvent]，歌名或歌手为空时返回 null。
         */
        fun fromSong(
            song: Song,
            playedMs: Long,
            listenedAtEpochSec: Long,
            client: ScrobbleClientInfo,
        ): ScrobbleTrackEvent? {
            val sourceType =
                when {
                    song.isWebDav || song.songMid.startsWith("webdav_") -> ScrobbleSourceType.WEBDAV
                    song.isLocal || song.songMid.startsWith("local_") -> ScrobbleSourceType.LOCAL
                    else -> ScrobbleSourceType.QQ_MUSIC
                }
            val cleanTrack = sanitizeTrackName(song.name, sourceType)
            if (cleanTrack.isEmpty()) return null

            val cleanArtist =
                song.singerList
                    .map { it.name.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .joinToString(" / ")
                    .ifEmpty { song.singer.trim() }
            if (cleanArtist.isEmpty()) return null

            val cleanAlbum = song.album.trim()
            val durationMs = song.durationSeconds.toLong().coerceAtLeast(0L) * 1000L
            val clampedPlayedMs =
                if (durationMs > 0L) {
                    playedMs.coerceIn(0L, durationMs)
                } else {
                    playedMs.coerceAtLeast(0L)
                }
            val completed = durationMs > 0L && clampedPlayedMs >= (durationMs * 85L / 100L)

            return ScrobbleTrackEvent(
                listenedAtEpochSec = listenedAtEpochSec,
                trackName = cleanTrack,
                artistName = cleanArtist,
                releaseName = cleanAlbum,
                durationMs = durationMs,
                playedMs = clampedPlayedMs,
                completed = completed,
                sourceType = sourceType,
                client = client,
            )
        }
    }
}
