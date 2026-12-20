# VBA-M 安卓原生重写：扔掉 wxWidgets / Qt，用 Kotlin Compose 做界面

## 一句话结论

不需要重写模拟器。VBA-M 的核心早就和界面解耦了——`src/core` 只通过三个接口跟外界打交道（`EmulatorHost` / `Emulator` / `SoundDriver`），wxWidgets 和 Qt 只是它的两个"外壳"。把这层外壳整个删掉，补上约 300 行 C++ 主机层 + 一套 Compose 界面就行。

实测数据（本机 x86_64 Release，`strip --strip-unneeded`）：

| 项目 | 体积 |
|---|---|
| 官方 nightly APK（wxQt 移植） | **374 MB** |
| 本方案的核心共享库 `libvbamcore.so` | **2.0 MB** |
| 预估成品 APK（核心 + Compose UI + 资源） | **8–12 MB** |

体积差 30 倍，差别全在"要不要把一套桌面 GUI 框架塞进手机"。

---

## 1. 官方安卓包为什么 374 MB

官方 2026-08 起的安卓支持是这么来的：把 wxWidgets 用 **Qt 后端**编译（wxQt），再借 Qt 的安卓支持打成 APK。于是 APK 里同时躺着 Qt Core/Gui/Widgets、wxQt、整套桌面菜单与对话框——等于把一个 PC 版程序原封不动装进手机，还带着鼠标式的交互。

这条路对上游最省事，但对手机是最贵的：体积大、触屏没适配、启动慢。

## 2. 核心的分层比想象的干净

```
src/core/base/system.h
├── class Emulator        // 一台被模拟的主机（GBA / GB 各一个子类）
└── class EmulatorHost    // 前端要实现的东西：画面、按键、声音、传感器、日志
src/core/base/sound_driver.h
└── class SoundDriver     // 6 个虚函数：init/pause/reset/resume/write/setThrottle
```

`EmulatorHost` 全部方法都有空实现，前端只覆写需要的几个：

| 回调 | 我们的实现 |
|---|---|
| `DrawScreen()` | 把 `g_pix` 拷成紧凑 RGBA8888，帧序号 +1 |
| `ReadJoypad()` | 返回原子变量里的按键掩码（UI 直接写） |
| `SoundInit()` | 返回一个往环形缓冲写 16bit 立体声的 `SoundDriver` |
| `Frame()` | 帧计数，GB 核心靠它判断一帧结束 |
| `Log / Message / SetTitle` | 转 `__android_log_print` |
| `GetSensorX/Y/Z`、`CartridgeRumble` | 骨架先留空（倾斜卡带/震动留了接口） |

前端还要替核心提供几个全局：`systemColorDepth`、`systemRedShift/GreenShift/BlueShift`、`systemColorMap32[]`、`systemGbPalette[]`、`emulating`、`coreOptions`，以及 `CurrentGBA()` / `CurrentGB()` 两个取实例的函数。这些原来在 `src/wx` 和 `src/sdl` 里，现在都在 `native/engine.cpp`。

## 3. 关键取舍：编成 `__LIBRETRO__` 配置

核心有两套编译配置：

- **桌面配置（wx 用）**：文件层走 `fex`（支持直接读 .zip/.7z/.rar 里的 ROM），要拉进 7z 解码器 + unrar，还要 bzip2。
- **libretro 配置（`-D__LIBRETRO__`）**：文件层是裸 `fopen`，存档状态走内存缓冲，没有压缩包直读。

安卓上压缩包在 Kotlin 侧解就行，所以选后者：**省掉 7z/unrar/fex，也不用给 NDK 找 bzip2**。代价只有一个——ROM 必须是已解压的文件，而这一层本来就应该由 App 负责。

### 踩过的坑：像素缓冲的行跨度是随配置变的

`g_pix` 不是 `宽×高×4` 的紧凑图，它的行跨度取决于颜色深度**和**编译配置：

| 配置 | GBA | GB（32bpp） |
|---|---|---|
| 非 libretro | 跨度 241 像素，第 0 行是空行 | 跨度 161 像素，第 0 行空 |
| `__LIBRETRO__` | **跨度 240，无空行** | **跨度 160，无空行** |

一开始按桌面的 241/161 去读，画面被切成错位的马赛克；改对了之后文字立刻清晰（见 `docs/verify-gb.png`）。这一段写在 `native/host.cpp` 的 `DrawScreen()` 注释里，不要再改回去。

## 4. 工程结构

