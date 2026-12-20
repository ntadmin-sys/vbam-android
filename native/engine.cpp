// 引擎实现：原来由 wxWidgets/Qt 干的活，这里全部换成纯 C++ + 主机回调。
#include "engine.h"

#include <chrono>
#include <cstdio>
#include <cstring>
#include <vector>

#include "core/base/file_util.h"
#include "core/base/sizes.h"
#include "core/base/system.h"
#include "core/gb/gb.h"
#include "core/gb/gbGlobals.h"
#include "core/gb/gbSound.h"
#include "core/gba/gba.h"
#include "core/gba/gbaEeprom.h"
#include "core/gba/gbaFlash.h"
#include "core/gba/gbaGlobals.h"
#include "core/gba/gbaSound.h"

// ---- 核心要求 embedder 提供的全局（原来由 wx 前端提供）----
GB& CurrentGB();
GBA& CurrentGBA();

struct CoreOptions coreOptions;

uint8_t systemColorMap8[0x10000];
uint16_t systemColorMap16[0x10000];
uint32_t systemColorMap32[0x10000];
int systemRedShift = 3;
int systemGreenShift = 11;
int systemBlueShift = 19;
int systemColorDepth = 32;
int systemVerbose = 0;
int systemFrameSkip = 0;
int systemSpeed = 100;
int emulating = 0;
uint16_t systemGbPalette[24];

