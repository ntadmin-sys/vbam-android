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

data class PlayerSettings(
    val scaleMode: ScaleMode = ScaleMode.FIT,
    val lcdFilter: Boolean = false,
    val showFps: Boolean = false,
    val showGamepad: Boolean = true,
    val padAlpha: Float = 0.34f,
    val padScale: Float = 1f,
    val autoLandscape: Boolean = false,
    val fastForward: Boolean = false,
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
            .apply()
    }
}
