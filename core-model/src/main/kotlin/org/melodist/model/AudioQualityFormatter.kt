package org.melodist.model

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

object AudioQualityFormatter {
    private val dateFormatterCache = ConcurrentHashMap<String, DateTimeFormatter>()

    fun formatTrackQuality(
        tier: AudioQualityTier?,
        sampleRateHz: Int = 0,
        bitDepth: Int = 0,
        bitrateKbps: Int = 0,
    ): String {
        val tierBadge = tier?.let { AudioQualityTier.getBadge(it) } ?: "SQ"
        val specParts = mutableListOf<String>()
        if (bitDepth > 0) {
            specParts.add("$bitDepth-bit")
        }
        if (sampleRateHz > 0) {
            val khz =
                if (sampleRateHz % 1000 == 0) {
                    "${sampleRateHz / 1000}kHz"
                } else {
                    String.format(Locale.US, "%.1fkHz", sampleRateHz / 1000f)
                }
            specParts.add(khz)
        }
        if (bitrateKbps > 0) {
            specParts.add("${bitrateKbps}kbps")
        }
        return if (specParts.isEmpty()) {
            tierBadge
        } else {
            "$tierBadge · ${specParts.joinToString(" / ")}"
        }
    }

    fun formatDuration(durationSeconds: Int): String {
        if (durationSeconds <= 0) return "0:00"
        val minutes = durationSeconds / 60
        val seconds = durationSeconds % 60
        return "%d:%02d".format(minutes, seconds)
    }

    fun formatDurationMs(durationMs: Long): String {
        val totalSeconds = (durationMs / 1000).toInt()
        return formatDuration(totalSeconds)
    }

    /**
     * 将毫秒时长格式化为固定两位补零的 `mm:ss`（超过 1 小时时为 `h:mm:ss`）。
     */
    fun formatDurationPaddedMs(durationMs: Long): String {
        val totalSeconds = (durationMs.coerceAtLeast(0L) / 1000L).toInt()
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
            kb >= 1.0 -> String.format(Locale.US, "%.1f KB", kb)
            else -> "$bytes B"
        }
    }

    /**
     * 将计数格式化为中文紧凑单位（万 / 亿）。
     */
    fun formatChineseCount(count: Long): String =
        when {
            count >= 100_000_000L -> String.format(Locale.US, "%.1f亿", count / 100_000_000.0)
            count >= 10_000L -> String.format(Locale.US, "%.1f万", count / 10_000.0)
            else -> count.coerceAtLeast(0L).toString()
        }

    /**
     * 线程安全的日期时间格式化，内部按模式缓存 [DateTimeFormatter]。
     */
    fun formatDateTime(
        epochMs: Long,
        pattern: String,
    ): String {
        val formatter =
            dateFormatterCache.computeIfAbsent(pattern) {
                DateTimeFormatter.ofPattern(it, Locale.getDefault())
            }
        return Instant
            .ofEpochMilli(epochMs)
            .atZone(ZoneId.systemDefault())
            .format(formatter)
    }
}
