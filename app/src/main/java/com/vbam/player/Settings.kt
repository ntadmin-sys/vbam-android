package com.vbam.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 画面缩放方式。 */
enum class ScaleMode(val label: String, val desc: String) {
    FIT("适应屏幕", "保持 3:2 比例，多出的地方留黑边，画面不变形"),
    INTEGER("整数倍缩放", "像素点对点放大 1x/2x/3x，画面最锐利，边上留黑"),
    STRETCH("拉伸铺满", "填满整个屏幕，画面会被拉长，一般不建议"),
}

/** 存档类型。核心枚举：0 AUTO / 1 EEPROM / 2 SRAM / 3 FLASH / 4 EEPROM+SENSOR / 5 NONE。 */
enum class SaveTypeOption(val label: String, val type: Int, val flash: Int, val desc: String) {
    AUTO("自动识别", -1, 0, "先按 ROM 里的标记串判断，认不出来当 FLASH 处理，绝大多数游戏选这个"),
    FLASH128("FLASH 128K", 3, 131072, "1Mbit 闪存，绿宝石 / 火红 / 叶绿这类大卡带"),
    FLASH64("FLASH 64K", 3, 65536, "512Kbit 闪存，早期卡带"),
    SRAM("SRAM 32K", 2, 0, "电池供电的静态内存"),
    EEPROM("EEPROM 512B", 1, 0, "小容量串行存储，赛车、体育类游戏常见"),
    NONE("无存档", 5, 0, "明确不给存档芯片，个别改版卡带需要"),
}

/** 速度档位（0 = 不限速）。 */
val SPEED_OPTIONS = listOf(25, 50, 75, 100, 150, 200, 0)

/** GB 四色调色板名称，索引与 C++ 侧 kGbPalettes 一致。 */
val GB_PALETTE_NAMES = listOf("经典绿", "灰阶", "高对比黑白", "琥珀")

data class PlayerSettings(
    val scaleMode: ScaleMode = ScaleMode.FIT,
    val lcdFilter: Boolean = false,
    val showFps: Boolean = false,
    val showGamepad: Boolean = true,
    val padAlpha: Float = 0.34f,
    val padScale: Float = 1f,
    val autoLandscape: Boolean = false,
    val fastForward: Boolean = false,
    val volume: Float = 0.85f,
    val showDebug: Boolean = false,
    val speed: Int = 100,
    val saveType: SaveTypeOption = SaveTypeOption.AUTO,
    val gbPalette: Int = 0,
    val gbSystem: Int = 0,
    // GBA 联机（实验）：0 关 / 1 主机 / 2 加入
    val linkRole: Int = 0,
    val linkHost: String = "",
    val linkPlayers: Int = 2,
    val rtc: Boolean = true,
)

/** 全局设置，落在 SharedPreferences 里，Compose 直接观察。 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("vbam", Context.MODE_PRIVATE)

    var value by mutableStateOf(load())
        private set

    fun update(block: (PlayerSettings) -> PlayerSettings) {
        val next = block(value)
        value = next
        save(next)
    }

    private fun load(): PlayerSettings {
        val d = PlayerSettings()
        return PlayerSettings(
            scaleMode = runCatching {
                ScaleMode.valueOf(prefs.getString("scaleMode", d.scaleMode.name)!!)
            }.getOrDefault(d.scaleMode),
            lcdFilter = prefs.getBoolean("lcdFilter", d.lcdFilter),
            showFps = prefs.getBoolean("showFps", d.showFps),
            showGamepad = prefs.getBoolean("showGamepad", d.showGamepad),
            padAlpha = prefs.getFloat("padAlpha", d.padAlpha),
            padScale = prefs.getFloat("padScale", d.padScale),
            autoLandscape = prefs.getBoolean("autoLandscape", d.autoLandscape),
            fastForward = prefs.getBoolean("fastForward", false),
            volume = prefs.getFloat("volume", d.volume),
            showDebug = prefs.getBoolean("showDebug", d.showDebug),
            speed = prefs.getInt("speed", d.speed),
            saveType = runCatching {
                SaveTypeOption.valueOf(prefs.getString("saveType", d.saveType.name)!!)
            }.getOrDefault(d.saveType),
            gbPalette = prefs.getInt("gbPalette", d.gbPalette),
            gbSystem = prefs.getInt("gbSystem", d.gbSystem),
            linkRole = prefs.getInt("linkRole", d.linkRole),
            linkHost = prefs.getString("linkHost", d.linkHost) ?: d.linkHost,
            linkPlayers = prefs.getInt("linkPlayers", d.linkPlayers),
            rtc = prefs.getBoolean("rtc", d.rtc),
        )
    }

    private fun save(s: PlayerSettings) {
        prefs.edit()
            .putString("scaleMode", s.scaleMode.name)
            .putBoolean("lcdFilter", s.lcdFilter)
            .putBoolean("showFps", s.showFps)
            .putBoolean("showGamepad", s.showGamepad)
            .putFloat("padAlpha", s.padAlpha)
            .putFloat("padScale", s.padScale)
            .putBoolean("autoLandscape", s.autoLandscape)
            .putBoolean("fastForward", s.fastForward)
            .putFloat("volume", s.volume)
            .putBoolean("showDebug", s.showDebug)
            .putInt("speed", s.speed)
            .putString("saveType", s.saveType.name)
            .putInt("gbPalette", s.gbPalette)
            .putInt("gbSystem", s.gbSystem)
            .putInt("linkRole", s.linkRole)
            .putString("linkHost", s.linkHost)
            .putInt("linkPlayers", s.linkPlayers)
            .putBoolean("rtc", s.rtc)
            .apply()
    }
}