```
vbam-android/
├── native/                     # 与 Android 无关的纯 C++
│   ├── CMakeLists.txt          # 核心源文件清单 + 三个 target（core / host / jni）
│   ├── host.h / host.cpp       # EmulatorHost 实现 + 音频环形缓冲 + 帧缓冲
│   ├── engine.h / engine.cpp   # 装载 ROM、跑帧线程、电池存档、即时存档、全局量
│   ├── android_audio.cpp       # AAudio 低延迟输出（回调线程从环形缓冲取数）
│   ├── jni_bridge.cpp          # 16 个 JNI 函数，Kotlin 只认这一层
│   └── cli_main.cpp            # 桌面自测程序，不开安卓也能验证核心出图
├── app/src/main/java/com/vbam/player/
│   ├── NativeCore.kt           # external fun 声明 + 按键位常量
│   ├── MainActivity.kt         # Compose 入口，游戏库 / 游戏界面切换
│   ├── LibraryScreen.kt        # SAF 选目录、列 ROM、点开即导入
│   ├── RomRepository.kt        # SAF → 私有目录实体化、.sav 与存档槽路径
│   ├── GameScreen.kt           # 画面 + 虚拟手柄 + 底部菜单（读档/存档/快进/滤镜）
│   ├── EmulatorView.kt         # GLSurfaceView + GLES3 纹理直传渲染
│   └── Controls.kt             # 半透明虚拟手柄，按下即写 C++，不走重组
└── docs/verify-*.png           # 自测出的画面
```

## 5. 界面设计（原生部分）

### 0.3 修复记录

真机截图显示：画面只占右上角一小块，而 Compose 手柄铺满全屏——两套坐标系对不上。
根因是 `GLSurfaceView` 的独立 Surface 在 Compose 里尺寸/位置没对齐窗口。

- 渲染层改为**普通 View + Bitmap 直绘**（`Canvas.drawBitmap`，关闭双线性），彻底没有独立 Surface，坐标即 Compose 坐标
- 缩放按目标矩形算，`FIT` 等比、`INTEGER` 整数倍、`STRETCH` 铺满，三者都在 View 内居中
- 去掉清单里的 `configChanges`：旋转时 Activity 正常重建，界面尺寸重新测量
- 模拟器句柄移到 `GameViewModel`：旋转/重建不丢游戏进度；前后台只 `pause/resume`，退出才销毁
- `rememberSaveable` 记住当前打开的 ROM，重建后仍停在同一款游戏

### 0.2 修复记录

初版装到真机上暴露了四个问题，都已修：

| 现象 | 原因 | 修法 |
|---|---|---|
| 画面被拉长 | 顶点着色器声明了 `uAspect`/`uFit` 但**从未使用**，四边形永远铺满 surface | 着色器改为 `gl_Position = vec4(aPos * uScale, ...)`，CPU 端按 3:2 算缩放，新增 适应/整数倍/拉伸 三档 |
| 一打开就横屏 | 清单里写死 `screenOrientation="sensorLandscape"` | 删掉该属性：游戏库竖屏，进游戏按设置自动转横屏，退出恢复 |
| 没有设置菜单 | 只有游戏内一个底部弹窗 | 新增独立设置页（画面/操作/方向/关于），顶栏与游戏内都能进，SharedPreferences 持久化 |
| 布局混乱 | 手柄 L/R 行与顶部按钮抢同一块区域，且没处理系统栏内边距 | 手柄拆成五个互不重叠的区，L/R 下移 44dp 让位；统一 `WindowInsets.safeDrawing`；顶栏改半透明胶囊 |



- **游戏库**：`OpenDocumentTree` 选一个目录（持久授权），递归 4 层扫 `.gba/.gb/.gbc`，点开时拷进 `files/roms/`（核心只认真实路径），同名同大小跳过。
- **游戏画面**：`GLSurfaceView`(GLES3) + `AndroidView`，每帧只在 `nativeFrameSeq` 变化时传一次纹理，着色器做整数倍/等比留边和可选的 LCD 栅格。
- **虚拟手柄**：Compose 画的半透明按键，`pointerInput` 的 `awaitFirstDown / waitForUpOrCancellation` 直接读写 C++ 的按键掩码，不经过状态重组，不会掉帧。
- **底部菜单**：4 个即时存档槽（存/读）、软复位、快进（`speed=0` 即不限速）、LCD 滤镜、退出前落盘电池存档。
- **音频**：AAudio 低延迟流，48 kHz 立体声，回调里从无锁环形缓冲取，没有数据就补静音（不卡画面）。

## 6. 桌面自测（已通过）

