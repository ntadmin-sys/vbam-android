// 桌面自测程序：证明「去掉 wx/Qt 之后核心仍能出画面」。
// 用法: vbamcli <rom> [帧数] [输出.ppm]
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <thread>
#include <vector>

#include "engine.h"

int main(int argc, char** argv)
{
    if (argc < 2) {
        std::fprintf(stderr, "usage: vbamcli <rom> [frames] [out.ppm]\n");
        return 2;
    }
    const int frames = argc > 2 ? std::atoi(argv[2]) : 120;
    const char* out = argc > 3 ? argv[3] : "frame.ppm";
    const char* battery = argc > 4 ? argv[4] : "";

    // VBAM_RELOAD=1：装载 → 跑几帧 → 销毁 → 再新建引擎重装一次。
    // 这是为了复现「静态 GBA/GB 缓存了已析构 Engine 的 Host 地址」那类野指针崩溃。
    if (std::getenv("VBAM_RELOAD") != nullptr) {
        for (int round = 0; round < 2; ++round) {
            auto e = std::make_unique<vbam::Engine>();
            if (!e->loadRom(argv[1], battery, "")) {
                std::fprintf(stderr, "reload round %d: load failed\n", round);
                return 1;
            }
            e->start();
            const auto until = std::chrono::steady_clock::now() + std::chrono::seconds(20);
            while (e->host().frameSeq() < 20ull && std::chrono::steady_clock::now() < until)
                std::this_thread::sleep_for(std::chrono::milliseconds(2));
            e->stop();
            std::printf("reload round %d ok: frames=%llu audio-calls=%llu peak=%llu\n", round,
                        static_cast<unsigned long long>(e->host().frameSeq()),
                        static_cast<unsigned long long>(vbam::audioStats().calls.load()),
                        static_cast<unsigned long long>(vbam::audioStats().peak.load()));
        }
        return 0;
    }

    vbam::Engine engine;
    // VBAM_LINK=server|client 时跑一遍联机链路，验证 InitLink 不会挂住/崩
    if (const char* lk = std::getenv("VBAM_LINK")) {
        if (std::strcmp(lk, "server") == 0) engine.setLink(1, "", 2);
        else if (std::strcmp(lk, "client") == 0)
            engine.setLink(2, std::getenv("VBAM_LINK_HOST") ? std::getenv("VBAM_LINK_HOST") : "127.0.0.1", 2);
    }
    if (!engine.loadRom(argv[1], battery, "")) {
        std::fprintf(stderr, "load failed: %s\n", argv[1]);
        return 1;
    }
    std::printf("rom ok: %dx%d %s\n", engine.width(), engine.height(),
                engine.isGb() ? "GB" : "GBA");

    engine.start();
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(60);
    while (engine.host().frameSeq() < static_cast<uint64_t>(frames) &&
           std::chrono::steady_clock::now() < deadline)
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    engine.pause();

    const int w = engine.width();
    const int h = engine.height();
    std::vector<uint8_t> rgba(static_cast<size_t>(w) * h * 4);
    engine.host().copyFrame(rgba.data(), w * 4);

    // 非空画面检查：统计不同颜色数
    int distinct = 0;
    uint32_t last = 0xFFFFFFFFu;
    for (int i = 0; i < w * h && distinct < 4096; ++i) {
        const uint32_t px = rgba[i * 4] | (rgba[i * 4 + 1] << 8) | (rgba[i * 4 + 2] << 16);
        if (px != last) {
            ++distinct;
            last = px;
        }
    }

    if (FILE* f = std::fopen(out, "wb")) {
        std::fprintf(f, "P6\n%d %d\n255\n", w, h);
        for (int i = 0; i < w * h; ++i)
            std::fwrite(&rgba[i * 4], 1, 3, f);
        std::fclose(f);
    }

    const auto& st = vbam::audioStats();
    std::printf("frames=%llu distinct-runs=%d written=%s\n",
                static_cast<unsigned long long>(engine.host().frameSeq()), distinct, out);
    std::printf("audio: calls=%llu bytes=%llu peak=%llu\n",
                static_cast<unsigned long long>(st.calls.load()),
                static_cast<unsigned long long>(st.bytes.load()),
                static_cast<unsigned long long>(st.peak.load()));
    engine.stop();
    return 0;
}
