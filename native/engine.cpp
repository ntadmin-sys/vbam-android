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
#include "core/gba/gbaLink.h"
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

// 核心侧的声音驱动（gbaSound.cpp 全局定义，位于全局命名空间）。
// 界面上显示它：D0 表示核心走的是 NullSoundDriver（必然静音），D1 才是真在出样本。
extern std::unique_ptr<SoundDriver> soundDriver;

namespace vbam {
// ---- 备份区写命令追踪 ----------------------------------------------------
// 核心自带的脚本钩子会为每次内存写回调一次，我们只统计落到 0x0E000000
// （SRAM/FLASH 备份区）的写，用来判断游戏到底有没有对存档芯片下命令。
namespace {
std::atomic<uint32_t> g_bkWrite{0};
std::atomic<uint32_t> g_bkLastAddr{0};
std::atomic<uint32_t> g_bkLastVal{0};

std::atomic<uint32_t> g_hist[32];
std::atomic<uint32_t> g_firstAddr{0};
std::atomic<uint32_t> g_firstVal{0};
std::atomic<bool> g_promoteToFlash{false};
std::atomic<int> g_seq{0};
std::atomic<uint32_t> g_writesAtPromote{0};
std::atomic<uint32_t> g_permissive{0};
std::atomic<bool> g_demoted{false};
std::atomic<bool> g_promoted{false};

void onMemWrite(uint32_t addr, int /*size*/, uint32_t value)
{
    if ((addr >> 24) != 0x0E) return;
    const uint8_t b = static_cast<uint8_t>(value & 0xFF);
    const uint32_t idx = g_bkWrite.fetch_add(1, std::memory_order_relaxed);
    g_hist[idx & 31].store(((addr & 0x00FFFFFFu) << 8) | b, std::memory_order_relaxed);

    // 宽容写入：FLASH 模式下，凡是不属于命令地址（0x5555/0x2AAA）且状态机空闲的写，
    // 除了交给核心按协议处理，也直接落到芯片缓冲区——映射方式与 flashRead 完全一致，
    // 所以游戏写完立刻回读一定能读到自己写进去的字节。这样「先探 FLASH、再按
    // SRAM 打法直接灌数据」的改版 ROM 就不会再卡在保存失败。
    {
        GBA& gba = CurrentGBA();
        const uint32_t a16 = addr & 0xFFFF;
        // 只有当这一字节确实是 FLASH 命令序列的一部分时才跳过宽容落盘。
        // 之前按地址排除 0x5555/0x2AAA 是错的：改版 ROM 顺序清区时正好会扫到
        // 0x0E015555 这类地址，被排除后整片校验永远差一格，于是无限重试。
        const bool isCmd =
            (a16 == 0x5554 && (value & 0xFFFF) == 0x55AA) ||
            (a16 == 0x5555 && (b == 0xAA || b == 0x90 || b == 0xA0 ||
                               b == 0x80 || b == 0xF0 || b == 0xB0)) ||
            (a16 == 0x2AAA && b == 0x55);
        if (gba.saveType == GBA_SAVE_FLASH && gba.flashState == 0 && !isCmd) {
            const uint32_t off = (static_cast<uint32_t>(gba.flashBank) << 16) + a16;
            if (off < sizeof(gba.flashSaveMemory)) {
                gba.flashSaveMemory[off] = b;
                gba.systemSaveUpdateCounter = SYSTEM_SAVE_UPDATED;
                g_permissive.fetch_add(1, std::memory_order_relaxed);
            }
        }
    }
    if (idx == 0) {
        g_firstAddr.store(addr, std::memory_order_relaxed);
        g_firstVal.store(b, std::memory_order_relaxed);
    }
    g_bkLastAddr.store(addr, std::memory_order_relaxed);
    g_bkLastVal.store(b, std::memory_order_relaxed);
    // 升级到 FLASH 的条件要足够严格：必须走完 AA@0x5555 → 55@0x2AAA → 命令@0x5555
    // 三步。只看到一条 0xAA 就升级是错的——很多改版 ROM 会先探一下 FLASH ID，
    // 探不通就改用「直接写数据」的 SRAM 打法，这时如果还留在 FLASH 模式，
    // 它的数据写会全部被丢掉，于是永远卡在「保存失败 / 正在进行检查」。
    if (g_promoteToFlash.load(std::memory_order_relaxed)) {
        const uint32_t a16 = addr & 0xFFFF;
        int seq = g_seq.load(std::memory_order_relaxed);
        if (a16 == 0x5554 && (value & 0xFFFF) == 0x55AA) {
            g_seq.store(1, std::memory_order_relaxed);   // 半字写：AA 与 55 一次进来
        } else if (a16 == 0x5555 && b == 0xAA) {
            g_seq.store(1, std::memory_order_relaxed);
        } else if (seq == 1 && a16 == 0x2AAA && b == 0x55) {
            g_seq.store(2, std::memory_order_relaxed);
        } else if (seq == 2 && a16 == 0x5555 &&
                   (b == 0x90 || b == 0xA0 || b == 0x80 || b == 0xF0 || b == 0xB0)) {
            g_seq.store(0, std::memory_order_relaxed);
            g_promoteToFlash.store(false, std::memory_order_relaxed);
            g_promoted.store(true, std::memory_order_relaxed);
            g_writesAtPromote.store(g_bkWrite.load(std::memory_order_relaxed),
                                    std::memory_order_relaxed);
            CurrentGBA().SetSaveType(GBA_SAVE_FLASH);
        } else {
            g_seq.store(0, std::memory_order_relaxed);
        }
    }
}
} // namespace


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

bool coreSoundDriverReady()
{
    return ::soundDriver != nullptr;
}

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
        applyGbPalette();

