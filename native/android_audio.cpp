// AAudio 输出：独占一个回调线程，从环形缓冲里取 16bit 立体声，取不到就补静音。
//
// 注意 Android 10 及更早的机型走的是 AAudio 的 legacy 通道（底下是 AudioTrack），
// 这条老通道在流停止/断连的瞬间可能带着空指针的 audioData 再回调一次；
// 回调里必须判空，否则就是 SIGSEGV at 0x0（三星 A9 / Android 10 上实测崩过）。
#include <aaudio/AAudio.h>
#include <android/log.h>
#include <atomic>
#include <cstring>
#include <mutex>

#include "host.h"

namespace {

AAudioStream* g_stream = nullptr;
std::atomic<bool> g_running{false};
std::mutex g_streamMutex;

// 一次回调最多处理这么多帧（48k 下约 170ms），防止异常的 frameCount 把缓冲写爆
constexpr int32_t kMaxFramesPerCallback = 8192;

aaudio_data_callback_result_t onAudioData(AAudioStream*, void* audio, void*, int32_t frames)
{
    // legacy 通道在停止时会用空 buffer 回调一次，这里直接放行
    if (audio == nullptr || frames <= 0)
        return AAUDIO_CALLBACK_RESULT_CONTINUE;

    if (frames > kMaxFramesPerCallback)
        frames = kMaxFramesPerCallback;

    auto* out = static_cast<int16_t*>(audio);
    const int bytes = frames * 4;  // 16bit × 2ch
    const int got = vbam::audioRing().read(out, bytes);
    if (got < bytes)
        std::memset(reinterpret_cast<uint8_t*>(out) + got, 0, static_cast<size_t>(bytes - got));
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

void onAudioError(AAudioStream*, void* /*userData*/, aaudio_result_t error)
{
    __android_log_print(ANDROID_LOG_WARN, "vbamcore", "AAudio error %d", error);
}

}  // namespace

namespace vbam {

bool startAudio(int sampleRate)
{
    std::lock_guard<std::mutex> lock(g_streamMutex);
    if (g_running.load() && g_stream != nullptr) return true;

    // 优先低延迟；Android 10 的 legacy 通道偶有不支持，退到普通模式再试一次
    const aaudio_performance_mode_t modes[] = {
        AAUDIO_PERFORMANCE_MODE_LOW_LATENCY,
        AAUDIO_PERFORMANCE_MODE_NONE,
    };

    AAudioStream* stream = nullptr;
    aaudio_result_t rc = AAUDIO_ERROR_INTERNAL;

    for (auto mode : modes) {
        AAudioStreamBuilder* builder = nullptr;
        if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) continue;

        AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
        AAudioStreamBuilder_setSampleRate(builder, sampleRate);
        AAudioStreamBuilder_setChannelCount(builder, 2);
        AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
        AAudioStreamBuilder_setPerformanceMode(builder, mode);
        AAudioStreamBuilder_setDataCallback(builder, onAudioData, nullptr);
        AAudioStreamBuilder_setErrorCallback(builder, onAudioError, nullptr);

        stream = nullptr;
        rc = AAudioStreamBuilder_openStream(builder, &stream);
        AAudioStreamBuilder_delete(builder);
        if (rc == AAUDIO_OK && stream != nullptr) break;
        stream = nullptr;
    }

    if (rc != AAUDIO_OK || stream == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, "vbamcore", "openStream failed %d", rc);
        return false;
    }

    if (AAudioStream_requestStart(stream) != AAUDIO_OK) {
        AAudioStream_close(stream);
        return false;
    }

    g_stream = stream;
    g_running.store(true);
    return true;
}

void stopAudio()
{
    AAudioStream* stream = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_streamMutex);
        stream = g_stream;
        g_stream = nullptr;
        g_running.store(false);
    }
    if (stream == nullptr) return;

    // 先停再关：close 会等回调线程退出，避免回调里还碰旧缓冲
    AAudioStream_requestStop(stream);
    AAudioStream_close(stream);
}

}  // namespace vbam
