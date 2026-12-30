package org.melodist.data.diag

import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * 轻量前台主线程卡顿看门狗，仅在主线程阻塞达到阈值时采集主线程调用栈。
 */
object MainThreadStallWatchdog {
    private const val PING_INTERVAL_MS = 200L
    private const val STALL_THRESHOLD_MS = 250L
    private const val SECONDARY_SAMPLE_DELAY_MS = 1_000L
    private const val MAX_CAPTURED_FRAMES = 30

    private val stateLock = ReentrantLock()
    private val foregroundCondition = stateLock.newCondition()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var started = false

    @Volatile
    private var foreground = false

    @Volatile
    private var responded = true

    private val pingRunnable =
        Runnable {
            responded = true
        }

    /**
     * 启动看门狗守护线程；多次调用幂等。
     */
    fun start() {
        stateLock.withLock {
            if (started) return
            started = true
            val thread = Thread(::watchLoop, "Melodist-StallWatchdog")
            thread.isDaemon = true
            thread.priority = Thread.MIN_PRIORITY
            thread.start()
        }
    }

    /**
     * 同步应用前后台状态；退后台时看门狗自动挂起休眠。
     */
    fun setForeground(isForeground: Boolean) {
        stateLock.withLock {
            foreground = isForeground
            if (isForeground) {
                foregroundCondition.signalAll()
            }
        }
    }

    private fun watchLoop() {
        val mainThread = Looper.getMainLooper().thread
        while (started) {
            stateLock.withLock {
                while (started && !foreground) {
                    try {
                        foregroundCondition.await()
                    } catch (_: InterruptedException) {
                        return
                    }
                }
            }
            if (!started) return

            responded = false
            val pingSentMs = SystemClock.elapsedRealtime()
            if (!mainHandler.post(pingRunnable)) {
                sleepQuietly(PING_INTERVAL_MS)
                continue
            }

            sleepQuietly(STALL_THRESHOLD_MS)
            if (!foreground || responded || Debug.isDebuggerConnected()) {
                sleepQuietly(PING_INTERVAL_MS)
                continue
            }

            val stallStartWallMs = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - pingSentMs)
            val capturedFrames = ArrayList<String>(MAX_CAPTURED_FRAMES)
            capturedFrames.addAll(formatStack(mainThread.stackTrace))
            var secondarySampled = false

            while (started && foreground && !responded && !Debug.isDebuggerConnected()) {
                sleepQuietly(PING_INTERVAL_MS)
                val elapsed = SystemClock.elapsedRealtime() - pingSentMs
                if (!secondarySampled && elapsed >= SECONDARY_SAMPLE_DELAY_MS && !responded) {
                    secondarySampled = true
                    val secondSample = formatStack(mainThread.stackTrace)
                    if (secondSample.isNotEmpty() && secondSample != capturedFrames) {
                        capturedFrames.add("--- secondary sample (+${elapsed}ms) ---")
                        capturedFrames.addAll(secondSample.take(12))
                    }
                }
            }

            if (!Debug.isDebuggerConnected()) {
                val totalStallMs = SystemClock.elapsedRealtime() - pingSentMs
                if (totalStallMs >= STALL_THRESHOLD_MS) {
                    DiagnosticLogHub.recordStall(
                        stallDurationMs = totalStallMs,
                        stackFrames = capturedFrames,
                        timestampMs = stallStartWallMs,
                    )
                    DiagnosticLogHub.record(
                        category = "UI",
                        event = "MAIN_THREAD_STALL",
                        detail = "durationMs=$totalStallMs top=${capturedFrames.firstOrNull().orEmpty()}",
                    )
                }
            }
        }
    }

    private fun formatStack(elements: Array<StackTraceElement>): List<String> =
        elements
            .take(MAX_CAPTURED_FRAMES)
            .map { "${it.className}.${it.methodName}(${it.fileName ?: "Unknown"}:${it.lineNumber})" }

    private fun sleepQuietly(durationMs: Long) {
        try {
            Thread.sleep(durationMs)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