        GB& gb = CurrentGB();
        // 机型必须在 gbGetHardwareType 之前定好：汉化 GBC 卡带常把 CGB 标记改坏，
        // 自动识别会退成 DMG，出现调色板错乱/音调不对。
        gbEmulatorType = static_cast<uint32_t>(gbSystem_);
        if (!gb.gbLoadRom(romPath.c_str())) return false;
        gb.gbGetHardwareType();
        host_.Log(("gb: system=" + std::to_string(gbSystem_) + " hw=" +
                   std::to_string(gb.gbHardware) + " cgb=" +
                   std::to_string(gb.gbCgbMode ? 1 : 0))
                      .c_str());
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

        long savSizeForLog = -1;
        long savSize = -1;
        // 记录检测结果，便于排查

        // 零售卡带里没有 "FLASH1M_V" / "SRAM_V" / "EEPROM_V" 这些标记串，
        // 检测函数扫完会给 GBA_SAVE_NONE —— 直接用就等于「这台 GBA 没有存档芯片」，
        // 游戏写档必然失败（Pokémon 会甩「记录的保存失败了」）。
        // 这种情况退回 AUTO：运行期按写入地址自动区分 SRAM / FLASH / EEPROM。
        if (saveTypeOverride_ >= 0) {
            // 用户在设置里手动指定了存档类型，直接听他的
            coreOptions.saveType = saveTypeOverride_;
        } else if (coreOptions.saveType == GBA_SAVE_NONE) {
            // 关键：已有 .sav 时，按文件大小反推芯片类型。否则会在装载阶段
            // 把 128KB 的 FLASH 存档当成「SRAM 应该只有 32KB」而判成坏档丢掉。
            if (!batteryPath_.empty()) {
                if (FILE* bf = std::fopen(batteryPath_.c_str(), "rb")) {
                    std::fseek(bf, 0, SEEK_END);
                    savSize = std::ftell(bf);
                    std::fclose(bf);
                }
            }
            savSizeForLog = savSize;
            if (savSize == SIZE_FLASH1M || savSize == SIZE_FLASH512) {
                coreOptions.saveType = GBA_SAVE_FLASH;
                gba.flashSetSize(static_cast<int>(savSize));
                goto saveTypeChosen;
            }
            if (savSize == 0x8000) {
                coreOptions.saveType = GBA_SAVE_SRAM;
                gba.flashSetSize(SIZE_FLASH1M);
                goto saveTypeChosen;
            }
            // 没有芯片标记串时，按「SRAM 优先」处理：
            // SRAM 模式的写是无条件的（sramWrite 直接 flashSaveMemory[addr & 0xFFFF] = b），
            // 大量中文改版/烧录卡补丁的 ROM 正是这种语义——往任意地址直接写数据再回读校验。
            // 如果它其实用的是 FLASH 协议（正版 Pokémon 等），第一条解锁命令
            // 0xAA@0x0E005555 出现时会被 onMemWrite 捕获并就地升级成 FLASH。
            coreOptions.saveType = GBA_SAVE_SRAM;
            gba.flashSetSize(rom.size() >= 8u * 1024u * 1024u ? SIZE_FLASH1M : SIZE_FLASH512);
            g_promoteToFlash.store(true);
        }
    saveTypeChosen:
        if (flashSizeOverride_ == SIZE_FLASH512 || flashSizeOverride_ == SIZE_FLASH1M)
            gba.flashSetSize(flashSizeOverride_);
        if (coreOptions.saveType == GBA_SAVE_EEPROM) gba.eepromSetSize(SIZE_EEPROM_512);
        // 零售卡带里没有 SIIRTC_V 标记，检测不到就永远不开时钟；
        // 这会让绿宝石这类游戏的时间事件（树果、潮汐、浅滩洞穴）全部失效。
        if (rtcEnabled_) gba.rtcEnable(true);

