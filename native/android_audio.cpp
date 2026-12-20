// AAudio 输出：独占一个回调线程，从环形缓冲里取 16bit 立体声，取不到就补静音。
#include <aaudio/AAudio.h>
#include <android/log.h>
#include <atomic>
#include <cstring>

#include "host.h"

namespace {

AAudioStream* g_stream = nullptr;
std::atomic<bool> g_running{false};

aaudio_data_callback_result_t onAudioData(AAudioStream*, void* audio, void*, int32_t frames)
{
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
    if (g_running.load()) return true;

    AAudioStreamBuilder* builder = nullptr;
    if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) return false;

    AAudioStreamBuilder_setDirection(builder, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSampleRate(builder, sampleRate);
    AAudioStreamBuilder_setChannelCount(builder, 2);
    AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setDataCallback(builder, onAudioData, nullptr);
    AAudioStreamBuilder_setErrorCallback(builder, onAudioError, nullptr);

    const aaudio_result_t rc = AAudioStreamBuilder_openStream(builder, &g_stream);
    AAudioStreamBuilder_delete(builder);
    if (rc != AAUDIO_OK || !g_stream) {
        __android_log_print(ANDROID_LOG_ERROR, "vbamcore", "openStream failed %d", rc);
        g_stream = nullptr;
        return false;
    }

    if (AAudioStream_requestStart(g_stream) != AAUDIO_OK) {
        AAudioStream_close(g_stream);
        g_stream = nullptr;
        return false;
    }
    g_running.store(true);
    return true;
}

void stopAudio()
{
    if (!g_stream) return;
    AAudioStream_requestStop(g_stream);
    AAudioStream_close(g_stream);
    g_stream = nullptr;
    g_running.store(false);
}

}  // namespace vbam
