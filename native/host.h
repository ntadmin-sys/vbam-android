// VBA-M 原生前端（无 wxWidgets / 无 Qt）：EmulatorHost 与音频环形缓冲
#pragma once

#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>

#include "core/base/sound_driver.h"
#include "core/base/system.h"

namespace vbam {

// 单生产者（模拟线程）单消费者（AAudio 回调线程）环形缓冲，单位字节，16bit 立体声。
class AudioRing {
public:
    static constexpr uint32_t kCapacity = 1u << 18;  // 256 KiB ≈ 0.68 s @48k stereo

    void write(const uint16_t* data, int bytes) {
        const uint32_t w = writePos_.load(std::memory_order_relaxed);
        const uint32_t r = readPos_.load(std::memory_order_acquire);
        if (bytes > static_cast<int>(kCapacity - (w - r))) {
            // 消费端落后太多：丢掉旧数据，宁可断音也不要越界
            readPos_.store(w - kCapacity, std::memory_order_release);
        }
        for (int i = 0; i < bytes; ++i)
            buf_[(w + i) & (kCapacity - 1)] = reinterpret_cast<const uint8_t*>(data)[i];
        writePos_.store(w + bytes, std::memory_order_release);
    }

    // 返回实际读到的字节数；不足处由调用方补静音。
    int read(int16_t* out, int maxBytes) {
        const uint32_t r = readPos_.load(std::memory_order_relaxed);
        const uint32_t w = writePos_.load(std::memory_order_acquire);
        int avail = static_cast<int>(w - r);
        if (avail > maxBytes) avail = maxBytes;
        avail &= ~3;  // 16bit 立体声对齐
        for (int i = 0; i < avail; ++i)
            reinterpret_cast<uint8_t*>(out)[i] = buf_[(r + i) & (kCapacity - 1)];
        readPos_.store(r + avail, std::memory_order_release);
        return avail;
    }

    // 丢掉队头 bytes 字节（对齐到 4 字节 = 一帧立体声），用于把积压压回目标延迟
    void skip(int bytes) {
        if (bytes <= 0) return;
        bytes &= ~3;
        const uint32_t r = readPos_.load(std::memory_order_relaxed);
        const uint32_t w = writePos_.load(std::memory_order_acquire);
        const int avail = static_cast<int>(w - r);
        readPos_.store(r + (bytes < avail ? bytes : avail), std::memory_order_release);
    }

    void clear() {
        readPos_.store(0, std::memory_order_release);
        writePos_.store(0, std::memory_order_release);
    }

    int availableBytes() const {
        return static_cast<int>(writePos_.load(std::memory_order_acquire) -
                                readPos_.load(std::memory_order_acquire));
    }

private:
    alignas(64) std::atomic<uint32_t> writePos_{0};
    alignas(64) std::atomic<uint32_t> readPos_{0};
    uint8_t buf_[kCapacity] = {};
};

AudioRing& audioRing();

// 音频统计：CLI 用来判断「核心到底有没有把采样送下来」
struct AudioStats {
    std::atomic<uint64_t> bytes{0};
    std::atomic<uint64_t> peak{0};   // 绝对值最大的一次采样
    std::atomic<uint64_t> calls{0};
};

AudioStats& audioStats();

// 把 mc 线程的 SoundDriver::write 灌进环形缓冲
class RingSoundDriver : public SoundDriver {
public:
    bool init(long sampleRate) override {
        audioRing().clear();
        sampleRate_ = sampleRate;
        return true;
    }
    void pause() override {}
    void reset() override { audioRing().clear(); }
    void resume() override {}
    // __LIBRETRO__ 配置下 length 是「16bit 采样个数」，不是字节数
    void write(uint16_t* finalWave, int length) override
    {
        if (!finalWave || length <= 0) return;
        auto& st = audioStats();
        st.calls.fetch_add(1, std::memory_order_relaxed);
        st.bytes.fetch_add(static_cast<uint64_t>(length) * 2, std::memory_order_relaxed);
        int peak = 0;
        for (int i = 0; i < length; ++i) {
            const int v = static_cast<int16_t>(finalWave[i]);
            const int a = v < 0 ? -v : v;
            if (a > peak) peak = a;
        }
        uint64_t cur = st.peak.load(std::memory_order_relaxed);
        while (peak > static_cast<int>(cur) &&
               !st.peak.compare_exchange_weak(cur, static_cast<uint64_t>(peak),
                                              std::memory_order_relaxed)) {
        }
        audioRing().write(finalWave, length * 2);
    }
    void setThrottle(unsigned short) override {}

private:
    long sampleRate_ = 48000;
};

// 前端侧：显示、按键、日志、声音。核心只通过这个接口回调，不碰任何 GUI 框架。
class Host : public EmulatorHost {
public:
    Host();

    void Log(const char* text) override;
    void Message(int id, const char* text) override;
    void SetTitle(const char* title) override;
    void Frame() override;
    void TenFrames() override;
    void GbBorderOn() override { borderOn_ = true; }
    bool ReadJoypads() override { return true; }
    uint32_t ReadJoypad(int which) override;
    uint32_t GetClock() override;
    std::unique_ptr<SoundDriver> SoundInit() override;
    void OnSoundShutdown() override {}
    void DrawScreen() override;

    // --- 给 UI / JNI 的接口 ---
    void setButtons(uint32_t mask) { buttons_.store(mask); }
    uint32_t buttons() const { return buttons_.load(); }
    // stride 是核心 pix 缓冲一行的**像素**跨度：GBA 是 宽+1，GB（32bpp）是 gbBorderLineSkip+4
    void setScreenSize(int w, int h, int stride) {
        width_ = w;
        height_ = h;
        stride_ = stride;
    }
    int width() const { return width_; }
    int height() const { return height_; }
    // 已渲染帧的序号，UI 侧靠它判断是否需要重传纹理
    uint64_t frameSeq() const { return seq_.load(std::memory_order_acquire); }
    uint64_t frameCount() const { return frames_.load(std::memory_order_acquire); }
    // 把最近一帧拷成紧凑的 RGBA8888：dstStride 是目标行字节数
    bool copyFrame(uint8_t* dst, int dstStride);

private:
    std::atomic<uint32_t> buttons_{0};
    std::atomic<uint64_t> seq_{0};
    std::atomic<uint64_t> frames_{0};
    int width_ = 240;
    int height_ = 160;
    int stride_ = 241;
    bool borderOn_ = false;
    std::mutex frameMutex_;
    uint8_t front_[4 * 256 * 224] = {};
};

// GBA 按键位（与 VBA 传统掩码一致，核心内部就是这个位序）
enum : uint32_t {
    kKeyA = 1u << 0,
    kKeyB = 1u << 1,
    kKeySelect = 1u << 2,
    kKeyStart = 1u << 3,
    kKeyRight = 1u << 4,
    kKeyLeft = 1u << 5,
    kKeyUp = 1u << 6,
    kKeyDown = 1u << 7,
    kKeyR = 1u << 8,
    kKeyL = 1u << 9,
};

}  // namespace vbam
