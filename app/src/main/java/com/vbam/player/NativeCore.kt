package com.vbam.player

import java.nio.ByteBuffer

/** C++ 侧（native/jni_bridge.cpp）暴露的全部入口，UI 只通过这些函数干活。 */
object NativeCore {
    init { System.loadLibrary("vbamcore") }

    external fun nativeCreate(): Long
    external fun nativeLoad(handle: Long, rom: String, battery: String, bios: String): IntArray?
    external fun nativeStart(handle: Long)
    external fun nativePause(handle: Long)
    external fun nativeResume(handle: Long, sampleRate: Int)
    external fun nativeStop(handle: Long)
    external fun nativeDestroy(handle: Long)
    external fun nativeSetButtons(handle: Long, mask: Int)
    external fun nativeSetSpeed(handle: Long, percent: Int)
    external fun nativeReset(handle: Long)
    external fun nativeFlushBattery(handle: Long)
    external fun nativeFrameSeq(handle: Long): Long
    external fun nativeCopyFrame(handle: Long, buffer: ByteBuffer, stride: Int): Boolean
    external fun nativeSaveState(handle: Long, slot: Int, dir: String): Boolean
    external fun nativeLoadState(handle: Long, slot: Int, dir: String): Boolean
    external fun nativeAudioQueued(): Int
    external fun nativeStartAudio(sampleRate: Int)
    external fun nativeStopAudio()
    external fun nativeAudioStatus(): String
    external fun nativeReadAudio(dst: java.nio.ByteBuffer, maxBytes: Int): Int
    external fun nativePlayTestTone(ms: Int)
    external fun nativeTakePeak(): Int
    external fun nativeDropAudio(bytes: Int)
    external fun nativeCoreAudioReady(): Int
    external fun nativeSetVolume(handle: Long, volume: Float)
    external fun nativeSetRtc(handle: Long, on: Boolean)
    external fun nativeSetSaveType(handle: Long, type: Int, flashSize: Int)
    external fun nativeSetGbPalette(handle: Long, index: Int)

    external fun nativeSetGbSystem(handle: Long, system: Int)

    external fun nativeSetLink(handle: Long, role: Int, host: String, players: Int)
    external fun nativeLinkStatus(handle: Long): String
    external fun nativeCheatsAdd(handle: Long, kind: Int, code: String, desc: String): Boolean
    external fun nativeCheatsClear(handle: Long)
    external fun nativeCheatsCount(handle: Long): Int
    external fun nativeSaveDiag(handle: Long): String
    external fun nativeDiagLine(handle: Long): String
    external fun nativeFormatBattery(handle: Long)
}

/** 与核心内部位序一致的按键掩码（VBA 传统掩码）。 */
object GameKeys {
    const val A = 1 shl 0
    const val B = 1 shl 1
    const val SELECT = 1 shl 2
    const val START = 1 shl 3
    const val RIGHT = 1 shl 4
    const val LEFT = 1 shl 5
    const val UP = 1 shl 6
    const val DOWN = 1 shl 7
    const val R = 1 shl 8
    const val L = 1 shl 9
}

/** 一个已装载的会话。 */
data class Session(
    val handle: Long,
    val width: Int,
    val height: Int,
    val isGb: Boolean,
) {
    val aspect: Float get() = width.toFloat() / height
}
