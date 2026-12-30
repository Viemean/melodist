package org.melodist.data.diag

import android.os.SystemClock

/**
 * 单条结构化诊断事件。
 */
data class DiagnosticEvent(
    val timestampMs: Long,
    val elapsedMs: Long,
    val category: String,
    val event: String,
    val detail: String,
)

/**
 * 单次主线程阻塞快照。
 */
data class MainThreadStallRecord(
    val timestampMs: Long,
    val stallDurationMs: Long,
    val stackFrames: List<String>,
)

/**
 * 内存有界诊断事件与卡顿堆栈收集中心。
 */
object DiagnosticLogHub {
    const val MAX_EVENTS = 600
    const val MAX_STALLS = 20
    private const val MAX_STACK_FRAMES = 30

    private val lock = Any()
    private val events = ArrayDeque<DiagnosticEvent>(MAX_EVENTS)
    private val stalls = ArrayDeque<MainThreadStallRecord>(MAX_STALLS)
    private val snapshotProviders = LinkedHashMap<String, () -> Map<String, String>>()

    @Volatile
    private var appMetadata: Map<String, String> = emptyMap()

    /**
     * 设置宿主应用基础元数据（版本、渠道、包名等）。
     */
    fun configureAppMetadata(metadata: Map<String, String>) {
        appMetadata = LinkedHashMap(metadata)
    }

    /**
     * 读取宿主应用基础元数据快照。
     */
    fun getAppMetadata(): Map<String, String> = appMetadata

    /**
     * 注册只读诊断快照提供器，导出时按注册顺序采集。
     */
    fun registerSnapshotProvider(
        sectionName: String,
        provider: () -> Map<String, String>,
    ) {
        synchronized(lock) {
            snapshotProviders[sectionName] = provider
        }
    }

    /**
     * 记录一条结构化诊断事件到内存环形缓冲。
     */
    fun record(
        category: String,
        event: String,
        detail: String = "",
        timestampMs: Long = System.currentTimeMillis(),
        elapsedMs: Long = safeElapsedRealtime(),
    ) {
        val entry =
            DiagnosticEvent(
                timestampMs = timestampMs,
                elapsedMs = elapsedMs,
                category = category,
                event = event,
                detail = detail,
            )
        synchronized(lock) {
            if (events.size >= MAX_EVENTS) {
                events.removeFirst()
            }
            events.addLast(entry)
        }
    }

    /**
     * 记录一次主线程阻塞事件与堆栈快照到内存环形缓冲。
     */
    fun recordStall(
        stallDurationMs: Long,
        stackFrames: List<String>,
        timestampMs: Long = System.currentTimeMillis(),
    ) {
        val entry =
            MainThreadStallRecord(
                timestampMs = timestampMs,
                stallDurationMs = stallDurationMs,
                stackFrames = stackFrames.take(MAX_STACK_FRAMES),
            )
        synchronized(lock) {
            if (stalls.size >= MAX_STALLS) {
                stalls.removeFirst()
            }
            stalls.addLast(entry)
        }
    }

    /**
     * 获取当前缓冲中的全部诊断事件副本。
     */
    fun snapshotEvents(): List<DiagnosticEvent> = synchronized(lock) { events.toList() }

    /**
     * 获取当前缓冲中的全部主线程卡顿快照副本。
     */
    fun snapshotStalls(): List<MainThreadStallRecord> = synchronized(lock) { stalls.toList() }

    /**
     * 采集全部已注册的只读状态快照。
     */
    fun collectSnapshots(): Map<String, Map<String, String>> {
        val providers = synchronized(lock) { snapshotProviders.toList() }
        val result = LinkedHashMap<String, Map<String, String>>(providers.size)
        for ((section, provider) in providers) {
            val values =
                runCatching { provider() }.getOrElse { error ->
                    mapOf("error" to (error.javaClass.simpleName ?: "Exception"))
                }
            result[section] = values
        }
        return result
    }

    /**
     * 清空内存中的所有事件与卡顿记录。
     */
    fun clear() {
        synchronized(lock) {
            events.clear()
            stalls.clear()
        }
    }

    private fun safeElapsedRealtime(): Long =
        try {
            SystemClock.elapsedRealtime()
        } catch (_: Throwable) {
            0L
        }
}
