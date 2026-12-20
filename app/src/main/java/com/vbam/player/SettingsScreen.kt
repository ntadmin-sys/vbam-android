package com.vbam.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    store: SettingsStore,
    onBack: () -> Unit,
) {
    val s = store.value

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
        ) {
            SectionTitle("画面")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("显示比例", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(4.dp))
                ScaleMode.entries.forEach { mode ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = s.scaleMode == mode,
                                role = Role.RadioButton,
                                onClick = { store.update { it.copy(scaleMode = mode) } },
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = s.scaleMode == mode,
                            onClick = null,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                mode.desc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            SwitchRow(
                title = "LCD 栅格滤镜",
                subtitle = "隔行压暗一点亮度，模拟掌机屏幕质感；关闭则是最锐利的纯净画面",
                checked = s.lcdFilter,
                onCheckedChange = { v -> store.update { it.copy(lcdFilter = v) } },
            )
            SwitchRow(
                title = "显示帧率",
                subtitle = "画面右上角显示当前实际帧率",
                checked = s.showFps,
                onCheckedChange = { v -> store.update { it.copy(showFps = v) } },
            )
            SwitchRow(
                title = "调试信息",
                subtitle = "在画面左上角叠加存档芯片/PC/写入追踪等诊断行（排障用）",
                checked = s.showDebug,
                onCheckedChange = { v -> store.update { it.copy(showDebug = v) } },
            )

            SectionTitle("声音")
            SliderRow(
                title = "音量",
                value = s.volume,
                range = 0f..1f,
                format = { "%.0f%%".format(it * 100) },
                onChange = { v -> store.update { it.copy(volume = v) } },
            )

            SectionTitle("运行")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("速度", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SPEED_OPTIONS.forEach { pct ->
                        FilterChip(
                            selected = s.speed == pct,
                            onClick = { store.update { it.copy(speed = pct) } },
                            label = { Text(if (pct == 0) "不限速" else "$pct%") },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
            SwitchRow(
                title = "真实时钟（RTC）",
                subtitle = "零售卡带没有时钟标记，关掉的话绿宝石这类游戏的时间事件会停",
                checked = s.rtc,
                onCheckedChange = { v -> store.update { it.copy(rtc = v) } },
            )

            SectionTitle("存档")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("存档类型", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(4.dp))
                SaveTypeOption.entries.forEach { opt ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = s.saveType == opt,
                                role = Role.RadioButton,
                                onClick = { store.update { it.copy(saveType = opt) } },
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = s.saveType == opt, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(opt.label, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                opt.desc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "改完要重新进入游戏才生效。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SectionTitle("GBA 联机（实验）")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("关闭", "主机", "加入").forEachIndexed { index, name ->
                        FilterChip(
                            selected = s.linkRole == index,
                            onClick = { store.update { it.copy(linkRole = index) } },
                            label = { Text(name) },
                        )
                    }
                }
                if (s.linkRole == 2) {
                    var ip by remember(s.linkHost) { mutableStateOf(s.linkHost) }
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = ip,
                        onValueChange = { ip = it },
                        singleLine = true,
                        label = { Text("主机 IP，如 192.168.1.20") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            store.update { it.copy(linkHost = ip.trim()) }
                        }) { Text("保存 IP") }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "两台设备连同一个 Wi-Fi，一台选「主机」、另一台选「加入」并填主机 IP，" +
                        "然后双方都重新进入游戏。需要同一款 ROM，且只对支持联机的 GBA 游戏有效" +
                        "（口袋妖怪火红叶绿/红蓝宝石、马力欧赛车等）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
            }

            SectionTitle("Game Boy 机型")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("自动", "GBC", "SGB", "GB").forEachIndexed { index, name ->
                        val value = listOf(0, 1, 2, 3)[index]
                        FilterChip(
                            selected = s.gbSystem == value,
                            onClick = { store.update { it.copy(gbSystem = value) } },
                            label = { Text(name) },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "只影响 GB/GBC 游戏。汉化卡带的机型标记常被改坏，自动识别会退成黑白 GB，" +
                        "出现配色或音调不对时手动指定 GBC。改完要重新进入游戏。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
            }

            SectionTitle("Game Boy 配色")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GB_PALETTE_NAMES.forEachIndexed { index, name ->
                        FilterChip(
                            selected = s.gbPalette == index,
                            onClick = { store.update { it.copy(gbPalette = index) } },
                            label = { Text(name) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            SectionTitle("操作")
            SwitchRow(
                title = "显示虚拟手柄",
                subtitle = "关掉后整屏都是游戏画面，接蓝牙手柄时用",
                checked = s.showGamepad,
                onCheckedChange = { v -> store.update { it.copy(showGamepad = v) } },
            )
            SliderRow(
                title = "手柄透明度",
                value = s.padAlpha,
                range = 0.12f..0.7f,
                format = { "%.0f%%".format(it * 100) },
                onChange = { v -> store.update { it.copy(padAlpha = v) } },
            )
            SliderRow(
                title = "手柄大小",
                value = s.padScale,
                range = 0.8f..1.4f,
                format = { "%.0f%%".format(it * 100) },
                onChange = { v -> store.update { it.copy(padScale = v) } },
            )

            SectionTitle("显示方向")
            SwitchRow(
                title = "进入游戏时自动横屏",
                subtitle = "游戏库保持竖屏；进入游戏自动转横屏，退出后恢复",
                checked = s.autoLandscape,
                onCheckedChange = { v -> store.update { it.copy(autoLandscape = v) } },
            )

            SectionTitle("关于")
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text(
                    "模拟核心 VBA-M 2.2.3（GPL-2.0），界面为 Android 原生重写，不含 wxWidgets / Qt。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SliderRow(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    format: (Float) -> String,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(
                format(value),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

/** 半透明底的小卡片，用来在每个区块里做分组。 */
@Composable
fun SectionCard(content: @Composable () -> Unit) {
    Surface(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
    ) {
        Box(Modifier.background(Color.Transparent)) { content() }
    }
}
