// AAudio 输出：独占一个回调线程，从环形缓冲里取 16bit 立体声，取不到就补静音。
//
// 注意 Android 10 及更早的机型走的是 AAudio 的 legacy 通道（底下是 AudioTrack），
// 这条老通道在流停止/断连的瞬间可能带着空指针的 audioData 再回调一次；
// 回调里必须判空，否则就是 SIGSEGV at 0x0（三星 A9 / Android 10 上实测崩过）。
//
// 0.5 起这里多了一件事：把「到底有没有开流成功、开成了什么参数」如实报给界面，
// 因为无声可能来自两种完全不同的原因（核心没出样本 / 开流失败），必须能在屏幕上区分。
#include <aaudio/AAudio.h>
#include <android/log.h>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>

#include "host.h"

namespace {

AAudioStream* g_stream = nullptr;
std::atomic<bool> g_running{false};
std::mutex g_streamMutex;

// 诊断信息：openResult 为最后一次开流的返回值，rate/channels 是流真正的参数，
// started 表示 requestStart 之后流确实进了 STARTED。
std::atomic<int> g_openResult{0};
std::atomic<int> g_streamState{AAUDIO_STREAM_STATE_UNINITIALIZED};
std::atomic<int> g_actualRate{0};
std::atomic<int> g_actualChannels{0};
std::atomic<int> g_framesPerBurst{0};
std::atomic<int> g_attempts{0};
std::atomic<int> g_lastError{0};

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
    g_lastError.store(error);
    __android_log_print(ANDROID_LOG_WARN, "vbamcore", "AAudio error %d", error);
}

// 打开并启动一条流；失败返回 nullptr。
AAudioStream* openOnce(int rate, aaudio_performance_mode_t mode)
{
    AAudioStreamBuilder* builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return nullptr;

    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSampleRate(builder, rate);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setPerformanceMode(builder, mode);
    AAudioStreamBuilder_setDataCallback(builder, onAudioData, nullptr);
    AAudioStreamBuilder_setErrorCallback(builder, onAudioError, nullptr);

    AAudioStream* stream = nullptr;
    aaudio_result_t rc = AAudioStreamBuilder_openStream(builder, &stream);
    AAudioStreamBuilder_delete(builder);
    g_openResult.store(rc);
    if (rc != AAUDIO_OK || stream == nullptr) {
        __android_log_print(ANDROID_LOG_ERROR, "vbamcore",
                            "openStream rate=%d mode=%d failed %d", rate, (int)mode, rc);
        if (stream) AAudioStream_close(stream);
        return nullptr;
    }

    const int actualRate = AAudioStream_getSampleRate(stream);
    const int actualCh = AAudioStream_getChannelCount(stream);
    const int burst = AAudioStream_getFramesPerBurst(stream);
    const int capacity = AAudioStream_getBufferCapacityInFrames(stream);
    __android_log_print(ANDROID_LOG_INFO, "vbamcore",
                        "stream ok rate=%d ch=%d burst=%d cap=%d mode=%d",
                        actualRate, actualCh, burst, capacity, (int)mode);

    // 缓冲给到两个 burst，够稳又不会拖太久；失败也不影响出声
    AAudioStream_setBufferSizeInFrames(stream, burst > 0 ? burst * 2 : 0);

    if (AAudioStream_requestStart(stream) != AAUDIO_OK) {
        __android_log_print(ANDROID_LOG_ERROR, "vbamcore", "requestStart failed");
        AAudioStream_close(stream);
        return nullptr;
    }

    // requestStart 只是排队，真正开没开起来要等状态迁移
    aaudio_stream_state_t state = AAUDIO_STREAM_STATE_STARTING;
    const aaudio_result_t wait =
        AAudioStream_waitForStateChange(stream, state, &state, 300 * 1000 * 1000LL);
    g_streamState.store(state);
    if (state != AAUDIO_STREAM_STATE_STARTED) {
        __android_log_print(ANDROID_LOG_ERROR, "vbamcore",
                            "stream did not start (wait=%d state=%d)", wait, (int)state);
        AAudioStream_close(stream);
        return nullptr;
    }

    g_actualRate.store(actualRate);
    g_actualChannels.store(actualCh);
    g_framesPerBurst.store(burst);
    return stream;
}

}  // namespace

namespace vbam {

bool startAudio(int sampleRate)
{
    std::lock_guard<std::mutex> lock(g_streamMutex);
    if (g_running.load() && g_stream != nullptr) return true;

    const int wanted = sampleRate > 0 ? sampleRate : 48000;

    // 依次退让：低延迟 48k → 普通 48k → 普通 44.1k（个别老机型的 fast mixer 只认 44.1k）
    struct Attempt { int rate; aaudio_performance_mode_t mode; };
    const Attempt attempts[] = {
        {wanted, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY},
        {wanted, AAUDIO_PERFORMANCE_MODE_NONE},
        {44100, AAUDIO_PERFORMANCE_MODE_NONE},
    };

    AAudioStream* stream = nullptr;
    for (const auto& a : attempts) {
        g_attempts.fetch_add(1);
        stream = openOnce(a.rate, a.mode);
        if (stream) break;
    }

    if (stream == nullptr) {
        g_running.store(false);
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
        g_streamState.store(AAUDIO_STREAM_STATE_CLOSED);
    }
    if (stream == nullptr) return;

    // 先停再关：close 会等回调线程退出，避免回调里还碰旧缓冲
    AAudioStream_requestStop(stream);
    AAudioStream_close(stream);
}

bool audioRunning()
{
    return g_running.load() && g_stream != nullptr;
}

// 给界面看的体检报告：ok/err + 开流返回值 + 实际采样率 + 队列字节数
std::string audioStatus()
{
    char buf[192];
    const int queued = audioRing().availableBytes();
    const int rate = g_actualRate.load();
    const int peak = static_cast<int>(audioStats().peak.load());
    if (audioRunning()) {
        const int state = g_stream == nullptr ? -1 : static_cast<int>(AAudioStream_getState(g_stream));
        std::snprintf(buf, sizeof(buf), "ok:%d:%d:%d:%d", rate > 0 ? rate : 0, queued, state, peak);
    } else {
        std::snprintf(buf, sizeof(buf), "err:%d:%d:%d", g_openResult.load(), g_lastError.load(), peak);
    }
    return std::string(buf);
}

}  // namespace vbam
