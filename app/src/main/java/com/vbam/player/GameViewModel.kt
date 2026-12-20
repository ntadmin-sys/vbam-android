package com.vbam.player

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import java.io.File

/**
 * 掌管一个正在运行的模拟器实例。
 *
 * 放在 ViewModel 里是为了「旋转屏幕不丢游戏」：Activity 重建时 ViewModel 存活，
 * 原生句柄和模拟状态都还在，重建的只是界面。
 */
class GameViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = RomRepository(app)

    var session by mutableStateOf<Session?>(null)
        private set

    private var currentRom: File? = null

    /** 打开 ROM（同一份 ROM 重复调用直接复用）。 */
    fun open(rom: File): Session? {
        session?.let { if (currentRom?.absolutePath == rom.absolutePath) return it }
        close()

        val handle = NativeCore.nativeCreate()
        val bios = File(rom.parentFile, "gba_bios.bin").takeIf { it.exists() }?.absolutePath ?: ""
        val info = NativeCore.nativeLoad(
            handle,
            rom.absolutePath,
            repo.batteryFile(rom).absolutePath,
            bios,
        )
        if (info == null) {
            NativeCore.nativeDestroy(handle)
            return null
        }

        val s = Session(handle, info[0], info[1], info[2] == 1)
        NativeCore.nativeStart(handle)
        // 进游戏就把声音开起来：不再等 ON_RESUME，避免「Activity 已经 RESUMED、
        // 观察者后注册」导致音频流永远没被创建的时序坑（表现就是有画面没声音）。
        NativeCore.nativeStartAudio(48000)
        NativeCore.nativeSetSpeed(handle, 100)
        currentRom = rom
        session = s
        return s
    }

    fun stateDir(rom: File): File = repo.stateDir(rom)

    fun pause() {
        session?.let { NativeCore.nativePause(it.handle) }
    }

    fun resume() {
        session?.let {
            NativeCore.nativeResume(it.handle, 48000)
            NativeCore.nativeStartAudio(48000)  // 幂等：已在跑就直接返回
        }
    }

    /** 退出游戏：先落盘电池存档再销毁。 */
    fun close() {
        session?.let {
            NativeCore.nativeFlushBattery(it.handle)
            NativeCore.nativeStop(it.handle)
            NativeCore.nativeDestroy(it.handle)
        }
        session = null
        currentRom = null
    }

    override fun onCleared() {
        close()
        super.onCleared()
    }
}
