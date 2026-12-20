package com.vbam.player

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.focusable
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
import java.nio.ByteBuffer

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
    val cheats = remember(context) { CheatStore(context) }

    val session by produceState<Session?>(vm.session, rom) {
        val st = store.value
        value = vm.session ?: withContext(Dispatchers.IO) {
            vm.open(rom, st, cheats.cheats.toList())
        }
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
    var showCheats by remember { mutableStateOf(false) }
    var saveDiag by remember { mutableStateOf<String?>(null) }
    var confirmWipe by remember { mutableStateOf(false) }
    var diagRaw by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }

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

    // 只有在用户明确勾了「锁定横屏」时才强制横屏，否则完全跟随系统旋转（竖屏有独立布局）
    DisposableEffect(settings.autoLandscape) {
        val previous = activity?.requestedOrientation
        activity?.requestedOrientation = if (settings.autoLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        onDispose {
            activity?.requestedOrientation =
                previous ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // 速度：快进开关优先，否则用设置里的档位
    LaunchedEffect(settings.fastForward, settings.speed) {
        NativeCore.nativeSetSpeed(s.handle, if (settings.fastForward) 0 else settings.speed)
    }

    LaunchedEffect(settings.volume) {
        NativeCore.nativeSetVolume(s.handle, settings.volume)
    }

    LaunchedEffect(settings.gbPalette) {
        NativeCore.nativeSetGbPalette(s.handle, settings.gbPalette)
    }

    // 物理手柄/键盘：把焦点拿到画面上，按键直接翻成 PAD 掩码
    LaunchedEffect(s.handle) { runCatching { focus.requestFocus() } }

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
        while (isActive) {
            val peak = NativeCore.nativeTakePeak()
            val queued = NativeCore.nativeAudioQueued()
            val ready = NativeCore.nativeCoreAudioReady()
            audioRaw = "${if (vm.audio.isRunning) "on" else "off"}:$queued:$peak:$ready"
            // 泵没跑起来就再试（比如 AudioTrack 初始化被系统拒了一次）
            if (!vm.audio.isRunning) vm.audio.restartIfNeeded()
            delay(400)
        }
    }

    // 调试行：存档芯片类型 / flash 尺寸 / flashState / 当前 PC / 帧计数 / 音频调用次数
    LaunchedEffect(s.handle, settings.showDebug) {
        while (isActive) {
            diagRaw = if (settings.showDebug) NativeCore.nativeDiagLine(s.handle) else ""
            delay(500)
        }
    }

    LaunchedEffect(toast) {
        if (toast.isNotEmpty()) {
            delay(1600)
            toast = ""
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .focusable()
            .onKeyEvent { ev -> handlePadKey(ev.type, ev.key, pad) },
    ) {
        // 竖屏：画面独占上半部分，手柄落在下半部分，两者不重叠
        val portrait = maxWidth < maxHeight
        val emulatorView = @Composable { m: Modifier ->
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
                modifier = m,
            )
        }

        if (portrait && settings.showGamepad) {
            Column(Modifier.fillMaxSize()) {
                emulatorView(Modifier.fillMaxWidth().weight(1f))
                GamepadPanel(
                    pad = pad,
                    alpha = settings.padAlpha,
                    scale = settings.padScale,
                )
            }
        } else {
            emulatorView(Modifier.fillMaxSize())
            if (settings.showGamepad) {
                GamepadOverlay(pad = pad, alpha = settings.padAlpha, scale = settings.padScale)
            }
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
                    pad.close()      // 先停按键写入，再销毁引擎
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

        // 音频角标：绿色＝输出在跑（队列毫秒 / 核心样本峰值），红色＝输出没起来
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

        // 调试行：贴在音频角标下面一行，方便截图定位「游戏卡在哪」
        if (diagRaw.isNotEmpty()) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .padding(top = 34.dp, start = 8.dp),
                shape = RoundedCornerShape(8.dp),
                color = Color(0x73000000),
            ) {
                Text(
                    diagRaw,
                    Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                    color = Color(0xFF9AD7FF),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                )
            }
        }

        if (showCheats) {
            CheatsDialog(store = cheats, onDismiss = { showCheats = false })
        }

        if (confirmWipe) {
            AlertDialog(
                onDismissRequest = { confirmWipe = false },
                confirmButton = {
                    TextButton(onClick = {
                        confirmWipe = false
                        runCatching { vm.batteryFile(rom).delete() }
                        NativeCore.nativeFormatBattery(s.handle)
                    }) { Text("删除") }
                },
                dismissButton = { TextButton(onClick = { confirmWipe = false }) { Text("取消") } },
                title = { Text("格式化存档芯片") },
                text = { Text("删除 .sav 并把存档芯片恢复成擦除态 0xFF（等价于插上一张全新卡带），然后需要退出游戏重新进入。") },
            )
        }

        saveDiag?.let { text ->
            AlertDialog(
                onDismissRequest = { saveDiag = null },
                confirmButton = { TextButton(onClick = { saveDiag = null }) { Text("知道了") } },
                title = { Text("存档诊断") },
                text = {
                    Text(
                        text,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
            )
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
                for (slot in 0..9) {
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
                    Text("锁定横屏", Modifier.weight(1f))
                    Switch(
                        checked = settings.autoLandscape,
                        onCheckedChange = { v -> store.update { it.copy(autoLandscape = v) } },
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

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("金手指", Modifier.weight(1f))
                    OutlinedButton(onClick = { showCheats = true }) {
                        Text("${cheats.cheats.count { it.enabled }}/${cheats.cheats.size}")
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("存档诊断", Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        saveDiag = NativeCore.nativeSaveDiag(s.handle)
                    }) { Text("查看") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("格式化存档芯片", Modifier.weight(1f))
                    OutlinedButton(onClick = { confirmWipe = true }) { Text("清空") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("截图", Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        toast = saveScreenshot(context, s)?.let { "已保存到相册：$it" } ?: "截图失败"
                    }) { Text("保存到相册") }
                }

                // 音频自检：直接往环形缓冲塞 1 秒 1kHz 正弦，绕开模拟器核心
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("音频自检", Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        vm.audio.restartIfNeeded()
                        NativeCore.nativePlayTestTone(900)
                        toast = if (vm.audio.isRunning) "播放测试音…" else "音频输出没启动"
                    }) { Text("响一声") }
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

/**
 * 音频角标：`on:<queuedBytes>:<peak>` → 绿字「A 12ms ♪2048」。
 * 队列毫秒数说明还有多少音频没播；♪ 后面的数字是核心这段时间写进来的最大采样绝对值，
 * 一直显示 ♪0 就说明核心没在出声（跟播放通路无关）。
 */
private fun audioLabel(raw: String): Pair<String, Color>? {
    if (raw.isBlank()) return null
    val p = raw.split(':')
    if (p.size < 3) return null
    val queued = p[1].toIntOrNull() ?: 0
    val peak = p[2].toIntOrNull() ?: 0
    val ready = p.getOrNull(3)?.toIntOrNull() ?: 1
    val ms = queued * 1000 / (48000 * 4)
    // D1 = 核心声音驱动已就位，D0 = 核心走空驱动（必然静音），先查这个再看 ♪
    return if (p[0] == "on") {
        "A ${ms}ms ♪$peak D$ready" to if (ready == 1) Color(0xFF7BD88F) else Color(0xFFFF7A7A)
    } else {
        "A OFF ♪$peak D$ready" to Color(0xFFFF7A7A)
    }
}

/** 物理手柄 / 键盘：只处理按下与抬起，其余事件放行。 */
private fun handlePadKey(type: KeyEventType, key: Key, pad: PadState): Boolean {
    if (type != KeyEventType.KeyDown && type != KeyEventType.KeyUp) return false
    val down = type == KeyEventType.KeyDown
    val bit = when (key) {
        Key.DirectionUp -> GameKeys.UP
        Key.DirectionDown -> GameKeys.DOWN
        Key.DirectionLeft -> GameKeys.LEFT
        Key.DirectionRight -> GameKeys.RIGHT
        Key.ButtonA, Key.X -> GameKeys.A
        Key.ButtonB, Key.Y -> GameKeys.B
        Key.ButtonL1, Key.ButtonL2 -> GameKeys.L
        Key.ButtonR1, Key.ButtonR2 -> GameKeys.R
        Key.ButtonSelect -> GameKeys.SELECT
        Key.ButtonStart, Key.Enter -> GameKeys.START
        else -> return false
    }
    pad.press(bit, down)
    return true
}

/** 把当前帧存成 PNG 放进系统相册（Pictures/VBAM）。 */
private fun saveScreenshot(context: Context, s: Session): String? {
    val w = s.width
    val h = s.height
    val buf = ByteBuffer.allocateDirect(w * h * 4)
    if (!NativeCore.nativeCopyFrame(s.handle, buf, w * 4)) return null
    buf.position(0)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bmp.copyPixelsFromBuffer(buf)

    val name = "vbam-${System.currentTimeMillis()}.png"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/VBAM")
        }
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    bmp.recycle()
    return name
}
