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

    /** 音频输出（AudioTrack 泵），跟会话同生共死 */
    val audio = AudioOutput(48000)

    /** 打开 ROM（同一份 ROM 重复调用直接复用）。 */
    fun open(rom: File, settings: PlayerSettings, cheats: List<Cheat>): Session? {
        session?.let { if (currentRom?.absolutePath == rom.absolutePath) return it }
        close()

        val handle = NativeCore.nativeCreate()
        val bios = File(rom.parentFile, "gba_bios.bin").takeIf { it.exists() }?.absolutePath ?: ""

        // 装载前先把前端设置交给核心：存档类型、RTC、音量、GB 调色板
        NativeCore.nativeSetSaveType(handle, settings.saveType.type, settings.saveType.flash)
        NativeCore.nativeSetRtc(handle, settings.rtc)
        NativeCore.nativeSetVolume(handle, settings.volume)
        NativeCore.nativeSetGbPalette(handle, settings.gbPalette)
        NativeCore.nativeSetGbSystem(handle, settings.gbSystem)
        NativeCore.nativeSetLink(handle, settings.linkRole, settings.linkHost, settings.linkPlayers)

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

        // 金手指：先清空核心里的旧列表，再把启用的码推下去
        NativeCore.nativeCheatsClear(handle)
        cheats.filter { it.enabled }.forEach {
            NativeCore.nativeCheatsAdd(handle, it.kind, it.code, it.desc)
        }

        NativeCore.nativeStart(handle)
        // 进游戏就把声音开起来，不等生命周期回调，免得时序上看运气
        audio.start()
        NativeCore.nativeSetSpeed(handle, settings.speed)
        currentRom = rom
        session = s
        return s
    }

    fun stateDir(rom: File): File = repo.stateDir(rom)

    fun batteryFile(rom: File): File = repo.batteryFile(rom)

    fun pause() {
        audio.stop()
        session?.let { NativeCore.nativePause(it.handle) }
    }

    fun resume() {
        session?.let {
            NativeCore.nativeResume(it.handle, 48000)
            audio.restartIfNeeded()
        }
    }

    /** 退出游戏：先落盘电池存档再销毁。 */
    fun close() {
        audio.stop()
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

