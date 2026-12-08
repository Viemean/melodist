package org.melodist.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import org.melodist.model.MelodistJson
import java.io.File

internal object JsonCacheFileHelper {
    fun <T> read(
        file: File?,
        deserializer: DeserializationStrategy<T>,
        tag: String,
    ): T? {
        if (file == null || !file.exists() || file.length() <= 0L) return null
        return try {
            MelodistJson.default.decodeFromString(deserializer, file.readText())
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(tag, "Failed to read cache from ${file.name}", e)
            null
        }
    }

    fun <T> write(
        file: File?,
        serializer: SerializationStrategy<T>,
        data: T,
        tag: String,
    ) {
        if (file == null) return
        try {
            file.writeText(MelodistJson.default.encodeToString(serializer, data))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(tag, "Failed to write cache to ${file.name}", e)
        }
    }

    fun deleteQuietly(
        file: File?,
        tag: String,
    ) {
        if (file == null) return
        try {
            file.delete()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(tag, "Failed to delete cache ${file.name}", e)
        }
    }

    fun cleanupDatedFiles(
        dir: File?,
        prefix: String,
        keepDateStr: String,
        tag: String,
        legacyFileName: String? = null,
    ) {
        if (dir == null) return
        try {
            if (legacyFileName != null) {
                val legacyFile = File(dir, legacyFileName)
                if (legacyFile.exists()) {
                    legacyFile.delete()
                }
            }
            val keepName = "$prefix$keepDateStr.json"
            val files =
                dir.listFiles { _, name ->
                    if (!name.startsWith(prefix) || !name.endsWith(".json")) return@listFiles false
                    val datePart = name.removePrefix(prefix).removeSuffix(".json")
                    datePart.length == 8 && datePart.all(Char::isDigit)
                } ?: return
            for (file in files) {
                if (file.name != keepName) {
                    file.delete()
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(tag, "Failed to cleanup cache files for $prefix", e)
        }
    }
}
