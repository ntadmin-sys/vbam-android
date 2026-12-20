// 模拟引擎：装载 ROM、跑帧、存档、电池存档。一个进程一份（核心的 system* 全局是进程级的）。
#pragma once

#include <atomic>
#include <chrono>
#include <string>
#include <thread>

#include "host.h"

namespace vbam {

class Engine {
public:
    Engine();
    ~Engine();

    // romPath 是真实文件路径（Android 侧由 Kotlin 先把 SAF 的 rom 拷到私有目录），
    // batteryPath 为空表示不落盘电池存档，biosPath 为空表示用 HLE BIOS。
    bool loadRom(const std::string& romPath,
                 const std::string& batteryPath,
                 const std::string& biosPath);

    void start();   // 起模拟线程
    void pause();   // 暂停（保留状态）
    void resume();
    void stop();    // 停线程，保留已装载的 ROM
    void reset();   // 软复位

    void setButtons(uint32_t mask) { host_.setButtons(mask); }

    // ---- 前端设置项，装载前设置即可生效
    void setVolume(float v);
    void setRtcEnabled(bool on) { rtcEnabled_ = on; }
    // GB 机型覆盖：0 自动 / 1 GBC / 2 SGB / 3 DMG(GB)（与核心 gbEmulatorType 一致）
    void setGbSystem(int v) { gbSystem_ = (v < 0 || v > 5) ? 0 : v; }
    void setSaveTypeOverride(int type, int flashSize) {
        saveTypeOverride_ = type;
        flashSizeOverride_ = flashSize;
    }
    void setGbPalette(int index);
    // GBA 联机：role 0 关 / 1 主机 / 2 加入（同 Wi-Fi，局域网 TCP）。
    // 必须在装载 ROM 时建立链路，进游戏后再改要重进。
    void setLink(int role, const std::string& host, int players);
    // "mode=/open=/id=/state=" 一行状态，便于排查
    std::string linkStatus();

    // ---- 金手指（GBA）
    bool addCheat(int kind, const std::string& code, const std::string& desc);
    void clearCheats();
    int cheatCount();

    // 存档诊断：把核心真实状态拼成一行人能看懂的文本
    std::string saveDiag();
    // 单行紧凑调试信息（含 PC / 帧数 / 音频调用次数），直接叠在画面上看
    std::string diagLine();
    // 100 = 原速，0 = 不限速（快进）
    void setSpeedPercent(int percent) { speed_.store(percent < 0 ? 100 : percent); }

    bool saveState(int slot, const std::string& dir);
    bool loadState(int slot, const std::string& dir);

    Host& host() { return host_; }
    Emulator* emulator() { return emu_; }
    bool loaded() const { return emu_ != nullptr; }
    bool isGb() const { return isGb_; }
    int width() const { return width_; }
    int height() const { return height_; }

    // 电池存档立即落盘（退出、切后台时用）
    void flushBattery(bool force = false);
    // 把 flash 芯片恢复成擦除态（等价于插上一张全新卡带）
    void formatBattery();

private:
    void run();
    void tickFrame();
    void loadBattery();
    double frameSeconds() const;
    void applyGbPalette();

    // 进程级单例（见 engine.cpp 的 engineHost()）：核心里的 GBA/GB 是静态单例，
    // 会一直缓存这个地址，所以它绝不能是 Engine 的普通成员——否则关掉游戏、
    // Engine 析构之后指针就成了野指针，下次 loadRom 在 CPUReset 里必崩。
    Host& host_;
    Emulator* emu_ = nullptr;
    bool isGb_ = false;
    int width_ = 240;
    int height_ = 160;

    float volume_ = 1.0f;
    bool rtcEnabled_ = true;
    int saveTypeOverride_ = -1;  // -1 = 自动检测
    int flashSizeOverride_ = 0;  // 0 = 自动（按 ROM 大小猜）
    int gbPalette_ = 0;
    int gbSystem_ = 0;
    int linkRole_ = 0;
    int linkPlayers_ = 2;
    std::string linkHost_;
    int linkState_ = 0;

    std::atomic<long long> frames_{0};
    std::chrono::steady_clock::time_point lastFlush_{};
    std::chrono::steady_clock::time_point loadTime_{};
    std::string batteryPath_;
    std::string stateDir_;

    std::thread thread_;
    std::atomic<bool> threadWanted_{false};
    std::atomic<bool> paused_{true};
    std::atomic<int> speed_{100};

    int batteryCounter_ = 0;
};

}  // namespace vbam