        host_.Log(("save: savsize=" + std::to_string(savSizeForLog) + " type=" + std::to_string(coreOptions.saveType) + " flash=" +
                   std::to_string(gba.g_flashSize) + " rom=" + std::to_string(rom.size()))
                      .c_str());

        gba.CPUInit(biosPath.empty() ? nullptr : biosPath.c_str(), !biosPath.empty());
        soundInit();
        soundSetVolume(volume_);
        host_.Log(::soundDriver ? "sound: driver installed" : "sound: NULL driver (silent)");
        gba.CPUReset();
        emu_ = &gba;

        // 联机：核心每帧自己会跑 LinkUpdate（GetLinkMode() != LINK_DISCONNECTED 时），
        // 前端只要在装载时把链路建立起来。模式选 LINK_CABLE_SOCKET（局域网 TCP），
        // 主机端当 server、加入端填主机 IP。
        if (linkRole_ != 0) {
            if (linkRole_ == 1) {
                EnableLinkServer(true, (linkPlayers_ < 2 ? 2 : linkPlayers_) - 1);
            } else if (!linkHost_.empty()) {
                SetLinkServerHost(linkHost_.c_str());
            }
            const ConnectionState st = InitLink(LINK_CABLE_SOCKET);
            linkState_ = static_cast<int>(st);
            host_.Log(("link: role=" + std::to_string(linkRole_) + " host=" + linkHost_ +
                       " players=" + std::to_string(linkPlayers_) +
                       " state=" + std::to_string(linkState_))
                          .c_str());
        }
        loadTime_ = std::chrono::steady_clock::now();
        // 打开备份区写追踪：游戏每次写 0x0E000000 区都会累加计数
        g_bkWrite.store(0);
        g_bkLastAddr.store(0);
        g_bkLastVal.store(0);
        g_firstAddr.store(0);
        g_firstVal.store(0);
        g_promoted.store(false);
        g_demoted.store(false);
        g_seq.store(0);
        g_writesAtPromote.store(0);
        g_permissive.store(0);
        for (auto& h : g_hist) h.store(0);
        emu_->g_vbam_script_mem_write = &onMemWrite;
        emu_->g_vbam_script_has_write_hooks = 1;
    }

    emulating = 1;
    loadBattery();
    return true;
}

void Engine::setVolume(float v)
{
    volume_ = v < 0.f ? 0.f : (v > 1.f ? 1.f : v);
    soundSetVolume(volume_);
}

// 4 色 GB 调色板：0 经典绿 1 灰阶 2 高对比黑白 3 琥珀
namespace {
struct GbPalettePreset {
    const char* name;
    uint16_t colors[4];
};
const GbPalettePreset kGbPalettes[] = {
    {"经典绿", {0x7FFF, 0x56B5, 0x294A, 0x0000}},
    {"灰阶", {0x7FFF, 0x5AD6, 0x39CE, 0x1084}},
    {"高对比", {0x7FFF, 0x5294, 0x2108, 0x0000}},
    {"琥珀", {0x7FFF, 0x7E80, 0x5180, 0x2080}},
};
constexpr int kGbPaletteCount = static_cast<int>(sizeof(kGbPalettes) / sizeof(kGbPalettes[0]));
}  // namespace

