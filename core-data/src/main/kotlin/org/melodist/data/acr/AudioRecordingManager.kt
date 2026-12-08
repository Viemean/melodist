package org.melodist.data.acr

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 麦克风录音管理器
 * 基于 AudioRecord 实现 16000Hz 单声道 PCM 采集与动态 RMS 能量计算
 */
class AudioRecordingManager {
    companion object {
        const val SAMPLE_RATE = 16000
        private const val CHANNEL_CONFIG = AudioFormat.CHANNEL_IN_MONO
        private const val AUDIO_FORMAT = AudioFormat.ENCODING_PCM_16BIT
        private const val INITIAL_CAPACITY = SAMPLE_RATE * 8
    }

    private var audioRecord: AudioRecord? = null
    private var recordingThread: Thread? = null
    private val isRecording = AtomicBoolean(false)

    private var pcmBuffer = ShortArray(INITIAL_CAPACITY)
    private var pcmSize = 0
    private val lock = Any()

    private val _audioEnergy = MutableStateFlow(0f)
    val audioEnergy: StateFlow<Float> = _audioEnergy.asStateFlow()

    val isRunning: Boolean
        get() = isRecording.get()

    /**
     * 开始采集音频。
     */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        synchronized(lock) {
            if (isRecording.get()) return true

            val minBufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_CONFIG, AUDIO_FORMAT)
            val bufferSize = max(minBufferSize, 4096)

            var initializedRecord: AudioRecord? = null

            val audioSources =
                listOf(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC,
                )

            for (source in audioSources) {
                try {
                    val record =
                        AudioRecord(
                            source,
                            SAMPLE_RATE,
                            CHANNEL_CONFIG,
                            AUDIO_FORMAT,
                            bufferSize,
                        )
                    if (record.state == AudioRecord.STATE_INITIALIZED) {
                        initializedRecord = record
                        android.util.Log.i(
                            "AudioRecordingManager",
                            "AudioRecord initialized successfully with source=$source, bufferSize=$bufferSize",
                        )
                        break
                    } else {
                        record.release()
                    }
                } catch (e: Exception) {
                    android.util.Log.w("AudioRecordingManager", "AudioRecord init attempt failed for source=$source: ${e.message}")
                }
            }

            if (initializedRecord == null) {
                android.util.Log.e("AudioRecordingManager", "AudioRecord initialization failed on all sources!")
                return false
            }

            try {
                audioRecord = initializedRecord
                synchronized(lock) { pcmSize = 0 }
                audioRecord?.startRecording()
                isRecording.set(true)

                recordingThread =
                    Thread({ recordLoop(bufferSize) }, "MicRecordThread").apply {
                        isDaemon = true
                        start()
                    }

                return true
            } catch (e: Exception) {
                android.util.Log.e("AudioRecordingManager", "AudioRecord start failed: ${e.message}", e)
                initializedRecord.release()
                audioRecord = null
                isRecording.set(false)
                return false
            }
        }
    }

    private fun recordLoop(bufferSize: Int) {
        val shortBuffer = ShortArray(bufferSize / 2)
        while (isRecording.get()) {
            val record = audioRecord ?: break
            val readCount = record.read(shortBuffer, 0, shortBuffer.size)
            if (readCount > 0) {
                var sumSquares = 0L
                synchronized(lock) {
                    if (pcmSize + readCount > pcmBuffer.size) {
                        pcmBuffer = pcmBuffer.copyOf(max(pcmBuffer.size * 2, pcmSize + readCount))
                    }
                    System.arraycopy(shortBuffer, 0, pcmBuffer, pcmSize, readCount)
                    pcmSize += readCount
                    for (i in 0 until readCount) {
                        val s = shortBuffer[i]
                        sumSquares += s.toLong() * s.toLong()
                    }
                }

                val rms = sqrt((sumSquares.toDouble() / readCount))
                val normalizedEnergy = (rms / 2500.0).coerceIn(0.0, 1.0).toFloat()
                _audioEnergy.value = normalizedEnergy
            } else if (readCount < 0) {
                if (isRecording.get()) {
                    android.util.Log.e("AudioRecordingManager", "AudioRecord.read error: $readCount")
                }
                break
            }
        }
    }

    /**
     * 检查最近 0.5 秒内是否存在有效声音信号 (RMS > 20)
     */
    fun hasMeaningfulSignal(): Boolean {
        synchronized(lock) {
            val total = pcmSize
            val windowSamples = 8000 // 0.5s @ 16000Hz
            val start = max(0, total - windowSamples)
            val count = total - start
            if (count <= 0) return false

            var sumSquares = 0L
            for (i in start until total) {
                val s = pcmBuffer[i].toLong()
                sumSquares += s * s
            }
            val rms = sqrt(sumSquares.toDouble() / count)
            return rms > 20.0
        }
    }

    /**
     * 获取当前累积的 16000Hz 原始 PCM 采样快照（未经任何前处理）
     */
    fun getRawSnapshotSamples(): ShortArray {
        synchronized(lock) {
            return pcmBuffer.copyOf(pcmSize)
        }
    }

    /**
     * 停止录音并释放资源
     */
    fun stop() {
        isRecording.set(false)
        _audioEnergy.value = 0f

        try {
            audioRecord?.stop()
        } catch (e: Exception) {
            Log.w("AudioRecordingManager", "Operation failed", e)
        }

        val thread = recordingThread
        recordingThread = null
        try {
            thread?.join(600)
        } catch (e: Exception) {
            Log.w("AudioRecordingManager", "Operation failed", e)
        }

        synchronized(lock) {
            try {
                audioRecord?.release()
            } catch (e: Exception) {
                Log.w("AudioRecordingManager", "Operation failed", e)
            }
            audioRecord = null
        }
    }
}
