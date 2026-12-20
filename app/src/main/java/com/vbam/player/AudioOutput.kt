package com.vbam.player

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * 音频输出：AudioTrack 流式播放，自己起一个泵线程从原生环形缓冲里取数据。
 *
 * 为什么不用 AAudio：Android 10 及更早的 AAudio 底下本来就是 AudioTrack 的 legacy 封装，
 * 多隔一层反而多一个黑盒（0.3 的空指针崩溃、0.4/0.5 的无声都出在这层）。
 * 直接用 AudioTrack + 自己的线程，行为完全可预期，也能用界面角标把「有没有数据」看清楚。
 *
 * 延迟控制（0.8）：模拟器按「真实时间」出样本、AudioTrack 按「真实时间」放样本，
 * 两者只要有一点速率差（哪怕 0.5%），积压就会一直堆下去 —— 0.7 上实测堆到了 942ms。
 * 所以这里加了一层有界抖动缓冲：队列超过 [MAX_QUEUE_MS] 就把多余的直接丢掉（丢的是旧数据），
 * 让它稳定收敛到 [TARGET_QUEUE_MS] 左右，音画不同步也随之收敛。
 */
class AudioOutput(private val sampleRate: Int = 48000) {

    private var track: AudioTrack? = null
    private var pump: Thread? = null

    @Volatile
    private var running = false

    val isRunning: Boolean get() = running

    /** 每次只搬 20ms，避免一口气塞太多导致延迟抖动 */
    private val chunkFrames = sampleRate / 50
    private val bytesPerMs = sampleRate * 4 / 1000          // 立体声 16bit：192 B/ms
    private val targetQueueBytes = bytesPerMs * TARGET_QUEUE_MS
    private val maxQueueBytes = bytesPerMs * MAX_QUEUE_MS

    @Synchronized
    fun start(): Boolean {
        if (running) return true

        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false

        // 缓冲就给最小可用值：给 minBuf*2 只是白白多一层延迟
        val bufferBytes = minBuf.coerceAtMost(bytesPerMs * 200)

        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } catch (e: Exception) {
            null
        } ?: return false

        if (t.state != AudioTrack.STATE_INITIALIZED) {
            t.release()
            return false
        }

        // 再把内核侧的缓冲压到 3 个 chunk（≈60ms），有些机型默认给得很大
        try {
            t.setBufferSizeInFrames(chunkFrames * 3)
        } catch (e: Exception) {
            // 老机型不支持就保持原样
        }
        t.play()

        track = t
        running = true

        // 起播前把积压压到目标值，别一上来就带着几百毫秒的旧音频
        trimQueue()

        val direct = ByteBuffer.allocateDirect(chunkFrames * 4).order(ByteOrder.LITTLE_ENDIAN)

        pump = thread(name = "vbam-audio", priority = Thread.MAX_PRIORITY) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            while (running) {
                trimQueue()
                val n = NativeCore.nativeReadAudio(direct, direct.capacity())
                if (n <= 0) {
                    // 环形缓冲还没数据（刚恢复 / 掉帧），小睡一下别空转
                    try {
                        Thread.sleep(2)
                    } catch (e: InterruptedException) {
                        break
                    }
                    continue
                }
                direct.position(0)
                direct.limit(n)
                val wrote = try {
                    t.write(direct, n, AudioTrack.WRITE_BLOCKING)
                } catch (e: Exception) {
                    -1
                }
                if (wrote < 0) break
            }
        }
        return true
    }

    /** 队列超过上限就丢掉多余的旧样本，把延迟钉在目标值附近。 */
    private fun trimQueue() {
        val queued = NativeCore.nativeAudioQueued()
        if (queued > maxQueueBytes) NativeCore.nativeDropAudio(queued - targetQueueBytes)
    }

    @Synchronized
    fun stop() {
        running = false
        pump?.let { p ->
            try {
                p.join(400)
            } catch (e: InterruptedException) {
                // ignore
            }
        }
        pump = null
        track?.let { t ->
            try {
                t.pause()
                t.flush()
                t.stop()
            } catch (e: Exception) {
                // 已经死掉的 track 不必再操心
            }
            t.release()
        }
        track = null
    }

    /** 电源/后台切换：只停泵和 track，不动模拟器。 */
    fun restartIfNeeded() {
        if (!running) start()
    }

    companion object {
        /** 收敛目标：队列里最多留这么多毫秒的预存音频 */
        private const val TARGET_QUEUE_MS = 60

        /** 超过这个量就认定积压了，直接丢到目标值 */
        private const val MAX_QUEUE_MS = 120
    }
}