void Engine::applyGbPalette()
{
    const GbPalettePreset& p = kGbPalettes[(gbPalette_ >= 0 && gbPalette_ < kGbPaletteCount) ? gbPalette_ : 0];
    for (int i = 0; i < 4; ++i) systemGbPalette[i] = p.colors[i];
    for (int i = 4; i < 24; ++i) systemGbPalette[i] = systemGbPalette[i & 3];
}

void Engine::setGbPalette(int index)
{
    gbPalette_ = index;
    applyGbPalette();
}

bool Engine::addCheat(int kind, const std::string& code, const std::string& desc)
{
    if (code.empty() || isGb_) return false;
    GBA& gba = CurrentGBA();
    coreOptions.cheatsEnabled = 1;  // 之前被我们关掉了，这里按需打开
    switch (kind) {
    case 0:  // GameShark / Action Replay v1-2
        gba.cheatsAddCheatCode(code.c_str(), desc.c_str());
        return true;
    case 1:  // CodeBreaker
        gba.cheatsAddCBACode(code.c_str(), desc.c_str());
        return true;
    case 2:  // Action Replay v3（加密码）
        gba.cheatsAddGSACode(code.c_str(), desc.c_str(), true);
        return true;
    default:
        return false;
    }
}

void Engine::clearCheats()
{
    if (isGb_) return;
    CurrentGBA().cheatsDeleteAll(false);
}

int Engine::cheatCount()
{
    return isGb_ ? 0 : CurrentGBA().cheatsNumber;
}

std::string Engine::saveDiag()
{
    if (!emu_) return "no rom";
    if (isGb_) return "GB 不支持存档诊断";
    GBA& gba = CurrentGBA();
    long batteryBytes = -1;
    if (!batteryPath_.empty()) {
        if (FILE* f = std::fopen(batteryPath_.c_str(), "rb")) {
            std::fseek(f, 0, SEEK_END);
            batteryBytes = std::ftell(f);
            std::fclose(f);
        }
    }
    char buf[384];
    std::snprintf(buf, sizeof(buf),
                  "配置 type=%d flash=%d\n"
                  "运行 saveType=%d flashSize=%d\n"
                  "使能 sram=%d flash=%d eeprom=%d\n"
                  "flashState=%d bank=%d\n"
                  "电池文件=%ld 字节\nsaveUpdate=%d",
                  coreOptions.saveType, flashSizeOverride_,
                  gba.saveType, gba.g_flashSize,
                  gba.cpuSramEnabled ? 1 : 0, gba.cpuFlashEnabled ? 1 : 0,
                  gba.cpuEEPROMEnabled ? 1 : 0,
                  gba.flashState, gba.flashBank,
                  batteryBytes, gba.systemSaveUpdateCounter);
    return std::string(buf);
}