namespace vbam {

Engine* g_engine = nullptr;

// 唯一的 Host 实例：地址在整个进程生命周期内不变，静态的 GBA/GB 才敢一直引用它
Host& engineHost()
{
    static Host host;
    return host;
}

namespace {

Host* g_host = nullptr;

// GBA / GB 各自一帧的时钟数，与前端计法一致
constexpr int kGbaTicksPerFrame = 280896;
constexpr int kGbTicksPerFrame = 70000;

void setupColorMaps()
{
    systemColorDepth = 32;
    systemRedShift = 3;
    systemGreenShift = 11;
    systemBlueShift = 19;
    for (int i = 0; i < 0x10000; ++i) {
        const uint32_t r5 = static_cast<uint32_t>(i & 0x1F);
        const uint32_t g5 = static_cast<uint32_t>((i >> 5) & 0x1F);
        const uint32_t b5 = static_cast<uint32_t>((i >> 10) & 0x1F);
        systemColorMap32[i] = (r5 << systemRedShift) | (g5 << systemGreenShift) |
                              (b5 << systemBlueShift) | 0xFF000000u;
        systemColorMap16[i] = static_cast<uint16_t>(systemColorMap32[i] & 0xFFFFu);
    }
    std::memset(systemColorMap8, 0, sizeof(systemColorMap8));
}

bool readAll(const std::string& path, std::vector<uint8_t>& out)
{
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    std::fseek(f, 0, SEEK_END);
    const long n = std::ftell(f);
    std::fseek(f, 0, SEEK_SET);
    if (n <= 0) {
        std::fclose(f);
        return false;
    }
    out.resize(static_cast<size_t>(n));
    const bool ok = std::fread(out.data(), 1, out.size(), f) == out.size();
    std::fclose(f);
    return ok;
}

}  // namespace

Emulator* currentEmulator()
{
    return g_engine ? g_engine->emulator() : nullptr;
}

Engine::Engine()
    : host_(engineHost())
{
    g_engine = this;
    g_host = &host_;
    setupColorMaps();
    coreOptions.mirroringEnable = false;
    coreOptions.parseDebug = true;
    coreOptions.cheatsEnabled = 0;
    coreOptions.skipSaveGameBattery = 0;
    coreOptions.skipBios = true;
}

Engine::~Engine()
{
    stop();
    emu_ = nullptr;
    g_engine = nullptr;
}

bool Engine::loadRom(const std::string& romPath, const std::string& batteryPath,
                     const std::string& biosPath)
{
    stop();
    batteryPath_ = batteryPath;

    const IMAGE_TYPE type = utilFindType(romPath.c_str());
    if (type == IMAGE_UNKNOWN) return false;
    isGb_ = (type == IMAGE_GB);

    setupColorMaps();
    soundSetSampleRate(48000);

    if (isGb_) {
        width_ = static_cast<int>(kGBWidth);
        height_ = static_cast<int>(kGBHeight);
        gbBorderOn = false;
        host_.setScreenSize(width_, height_, width_);
        systemGbPalette[0] = 0x7FFF;
        systemGbPalette[1] = 0x56B5;
        systemGbPalette[2] = 0x294A;
        systemGbPalette[3] = 0x0000;
        for (int i = 4; i < 24; ++i) systemGbPalette[i] = systemGbPalette[i & 3];

        GB& gb = CurrentGB();
        if (!gb.gbLoadRom(romPath.c_str())) return false;
        gb.gbGetHardwareType();
        gb.gbCPUInit(nullptr, false);
        soundInit();
        gb.gbReset();
        emu_ = &gb;
    } else {
        width_ = 240;
        height_ = 160;
        host_.setScreenSize(width_, height_, width_);

        std::vector<uint8_t> rom;
        if (!readAll(romPath, rom)) return false;

        GBA& gba = CurrentGBA();
        coreOptions.skipBios = biosPath.empty();
        if (!gba.CPULoadRomData(reinterpret_cast<const char*>(rom.data()),
                                static_cast<int>(rom.size())))
            return false;

        // 前端必须做的一步：解析存档类型，否则个别卡带会白屏卡死
        gba.flashDetectSaveType(static_cast<int>(rom.size()));
        if (coreOptions.saveType == GBA_SAVE_EEPROM) gba.eepromSetSize(SIZE_EEPROM_512);

        gba.CPUInit(biosPath.empty() ? nullptr : biosPath.c_str(), !biosPath.empty());
        soundInit();
        gba.CPUReset();
        emu_ = &gba;
    }

    emulating = 1;
    loadBattery();
    return true;
}

void Engine::loadBattery()
{
    if (!emu_ || batteryPath_.empty()) return;
    if (emu_->emuReadBattery(batteryPath_.c_str())) batteryCounter_ = 0;
}

void Engine::flushBattery()
{
    if (!emu_ || batteryPath_.empty()) return;
    if (emu_->systemSaveUpdateCounter <= 0) return;
    emu_->emuWriteBattery(batteryPath_.c_str());
    emu_->systemSaveUpdateCounter = 0;
}

double Engine::frameSeconds() const
{
    return isGb_ ? 70224.0 / 4194304.0 : 280896.0 / 16777216.0;
}

void Engine::tickFrame()
{
    if (!emu_) return;
    if (!isGb_) {
        emu_->emuMain(kGbaTicksPerFrame);
        return;
    }
    const uint64_t before = host_.frameCount();
    for (int i = 0; i < 4 && host_.frameCount() == before; ++i)
        emu_->emuMain(kGbTicksPerFrame);
}

void Engine::run()
{
    using clock = std::chrono::steady_clock;
    const auto frameNs =
        std::chrono::nanoseconds(static_cast<long long>(frameSeconds() * 1e9));

    while (threadWanted_.load(std::memory_order_acquire)) {
        if (paused_.load(std::memory_order_acquire) || !emu_) {
            std::this_thread::sleep_for(std::chrono::milliseconds(4));
            continue;
        }
        const auto start = clock::now();
        tickFrame();
        if (emu_->systemSaveUpdateCounter > 0) flushBattery();

        const int pct = speed_.load(std::memory_order_relaxed);
        if (pct > 0) {
            const auto budget = pct >= 100 ? frameNs : frameNs * 100 / pct;
            std::this_thread::sleep_until(start + budget);
        }
    }
}

void Engine::start()
{
    if (!emu_) return;
    if (thread_.joinable()) stop();
    threadWanted_.store(true, std::memory_order_release);
    paused_.store(false, std::memory_order_release);
    thread_ = std::thread([this] { run(); });
}

void Engine::pause()
{
    paused_.store(true, std::memory_order_release);
}

void Engine::resume()
{
    audioRing().clear();
    paused_.store(false, std::memory_order_release);
}

void Engine::stop()
{
    threadWanted_.store(false, std::memory_order_release);
    if (thread_.joinable()) thread_.join();
    flushBattery();
}

void Engine::reset()
{
    if (!emu_) return;
    paused_.store(true, std::memory_order_release);
    emu_->emuReset();
    audioRing().clear();
    paused_.store(false, std::memory_order_release);
}

bool Engine::saveState(int slot, const std::string& dir)
{
    if (!emu_) return false;
    std::vector<char> buf(8 * 1024 * 1024);
    long written = 0;
    if (!emu_->emuWriteMemState(buf.data(), static_cast<int>(buf.size()), written))
        return false;
    const std::string path = dir + "/slot" + std::to_string(slot) + ".st";
    FILE* f = std::fopen(path.c_str(), "wb");
    if (!f) return false;
    const bool ok = std::fwrite(buf.data(), 1, static_cast<size_t>(written), f) ==
                    static_cast<size_t>(written);
    std::fclose(f);
    return ok;
}

bool Engine::loadState(int slot, const std::string& dir)
{
    if (!emu_) return false;
    const std::string path = dir + "/slot" + std::to_string(slot) + ".st";
    std::vector<uint8_t> data;
    if (!readAll(path, data)) return false;
    paused_.store(true, std::memory_order_release);
    const bool ok = emu_->emuReadMemState(reinterpret_cast<char*>(data.data()),
                                          static_cast<int>(data.size()));
    audioRing().clear();
    paused_.store(false, std::memory_order_release);
    return ok;
}

}  // namespace vbam

// 核心内部到处调 CurrentGBA() / CurrentGB()，这里给出唯一实例
GB& CurrentGB()
{
    static GB* gb = new GB(&vbam::g_engine->host());
    return *gb;
}

GBA& CurrentGBA()
{
    static GBA* gba = new GBA(&vbam::g_engine->host());
    return *gba;
}