```bash
cd native
cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release \
      -DVBAM_SRC=/path/to/visualboyadvance-m
cmake --build build -j
./build/vbamcli roms/mooneye-test.gb 90 out.ppm     # GB
./build/vbamcli roms/any.gba 30 out.ppm             # GBA
```

输出会打印 `rom ok: 240x160 GBA` 和帧数，并把第 N 帧写成 PPM，可以直接看画面。本次验证：

- GB：mooneye 测试 ROM，`Registers A: AC F: B0 ...` 文字完整清晰 → `docs/verify-gb.png`
- GBA：手写的 240×160 测试 ROM（mode 3 全屏红），采样 `(248,0,0)` 正确 → `docs/verify-gba.png`

## 7. 安卓构建

```bash
# 需要 JDK 17、Android SDK 35、NDK r26+（Android Studio 自带；wrapper 已附，Gradle 8.9）
git clone --recursive https://github.com/<你的账号>/vbam-android.git
cd vbam-android
./gradlew :app:assembleDebug
```

`gradle.properties` 里的 `vbamSrc=third_party/visualboyadvance-m` 指向 submodule 形式的 VBA-M 源码，Gradle 会把它作为 `-DVBAM_SRC` 传给 CMake。只打 `arm64-v8a` + `armeabi-v7a`，`minSdk 26`（AAudio 下限）。

## 8. 还没做的部分（按优先级）

1. **真机跑一版**：目前只验证了核心 + 主机层（桌面），Kotlin 层尚未在本机编译（这台机器没有 Android SDK/NDK）。首轮编译预计要修几处 Compose/GL 的小问题。
2. **色彩校正参数**：核心已带 `filters_agb`（就是 2.2.3 新加的色彩校正），把 `gbafilter_set_params(dccp, darken, variant)` 接到设置界面即可，这是官方 2.2.3 的招牌特性。
3. **电池存档回写 SAF**：现在写 App 私有目录，想跟 ROM 放一起需要 `DocumentsContract` 直写。
4. **金手指 / 调试器**：核心有 `gbaCheats`，接一个列表 UI 就行；调试器被 `NO_DEBUGGER` 关了，要用得单独开并补 console。
5. **存档缩略图、多倍速档位、蓝牙手柄映射、传感器（倾斜卡带）**。

## 9. 体积账（为什么能压到 1/30）

| 组成 | 官方 wxQt | 本方案 |
|---|---|---|
| Qt Core/Gui/Widgets + wxQt | ~350 MB | 0 |
| wxWidgets 桌面资源/翻译 | 若干 MB | 0（语言资源可选） |
| 模拟核心 | 2 MB 左右 | 2.0 MB |
| 7z / unrar / fex | 有 | 0（解压交给 App） |
| UI | 桌面菜单 | Compose ≈ 4–6 MB（含运行时） |

---

## 仓库与构建

```
vbam-android/
├── app/                        Android 前端（Kotlin + Compose）
├── native/                     C++ 主机层与 JNI（本仓库原创部分）
├── docs/                       自测截图
├── third_party/
│   └── visualboyadvance-m/     submodule，指向上游模拟器核心
├── LICENSE                     GPL-2.0
└── README.md
```

```bash
# 克隆（必须带 --recursive，否则拿不到核心源码）
git clone --recursive https://github.com/<账号>/vbam-android.git

# 桌面自测：不依赖 Android SDK/NDK，验证核心与主机层
cmake -S native -B native/build -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build native/build -j
./native/build/vbamcli rom.gba 60 frame.ppm    # 跑 60 帧并导出 PPM
```

`native/CMakeLists.txt` 默认就把 `third_party/visualboyadvance-m` 当 `VBAM_SRC`，无需额外参数；要用自己的 VBA-M 版本，加 `-DVBAM_SRC=/path/to/vba-m` 即可。

核心锁定在 submodule 记录的提交上，升级只需 `git submodule update --remote` 后重新编译。

## 许可与出处