std::string Engine::diagLine()
{
    if (!emu_) return "no rom";
    if (isGb_) {
        char buf[64];
        std::snprintf(buf, sizeof(buf), "GB pc=%04X fr=%lld",
                      CurrentGB().PC.W, static_cast<long long>(frames_));
        return std::string(buf);
    }
    GBA& gba = CurrentGBA();
    const AudioStats& st = audioStats();

    // nz = 芯片缓冲区里非 0xFF 的字节数：擦除态应为 0，写入成功必然上涨
    int nz = 0;
    for (int i = 0, n = gba.g_flashSize; i < n; ++i)
        if (gba.flashSaveMemory[i] != 0xFF) ++nz;

    long savBytes = -1;
    if (!batteryPath_.empty()) {
        if (FILE* f = std::fopen(batteryPath_.c_str(), "rb")) {
            std::fseek(f, 0, SEEK_END);
            savBytes = std::ftell(f);
            std::fclose(f);
        }
    }

    char line[160];
    std::string out;
    std::snprintf(line, sizeof(line), "t=%d fl=%d rs=%d st=%d nz=%d up=%d",
                  gba.saveType, gba.g_flashSize, gba.flashReadState,
                  gba.flashState, nz, gba.systemSaveUpdateCounter);
    out += line;
    std::snprintf(line, sizeof(line), "\nsav=%ld pc=%08X fr=%lld au=%llu",
                  savBytes, gba.reg[15].I, static_cast<long long>(frames_),
                  static_cast<unsigned long long>(st.calls));
    out += line;
    int fsv = -1;
    if (savBytes > 0) {
        if (FILE* f = std::fopen(batteryPath_.c_str(), "rb")) {
            fsv = 0;
            uint8_t buf[4096];
            size_t got;
            while ((got = std::fread(buf, 1, sizeof(buf), f)) > 0)
                for (size_t i = 0; i < got; ++i)
                    if (buf[i] != 0xFF) ++fsv;
            std::fclose(f);
        }
    }
    std::snprintf(line, sizeof(line), "\nfsv=%d wr=%u promo=%d", fsv,
                  g_bkWrite.load(std::memory_order_relaxed),
                  g_promoted.load(std::memory_order_relaxed) ? 1 : 0);
    out += line;
    std::snprintf(line, sizeof(line), " dm=%d", g_demoted.load(std::memory_order_relaxed) ? 1 : 0);
    out += line;

    // 最近 10 条备份区写入（地址:值），看它此刻到底在做什么
    const uint32_t total = g_bkWrite.load(std::memory_order_relaxed);
    const uint32_t start = total > 32 ? total - 10 : 0;
    out += "\nlast=";
    for (uint32_t i = start; i < total && i < start + 10; ++i) {
        const uint32_t v = g_hist[i & 31].load(std::memory_order_relaxed);
        std::snprintf(line, sizeof(line), "%s%06X:%02X", i == start ? "" : " ",
                      (v >> 8) & 0xFFFFFFu, v & 0xFF);
        out += line;
    }
    std::snprintf(line, sizeof(line), "\npm=%u",
                  g_permissive.load(std::memory_order_relaxed));
    out += line;
    return out;
}

void Engine::loadBattery()
{
    if (!emu_ || batteryPath_.empty()) return;
    if (isGb_) {
        if (emu_->emuReadBattery(batteryPath_.c_str())) batteryCounter_ = 0;
        return;
    }
    GBA& gba = CurrentGBA();
    if (gba.saveType != GBA_SAVE_FLASH && gba.saveType != GBA_SAVE_SRAM) {
        if (emu_->emuReadBattery(batteryPath_.c_str())) batteryCounter_ = 0;
        return;
    }
    FILE* f = std::fopen(batteryPath_.c_str(), "rb");
    if (!f) return;
    std::fseek(f, 0, SEEK_END);
    const long size = std::ftell(f);
    std::rewind(f);
    const long want = gba.saveType == GBA_SAVE_FLASH ? gba.g_flashSize : 0x8000;
    if (size == want) {
        if (std::fread(gba.flashSaveMemory, 1, static_cast<size_t>(size), f) ==
            static_cast<size_t>(size))
            batteryCounter_ = 0;
    } else {
        // 尺寸不对（旧版本按 64KB 写出来的、或被截断的）——当损坏处理，
        // 改名留档，flash 保持擦除态 0xFF，等价于一台全新卡带。
        std::fclose(f);
        const std::string bak = batteryPath_ + ".bak";
        std::remove(bak.c_str());
        std::rename(batteryPath_.c_str(), bak.c_str());
        host_.Log("save: 旧存档尺寸不符，已改名为 .sav.bak，按全新卡带启动");
        return;
    }
    std::fclose(f);
}

void Engine::formatBattery()
{
    if (!emu_ || isGb_) return;
    GBA& gba = CurrentGBA();
    std::memset(gba.flashSaveMemory, 0xFF, sizeof(gba.flashSaveMemory));
    gba.flashReset();
    gba.systemSaveUpdateCounter = 0;
}

