package org.melodist.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationStrategy
import org.melodist.model.MelodistJson
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal object JsonCacheFileHelper {
    private val fileLocks = ConcurrentHashMap<String, Any>()

    private fun lockFor(file: File): Any = fileLocks.computeIfAbsent(file.absolutePath) { Any() }

    fun <T> read(
        file: File?,
        deserializer: DeserializationStrategy<T>,
        tag: String,
    ): T? {
        if (file == null || !file.exists() || file.length() <= 0L) return null
        return synchronized(lockFor(file)) {
            if (!file.exists() || file.length() <= 0L) return@synchronized null
            try {
                MelodistJson.default.decodeFromString(deserializer, file.readText())
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(tag, "Failed to read cache from ${file.name}", e)
                null
            }
        }
    }

    fun writeTextAtomically(
        file: File?,
        content: String,
        tag: String,
    ) {
        if (file == null) return
        synchronized(lockFor(file)) {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tmpFile = File(parent, "${file.name}.tmp_${System.nanoTime()}")
            try {
                tmpFile.writeText(content)
                if (!tmpFile.renameTo(file)) {
                    file.writeText(content)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(tag, "Failed to write cache to ${file.name}", e)
            } finally {
                if (tmpFile.exists()) {
                    tmpFile.delete()
                }
            }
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
            val encoded = MelodistJson.default.encodeToString(serializer, data)
            writeTextAtomically(file, encoded, tag)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(tag, "Failed to encode cache for ${file.name}", e)
        }
    }

    fun deleteQuietly(
        file: File?,
        tag: String,
    ) {
        if (file == null) return
        synchronized(lockFor(file)) {
            try {
                file.delete()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(tag, "Failed to delete cache ${file.name}", e)
            }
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