- 模拟器核心来自 [visualboyadvance-m/visualboyadvance-m](https://github.com/visualboyadvance-m/visualboyadvance-m)，**GPL-2.0**。
- 本仓库的 C++ 主机层、JNI 桥、Kotlin/Compose 界面为原创，同样以 **GPL-2.0** 发布——链接 GPL 核心的衍生作品必须如此。
- 分发 APK 时须同时提供对应源码（本仓库即可满足）。
- ROM 不在许可范围内：使用者需自备合法持有的游戏备份，仓库不附带任何商业 ROM。

## 0.5：有声排查

0.4 在真机上「有画面没声音」。为了不靠猜，这一版把音频链路做成可观测的，并顺手掐掉两个最可能的坑：

- **开声时机**：以前只有 `ON_RESUME` 才创建音频流，Activity 已经 RESUMED 之后才注册观察者时这条流永远不会被创建。现在 `open()` 成功就立刻开流，`resume()` 再兜一次（幂等）。
- **开流兜底**：依次尝试「低延迟 48k → 普通 48k → 普通 44.1k」三种参数，`requestStart` 之后还会等状态迁移，只有真的进到 STARTED 才算成功；失败在界面上重试最多 10 次。
- **界面角标**：左上角常驻 `A 48k 12ms` 这种绿字，表示流正常、采样率、环形缓冲里还压着多少毫秒；红字 `A ERR <openResult>/<lastError>` 表示开流失败并带 AAudio 错误码。
- **核心侧自证**：`native/host.h` 加了 `AudioStats`，桌面自测程序会打印 `audio: calls/bytes/peak`。用 GB 测试 ROM 实测 `peak=4535`、每帧约 3168 字节，说明「核心→驱动→环形缓冲」这条链路本身是通的，无声问题只可能在安卓输出端。

所以：如果装 0.5 后角标是绿色但仍然听不到，说明问题在 AAudio/系统音量链路；如果是红色，错误码直接告诉我们卡在哪一步。

## 0.6：换掉 AAudio、补竖屏

0.5 的角标没解决问题，说明「开流成功」并不等于「真有声音」。这一版不再跟 AAudio 纠缠：

- **音频输出改用 AudioTrack**（`app/.../AudioOutput.kt`）：自建泵线程，从原生环形缓冲 `nativeReadAudio()` 取 16bit 立体声，阻塞写进 `AudioTrack(MODE_STREAM)`，`USAGE_MEDIA / CONTENT_TYPE_MUSIC`，线程优先级 `URGENT_AUDIO`。Android 10 的 AAudio 本来就是这层的封装，去掉中间层后行为可预期（0.3 的空指针崩溃也一并绕开）。
- **两条自检线索**：左上角角标 `A 12ms ♪2048` —— 前面是还没播完的队列毫秒数，`♪` 后是核心这 0.4 秒内写进来的最大采样绝对值；`♪0` 就说明核心没出声，跟播放通路无关。菜单里还有「音频自检 → 响一声」，直接往环形缓冲塞 1 秒 1kHz 正弦，完全绕开模拟器核心，能立刻区分「输出坏了」还是「核心静音」。
- **竖屏布局**：以前默认强制横屏（`autoLandscape` 默认 true），所以永远见不到竖屏。现在默认跟随系统旋转，横屏锁定变成菜单里的开关；竖屏时画面在上、手柄在下方独立面板（`GamepadPanel`），不再浮在像素上，L/R、十字、SELECT/START、AB 各占一层。

## 0.7：竖屏手柄微调

SELECT / START 从「夹在十字键和 AB 中间竖着堆」改成「上移一层、横着并排」，用宽胶囊键（`PadKeyWide`，宽高分开控制，按 `padScale` 缩放）。竖屏面板从上到下变成：L/R 一行 → SELECT+START 横排 → 十字键 / A B 一行，各层不会互相挤。

## 0.8：音频延迟收敛

真机截图里角标是 `A 942ms ♪11189` —— `♪11189` 说明核心在正常出样本，问题在输出端：AudioTrack 内部缓冲用了 `minBuf*2`，环形缓冲又完全不设上限，两条缓冲各堆各的，谁都不收敛。改法：

- **有界抖动缓冲**：泵线程每轮先看队列，超过 120ms 就把多余的旧样本直接丢掉（`AudioRing::skip`，按 4 字节立体声帧对齐），把延迟钉在 ~60ms。
- **缩短管道**：AudioTrack 缓冲从 `minBuf*2` 改成 `minBuf`（上限 200ms），建好后再 `setBufferSizeInFrames(chunk*3)` 压到约 60ms；每次只搬 20ms，不再一口气塞 120ms；启用 `PERFORMANCE_MODE_LOW_LATENCY`。
- 起播时先 `trimQueue()`，不会一上来就带着几百毫秒旧音频。

角标里的 `A <n>ms` 就是当下的积压量，正常应该稳定在 60–120ms 之间。

## 0.9：修「打开游戏闪退」的野指针

tombstone 落在 `Emulator::systemGetClock()+8 ← GBA::CPUReset()+17940 ← Engine::loadRom() ← nativeLoad`，`fault addr` 是一串明显的垃圾值，典型的 use-after-free。

根因：核心里的 `GBA`/`GB` 是进程级静态单例（`CurrentGBA()` 里的 `static GBA*`），构造时缓存了 `&engine->host()`。而 `Host` 原本是 `Engine` 的**普通成员**——退出游戏、`Engine` 析构之后这块内存被释放，静态单例仍拿着旧地址；下次打开 ROM，`CPUReset()` 里 `lastTime = systemGetClock()` 一读就崩。桌面自测程序只加载一次，所以从来没暴露。

改法：`Host` 改成进程级单例（`engineHost()` 里的 function-local static），地址在整个进程里恒定，静态 `GBA`/`GB` 引用它永远安全。顺带保证了 `SetEmulatorHost()` 注册给核心全局的那份指针也不会悬空。

本地可复现/可回归：`VBAM_RELOAD=1 ./vbamcli <rom>` —— 装载→跑 20 帧→销毁引擎→再新建引擎重装。修之前必 SIGSEGV（exit 139），修之后 GBA / GB 两轮都正常。

## 1.0：补齐桌面版的核心功能

- **RTC 真实时钟**：零售卡带里没有 `SIIRTC_V` 标记，原逻辑永远不开时钟，绿宝石/红宝石的时间事件（树果生长、潮汐、浅滩洞穴、时段进化）会全部失效。现在 `loadRom` 里无条件 `rtcEnable(true)`，设置页可关。
- **金手指**：核心本来支持，但之前被写死 `cheatsEnabled = 0`。现在菜单 →「金手指」可增删改，支持 GameShark/AR v1-2、CodeBreaker、AR v3，逐条开关、持久化在 `vbam_cheats`，进入游戏时注入核心。
- **存档类型手动覆盖**：设置页可在「自动识别 / FLASH 128K / FLASH 64K / SRAM 32K / EEPROM 512B / 无存档」之间选；自动模式仍按 ROM 大小猜 flash 容量。
- **音量**：设置页 0–100% 滑块，直接走核心 `soundSetVolume`，即时生效。
- **速度档位**：25/50/75/100/150/200% 与「不限速」，即时生效（菜单里的快进仍然优先）。
- **GB 配色**：经典绿 / 灰阶 / 高对比黑白 / 琥珀四套调色板，即时切换。
- **物理手柄 / 键盘**：画面拿到焦点后，方向、A/B、L/R、SELECT/START 直接映射到虚拟手柄掩码，接蓝牙手柄即可玩。
- **截图**：菜单 → 截图，存到系统相册 `Pictures/VBAM/`。
- **即时存档槽**从 4 个扩到 10 个。

## 1.1：修退出时的野句柄

tombstone 落在 `nativeSetButtons+12 ← PadState.releaseAll ← GameScreen onDispose`，`x8` 是一串错位地址，说明 JNI 拿到的 `Engine*` 已经是被释放的对象。

原因：退出游戏时 `vm.close()` 先 `nativeDestroy` 释放引擎，随后 Compose 的 `onDispose` 又调了一次 `pad.releaseAll()` → `nativeSetButtons(旧handle, 0)`，`reinterpret_cast` 之后直接解引用野指针。

改法：
- **JNI 层加句柄登记表**：`nativeCreate` 登记、`nativeDestroy` 摘除，`engineFrom()` 先查表再返回指针。任何失效句柄的调用都变成安全空操作（`nativeCopyFrame`、`nativeSetButtons`、存档、金手指等全部入口都受益）。
- **Kotlin 侧** `PadState` 增加 `alive` 标志与 `close()`，退出时先 `pad.close()` 再销毁引擎，`releaseAll` 也包了 `runCatching`。

### 2.0 / 2.1 — 存档芯片彻底修通

- 顺序清区会扫到 0x0E015555，之前按地址排除命令地址，导致整片校验永远差一个字节 →
  改成只排除真正的命令字节（AA@5555 / 55@2AAA / 90|A0|80|F0|B0@5555）。
- 宽容落盘：FLASH 模式下非命令写也直接进芯片缓冲区，映射与 `flashRead` 一致，
  写完立刻回读必然读到自己的字节（兼容“先探 FLASH、再按 SRAM 打法灌数据”的改版 ROM）。
- 存档文件由前端自己写（核心的 `CPUWriteBatteryFile` 在 __LIBRETRO__ 配置下不可靠），
  128KB 限流 2 秒一次，装载时严格校验尺寸。
- 调试行收进设置页“调试信息”开关，默认关闭。
- 实测：中文改版 ROM 的“记录的保存失败了 / 正在进行检查”死循环消失，正常进入游戏。
