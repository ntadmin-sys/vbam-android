package com.vbam.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

/** 从一个 Context 往上找 Activity（LocalContext 可能被包装过）。 */
fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameScreen(
    rom: File,
    store: SettingsStore,
    onExit: () -> Unit,
) {
    val settings = store.value
    val vm: GameViewModel = viewModel()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    // 打开 ROM：ViewModel 里只做一次，旋转屏幕不会重开
    val session by produceState<Session?>(vm.session, rom) {
        value = vm.session ?: withContext(Dispatchers.IO) { vm.open(rom) }
    }

    val s = session
    if (s == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val pad = remember(s) { PadState(s.handle) }
    val stateDir = remember(rom) { vm.stateDir(rom) }

    var showMenu by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf("") }
    var fps by remember { mutableIntStateOf(0) }
    var audioRaw by remember { mutableStateOf("") }

    // 前后台：只暂停/恢复，不销毁；销毁发生在退出或 ViewModel 清理时
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, s) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> vm.pause()
                Lifecycle.Event.ON_RESUME -> vm.resume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            vm.resume()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            pad.releaseAll()
        }
    }

    // 进入游戏自动横屏，退出恢复；游戏库始终竖屏
    DisposableEffect(settings.autoLandscape) {
        val previous = activity?.requestedOrientation
        if (settings.autoLandscape) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        onDispose {
            activity?.requestedOrientation =
                previous ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    LaunchedEffect(settings.fastForward) {
        NativeCore.nativeSetSpeed(s.handle, if (settings.fastForward) 0 else 100)
    }

    LaunchedEffect(settings.showFps) {
        var last = NativeCore.nativeFrameSeq(s.handle)
        while (isActive) {
            delay(500)
            val now = NativeCore.nativeFrameSeq(s.handle)
            fps = ((now - last) * 2).toInt()
            last = now
        }
    }

    // 音频自检：每 0.5 秒问一次原生层「流开了没有、开了什么参数、队列里还有多少」
    LaunchedEffect(s.handle) {
        var retries = 0
        while (isActive) {
            audioRaw = NativeCore.nativeAudioStatus()
            // 开流失败就自己重试（有些机型首次开流会因设备被占用而失败）
            if (audioRaw.startsWith("err") && retries < 10) {
                retries++
                NativeCore.nativeStartAudio(48000)
            }
            delay(500)
        }
    }

    LaunchedEffect(toast) {
        if (toast.isNotEmpty()) {
            delay(1600)
            toast = ""
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                EmulatorView(ctx, s).apply {
                    scaleMode = settings.scaleMode
                    lcdFilter = settings.lcdFilter
                }
            },
            update = { view ->
                view.scaleMode = settings.scaleMode
                view.lcdFilter = settings.lcdFilter
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (settings.showGamepad) {
            GamepadOverlay(pad = pad, alpha = settings.padAlpha, scale = settings.padScale)
        }

        // 顶部工具条：一条半透明胶囊，只有图标
        Surface(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(top = 6.dp),
            shape = RoundedCornerShape(28.dp),
            color = Color(0x73000000),
        ) {
            Row(
                Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = {
                    vm.close()
                    onExit()
                }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回游戏库", tint = Color.White)
                }

                if (settings.showFps) {
                    Text(
                        "$fps FPS",
                        Modifier.padding(horizontal = 6.dp),
                        color = Color(0xFF7BD88F),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }

                IconButton(onClick = {
                    store.update { it.copy(fastForward = !it.fastForward) }
                }) {
                    Icon(
                        Icons.Filled.FastForward,
                        "快进",
                        tint = if (settings.fastForward) Color(0xFF7BD88F) else Color.White,
                    )
                }

                IconButton(onClick = { showSettings = true }) {
                    Icon(Icons.Filled.Settings, "设置", tint = Color.White)
                }

                IconButton(onClick = { showMenu = true }) {
                    Icon(Icons.Filled.Menu, "菜单", tint = Color.White)
                }
            }
        }

        // 音频角标：绿色＝流正常（采样率 / 队列毫秒），红色＝开流失败（带错误码）
        audioLabel(audioRaw)?.let { (label, tint) ->
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .padding(top = 6.dp, start = 8.dp),
                shape = RoundedCornerShape(10.dp),
                color = Color(0x73000000),
            ) {
                Text(
                    label,
                    Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    color = tint,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        if (toast.isNotEmpty()) {
            Surface(
                Modifier.align(Alignment.Center),
                shape = RoundedCornerShape(12.dp),
                color = Color(0xCC000000),
            ) {
                Text(
                    toast,
                    Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    color = Color.White,
                )
            }
        }
    }

    if (showMenu) {
        ModalBottomSheet(onDismissRequest = { showMenu = false }) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            ) {
                Text("即时存档", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                for (slot in 0..3) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("槽 $slot", Modifier.weight(1f))
                        OutlinedButton(onClick = {
                            NativeCore.nativeSaveState(s.handle, slot, stateDir.absolutePath)
                            toast = "已存入槽 $slot"
                        }) { Text("保存") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(onClick = {
                            val ok = NativeCore.nativeLoadState(s.handle, slot, stateDir.absolutePath)
                            toast = if (ok) "已读取槽 $slot" else "槽 $slot 是空的"
                        }) { Text("读取") }
                    }
                }

                HorizontalDivider(Modifier.padding(vertical = 12.dp))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("LCD 栅格滤镜", Modifier.weight(1f))
                    Switch(
                        checked = settings.lcdFilter,
                        onCheckedChange = { v -> store.update { it.copy(lcdFilter = v) } },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("显示虚拟手柄", Modifier.weight(1f))
                    Switch(
                        checked = settings.showGamepad,
                        onCheckedChange = { v -> store.update { it.copy(showGamepad = v) } },
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("快进（不限速）", Modifier.weight(1f))
                    Switch(
                        checked = settings.fastForward,
                        onCheckedChange = { v -> store.update { it.copy(fastForward = v) } },
                    )
                }

                HorizontalDivider(Modifier.padding(vertical = 12.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            showMenu = false
                            showSettings = true
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("更多设置") }

                    OutlinedButton(
                        onClick = {
                            NativeCore.nativeReset(s.handle)
                            toast = "已软复位"
                            showMenu = false
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("软复位") }
                }

                Spacer(Modifier.height(8.dp))

                Button(
                    onClick = {
                        vm.close()
                        showMenu = false
                        onExit()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("退出到游戏库") }
            }
        }
    }

    if (showSettings) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            SettingsScreen(store = store, onBack = { showSettings = false })
        }
    }
}

/** 把 "ok:<rate>:<queued>:<state>" / "err:<open>:<last>" 翻译成人看得懂的角标。 */
private fun audioLabel(raw: String): Pair<String, Color>? {
    if (raw.isBlank()) return null
    val p = raw.split(':')
    if (p.size < 3) return null
    return if (p[0] == "ok") {
        val rate = p[1].toIntOrNull() ?: 0
        val queued = p[2].toIntOrNull() ?: 0
        val ms = if (rate > 0) queued * 1000 / (rate * 4) else 0
        "A ${rate / 1000}k ${ms}ms" to Color(0xFF7BD88F)
    } else {
        "A ERR ${p[1]}/${p[2]}" to Color(0xFFFF7A7A)
    }
}
