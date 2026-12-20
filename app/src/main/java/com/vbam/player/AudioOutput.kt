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
 */
class AudioOutput(private val sampleRate: Int = 48000) {

    private var track: AudioTrack? = null
    private var pump: Thread? = null

    @Volatile
    private var running = false

    val isRunning: Boolean get() = running

    @Synchronized
    fun start(): Boolean {
        if (running) return true

        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false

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
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            null
        } ?: return false

        if (t.state != AudioTrack.STATE_INITIALIZED) {
            t.release()
            return false
        }
        t.play()

        track = t
        running = true

        // 一次最多搬 120ms：够大不卡，也不至于把延迟拖长
        val direct = ByteBuffer.allocateDirect(sampleRate * 4 * 120 / 1000)
            .order(ByteOrder.LITTLE_ENDIAN)

        pump = thread(name = "vbam-audio", priority = Thread.MAX_PRIORITY) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            while (running) {
                val n = NativeCore.nativeReadAudio(direct, direct.capacity())
                if (n <= 0) {
                    // 环形缓冲还没数据（刚恢复 / 掉帧），小睡一下别空转
                    try {
                        Thread.sleep(3)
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
}
