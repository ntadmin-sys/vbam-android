// 无 GUI 的 VBA-M 主机层：核心通过 EmulatorHost 回调到这里。
#include "host.h"

#include <chrono>
#include <cstdarg>
#include <cstdio>

#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace vbam {

// engine.cpp 提供
Emulator* currentEmulator();
bool currentEmulatorIsGb();

AudioStats& audioStats()
{
    static AudioStats stats;
    return stats;
}

AudioRing& audioRing()
{
    static AudioRing ring;
    return ring;
}

Host::Host()
{
    SetEmulatorHost(this);
}

void Host::Log(const char* text)
{
#ifdef __ANDROID__
    __android_log_write(3 /*ANDROID_LOG_DEBUG*/, "vbamcore", text);
#else
    std::fputs(text, stderr);
#endif
}

void Host::Message(int id, const char* text)
{
    Log(text);
    (void)id;
}

void Host::SetTitle(const char* title)
{
    (void)title;
}

void Host::Frame()
{
    frames_.fetch_add(1, std::memory_order_release);
}

void Host::TenFrames() {}

uint32_t Host::ReadJoypad(int which)
{
    return which <= 0 ? buttons_.load(std::memory_order_relaxed) : 0;
}

uint32_t Host::GetClock()
{
    using namespace std::chrono;
    static const auto t0 = steady_clock::now();
    return static_cast<uint32_t>(duration_cast<milliseconds>(steady_clock::now() - t0).count());
}

std::unique_ptr<SoundDriver> Host::SoundInit()
{
    return std::make_unique<RingSoundDriver>();
}

// 核心每画完一帧调一次：把 g_pix 拷成紧凑 RGBA。
// 用 __LIBRETRO__ 配置编译时，核心按「无内边距」写：第 y 行从 stride*y 开始、stride = 宽
// （非 libretro 配置才是「上面多一行、每行多一像素」的 241/161 布局）。
void Host::DrawScreen()
{
    Emulator* emu = currentEmulator();
    if (!emu || !emu->g_pix) return;
    const int w = width_;
    const int h = height_;
    const int stride = stride_;
    const uint32_t* src = reinterpret_cast<const uint32_t*>(emu->g_pix);
    {
        std::lock_guard<std::mutex> lock(frameMutex_);
        for (int y = 0; y < h; ++y)
            std::memcpy(front_ + static_cast<size_t>(y) * w * 4,
                        src + static_cast<size_t>(y) * stride,
                        static_cast<size_t>(w) * 4);
    }
    seq_.fetch_add(1, std::memory_order_release);
}

bool Host::copyFrame(uint8_t* dst, int dstStride)
{
    if (!dst) return false;
    std::lock_guard<std::mutex> lock(frameMutex_);
    const int rowBytes = width_ * 4;
    for (int y = 0; y < height_; ++y)
        std::memcpy(dst + static_cast<size_t>(y) * dstStride,
                    front_ + static_cast<size_t>(y) * rowBytes,
                    static_cast<size_t>(rowBytes));
    return true;
}

}  // namespace vbam
