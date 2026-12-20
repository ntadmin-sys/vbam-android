package com.vbam.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameScreen(
    rom: File,
    repo: RomRepository,
    onExit: () -> Unit,
) {
    val session by produceState<Session?>(null, rom) {
        val handle = NativeCore.nativeCreate()
        val info = NativeCore.nativeLoad(
            handle,
            rom.absolutePath,
            repo.batteryFile(rom).absolutePath,
            File(rom.parentFile, "gba_bios.bin").takeIf { it.exists() }?.absolutePath ?: "",
        )
        value = if (info == null) {
            NativeCore.nativeDestroy(handle)
            null
        } else {
            Session(handle, info[0], info[1], info[2] == 1)
        }
    }

    val s = session
    if (s == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val pad = remember(s) { PadState(s.handle) }
    var showMenu by remember { mutableStateOf(false) }
    var fastForward by remember { mutableStateOf(false) }
    var lcd by remember { mutableStateOf(false) }
    val stateDir = remember(rom) { repo.stateDir(rom) }
    var toast by remember { mutableStateOf("") }

    DisposableEffect(s) {
        NativeCore.nativeStart(s.handle)
        onDispose {
            NativeCore.nativeStop(s.handle)
            NativeCore.nativeDestroy(s.handle)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx -> EmulatorView(ctx, s) },
            modifier = Modifier.fillMaxSize(),
        )

        GamepadOverlay(pad)

        // 顶部：返回、快进、菜单
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(onClick = {
                NativeCore.nativeFlushBattery(s.handle)
                onExit()
            }) { Icon(Icons.Filled.ArrowBack, "返回") }

            Spacer(Modifier.weight(1f))

            FilledTonalIconButton(onClick = {
                fastForward = !fastForward
                NativeCore.nativeSetSpeed(s.handle, if (fastForward) 0 else 100)
            }) { Icon(Icons.Filled.FastForward, "快进") }

            FilledTonalIconButton(onClick = { showMenu = true }) {
                Icon(Icons.Filled.Menu, "菜单")
            }
        }

        if (toast.isNotEmpty()) {
            Text(
                toast,
                Modifier.align(Alignment.Center).background(Color(0xCC000000)).padding(12.dp),
                color = Color.White,
            )
        }
    }

    if (showMenu) {
        ModalBottomSheet(onDismissRequest = { showMenu = false }) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("存档槽（即时存档）", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (slot in 0..3) {
                        OutlinedButton(onClick = {
                            NativeCore.nativeSaveState(s.handle, slot, stateDir.absolutePath)
                            toast = "已保存到槽 $slot"
                        }) { Text("存 $slot") }
                        OutlinedButton(onClick = {
                            val ok = NativeCore.nativeLoadState(s.handle, slot, stateDir.absolutePath)
                            toast = if (ok) "已读取槽 $slot" else "槽 $slot 是空的"
                        }) { Text("读 $slot") }
                    }
                }

                HorizontalDivider()

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("LCD 栅格滤镜", Modifier.weight(1f))
                    Switch(checked = lcd, onCheckedChange = { lcd = it })
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("快进（不限速）", Modifier.weight(1f))
                    Switch(checked = fastForward, onCheckedChange = {
                        fastForward = it
                        NativeCore.nativeSetSpeed(s.handle, if (it) 0 else 100)
                    })
                }

                HorizontalDivider()

                OutlinedButton(onClick = {
                    NativeCore.nativeReset(s.handle)
                    showMenu = false
                }) { Text("软复位") }

                Button(onClick = {
                    NativeCore.nativeFlushBattery(s.handle)
                    showMenu = false
                    onExit()
                }) { Text("退出到游戏列表") }

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