void Engine::flushBattery(bool force)
{
    if (!emu_ || batteryPath_.empty()) return;
    if (isGb_) {
        if (emu_->systemSaveUpdateCounter <= 0 && !force) return;
        emu_->emuWriteBattery(batteryPath_.c_str());
        emu_->systemSaveUpdateCounter = 0;
        return;
    }
    GBA& gba = CurrentGBA();
    if (gba.saveType != GBA_SAVE_FLASH && gba.saveType != GBA_SAVE_SRAM) {
        if (emu_->systemSaveUpdateCounter <= 0 && !force) return;
        emu_->emuWriteBattery(batteryPath_.c_str());
        emu_->systemSaveUpdateCounter = 0;
        return;
    }

    const auto now = std::chrono::steady_clock::now();
    // 开局这十来秒是游戏自己的「检查/清空备份记忆」阶段，它会往芯片灌一堆 0x00。
    // 这一段不写 .sav，否则下次启动会读到「全 0」的坏档。
    if (now - loadTime_ < std::chrono::seconds(12)) return;
    if (!force) {
        if (emu_->systemSaveUpdateCounter <= 0) return;
        // 限流期间**不要**清掉更新标记，否则最后一次真实写入会被永久丢掉
        if (now - lastFlush_ < std::chrono::seconds(2)) return;
    }

    const size_t n = gba.saveType == GBA_SAVE_FLASH
                         ? static_cast<size_t>(gba.g_flashSize)
                         : static_cast<size_t>(0x8000);
    if (FILE* f = std::fopen(batteryPath_.c_str(), "wb")) {
        std::fwrite(gba.flashSaveMemory, 1, n, f);
        std::fclose(f);
        lastFlush_ = now;
    }
    emu_->systemSaveUpdateCounter = 0;
}

double Engine::frameSeconds() const
{
    return isGb_ ? 70224.0 / 4194304.0 : 280896.0 / 16777216.0;
}

void Engine::tickFrame()
{
    if (!emu_) return;
    frames_.fetch_add(1, std::memory_order_relaxed);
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

        // 自愈：已经升级成 FLASH，但升级后又写了 5 万次仍然一个字节都没进芯片，
        // 说明这个 ROM 其实说的是 SRAM 语义 —— 退回 SRAM，写即生效。
        if (!isGb_ && g_promoted.load(std::memory_order_relaxed) &&
            (frames_.load(std::memory_order_relaxed) & 15) == 0) {
            const uint32_t wr = g_bkWrite.load(std::memory_order_relaxed);
            const uint32_t at = g_writesAtPromote.load(std::memory_order_relaxed);
            if (wr > at + 50000) {
                GBA& gba = CurrentGBA();
                int nz = 0;
                for (int i = 0, n = gba.g_flashSize; i < n; ++i)
                    if (gba.flashSaveMemory[i] != 0xFF) { nz = 1; break; }
                if (!nz) {
                    g_promoted.store(false, std::memory_order_relaxed);
                    g_demoted.store(true, std::memory_order_relaxed);
                    gba.SetSaveType(GBA_SAVE_SRAM);
                    host_.Log("save: FLASH 模式写入全被丢弃，自动退回 SRAM");
                }
            }
        }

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
    // 退出时必须强制落盘：此时可能正处在 2 秒限流窗口内，
    // 按旧逻辑会被直接跳过，玩家刚存的档就丢了。
    flushBattery(true);
    // 联机链路也要收掉，否则下次进入游戏端口还占着
    if (linkRole_ != 0) {
        if (GetLinkMode() != LINK_DISCONNECTED) CloseLink();
        if (linkRole_ == 1) EnableLinkServer(false, 0);
    }
}

void Engine::setLink(int role, const std::string& host, int players)
{
    linkRole_ = (role < 0 || role > 2) ? 0 : role;
    linkHost_ = host;
    linkPlayers_ = (players < 2 || players > 4) ? 2 : players;
}

std::string Engine::linkStatus()
{
    if (linkRole_ == 0) return "link=off";
    return "mode=" + std::to_string(static_cast<int>(GetLinkMode())) +
           " open=" + std::to_string(static_cast<int>(GetOpenLinkMode())) +
           " id=" + std::to_string(GetLinkPlayerId()) +
           " state=" + std::to_string(linkState_) +
           " role=" + std::to_string(linkRole_) +
           " players=" + std::to_string(linkPlayers_);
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
