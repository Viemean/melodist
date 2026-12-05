package org.melodist.data.cache

import android.content.ComponentCallbacks2
import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * 跨模块内存缓存统一注册表，联动全局缓存清理与系统低内存回收。
 */
object MemoryCacheRegistry {
    private const val TAG = "MemoryCacheRegistry"

    private data class Entry(
        val onClear: () -> Unit,
        val onTrim: (level: Int) -> Unit,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    /**
     * 注册一个业务内存缓存节点。
     *
     * @param name 唯一缓存标识名称
     * @param onClear 全量清理时触发的内存释放回调
     * @param onTrim 系统低内存等级回调（默认在 UI 隐藏或中度/严重内存压力时触发 [onClear]）
     */
    fun register(
        name: String,
        onClear: () -> Unit,
        onTrim: (level: Int) -> Unit = { level ->
            if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
                onClear()
            }
        },
    ) {
        entries[name] = Entry(onClear = onClear, onTrim = onTrim)
    }

    /**
     * 清空所有已注册的内存缓存。
     */
    fun clearAll() {
        entries.forEach { (name, entry) ->
            try {
                entry.onClear()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to clear memory cache: $name", e)
            }
        }
    }

    /**
     * 按系统内存压力等级通知所有已注册的内存缓存执行裁剪或释放。
     *
     * @param level Android ComponentCallbacks2 内存压力等级
     */
    fun trimMemory(level: Int) {
        entries.forEach { (name, entry) ->
            try {
                entry.onTrim(level)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to trim memory cache: $name (level=$level)", e)
            }
        }
    }
}
