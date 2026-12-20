// Kotlin ↔ C++ 边界。UI 只认这十几个函数，核心不知道安卓存在。
#include <android/log.h>
#include <jni.h>

#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <unordered_set>
#include <vector>

#include "engine.h"
#include "host.h"

namespace {

// 活着的引擎句柄登记表。UI 层可能比原生对象活得久（退出游戏时先 nativeDestroy，
// 随后 Compose 的 onDispose 还会调一次 releaseAll），所以每个 JNI 入口都必须先确认
// 句柄还在表里，不能直接 reinterpret_cast 就当有效指针用。
std::mutex g_registryMutex;
std::unordered_set<vbam::Engine*> g_engines;

vbam::Engine* engineFrom(jlong handle)
{
    if (handle == 0) return nullptr;
    auto* e = reinterpret_cast<vbam::Engine*>(handle);
    std::lock_guard<std::mutex> lock(g_registryMutex);
    return g_engines.count(e) != 0 ? e : nullptr;
}

void registerEngine(vbam::Engine* e)
{
    std::lock_guard<std::mutex> lock(g_registryMutex);
    g_engines.insert(e);
}

void unregisterEngine(vbam::Engine* e)
{
    std::lock_guard<std::mutex> lock(g_registryMutex);
    g_engines.erase(e);
}

std::string jstr(JNIEnv* env, jstring s)
{
    if (!s) return {};
    const char* utf = env->GetStringUTFChars(s, nullptr);
    std::string out(utf ? utf : "");
    if (utf) env->ReleaseStringUTFChars(s, utf);
    return out;
}

}  // namespace

namespace vbam {
bool startAudio(int sampleRate);
void stopAudio();
bool audioRunning();
std::string audioStatus();
bool coreSoundDriverReady();
}  // namespace vbam

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_vbam_player_NativeCore_nativeCreate(JNIEnv*, jobject)
{
    auto* e = new vbam::Engine();
    registerEngine(e);
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT jintArray JNICALL
Java_com_vbam_player_NativeCore_nativeLoad(JNIEnv* env, jobject, jlong handle, jstring rom,
                                           jstring battery, jstring bios)
{
    auto* engine = engineFrom(handle);
    if (!engine) return nullptr;
    const std::string romPath = jstr(env, rom);
    const std::string batteryPath = jstr(env, battery);
    const std::string biosPath = jstr(env, bios);
    if (!engine->loadRom(romPath, batteryPath, biosPath)) return nullptr;

    jint info[3] = {engine->width(), engine->height(), engine->isGb() ? 1 : 0};
    jintArray out = env->NewIntArray(3);
    env->SetIntArrayRegion(out, 0, 3, info);
    return out;
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeStart(JNIEnv*, jobject, jlong handle)
{
    if (auto* e = engineFrom(handle)) e->start();
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativePause(JNIEnv*, jobject, jlong handle)
{
    if (auto* e = engineFrom(handle)) {
        e->pause();
        vbam::stopAudio();
    }
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeResume(JNIEnv*, jobject, jlong handle, jint)
{
    // 只恢复模拟线程；音频输出由 Kotlin 侧的 AudioTrack 泵负责（见 AudioOutput.kt）
    if (auto* e = engineFrom(handle)) e->resume();
}

// 从环形缓冲取音频给 AudioTrack 泵：返回实际写入 dst 的字节数
JNIEXPORT jint JNICALL
Java_com_vbam_player_NativeCore_nativeReadAudio(JNIEnv* env, jobject, jobject dst, jint maxBytes)
{
    if (!dst || maxBytes <= 0) return 0;
    auto* raw = static_cast<int16_t*>(env->GetDirectBufferAddress(dst));
    const jlong cap = env->GetDirectBufferCapacity(dst);
    if (!raw || cap <= 0) return 0;
    const int limit = static_cast<int>(std::min<jlong>(cap, maxBytes));
    return vbam::audioRing().read(raw, limit & ~3);
}

// 直接往环形缓冲塞一段 1kHz 正弦（不经过模拟器），用来判断「输出通路」还是「核心」的问题
JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativePlayTestTone(JNIEnv*, jobject, jint ms)
{
    int frames = 48000 * (ms > 0 ? ms : 800) / 1000;
    if (frames > 48000 * 3) frames = 48000 * 3;
    std::vector<int16_t> buf(static_cast<size_t>(frames) * 2);
    for (int i = 0; i < frames; ++i) {
        const int16_t v = static_cast<int16_t>(12000.0 * std::sin(2.0 * M_PI * 1000.0 * i / 48000.0));
        buf[static_cast<size_t>(i) * 2] = v;
        buf[static_cast<size_t>(i) * 2 + 1] = v;
    }
    vbam::audioRing().write(reinterpret_cast<const uint16_t*>(buf.data()), frames * 4);
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeStop(JNIEnv*, jobject, jlong handle)
{
    vbam::stopAudio();
    if (auto* e = engineFrom(handle)) e->stop();
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeDestroy(JNIEnv*, jobject, jlong handle)
{
    vbam::stopAudio();
    auto* e = engineFrom(handle);
    if (!e) return;              // 已经销毁过（或句柄无效），什么也不做
    unregisterEngine(e);         // 先从登记表摘掉，后续任何 JNI 调用都会拿到 nullptr
    delete e;
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeSetButtons(JNIEnv*, jobject, jlong handle, jint mask)
{
    if (auto* e = engineFrom(handle))
        e->setButtons(static_cast<uint32_t>(mask));
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeSetVolume(JNIEnv*, jobject, jlong handle, jfloat v)
{
    if (auto* e = engineFrom(handle)) e->setVolume(v);
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeSetLink(JNIEnv* env, jobject, jlong handle, jint role,
                                              jstring host, jint players)
{
    if (auto* e = engineFrom(handle)) {
        std::string h;
        if (host) {
            const char* c = env->GetStringUTFChars(host, nullptr);
            if (c) {
                h = c;
                env->ReleaseStringUTFChars(host, c);
            }
        }
        e->setLink(role, h, players);
    }
}

JNIEXPORT jstring JNICALL
Java_com_vbam_player_NativeCore_nativeLinkStatus(JNIEnv* env, jobject, jlong handle)
{
    auto* e = engineFrom(handle);
    const std::string s = e ? e->linkStatus() : std::string("link=off");
    return env->NewStringUTF(s.c_str());
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeSetGbSystem(JNIEnv*, jobject, jlong handle, jint v)
{
    if (auto* e = engineFrom(handle)) e->setGbSystem(v);
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeSetRtc(JNIEnv*, jobject, jlong handle, jboolean on)
{
    if (auto* e = engineFrom(handle)) e->setRtcEnabled(on == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeSetSaveType(JNIEnv*, jobject, jlong handle, jint type,
                                                  jint flashSize)
{
    if (auto* e = engineFrom(handle)) e->setSaveTypeOverride(type, flashSize);
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeSetGbPalette(JNIEnv*, jobject, jlong handle, jint index)
{
    if (auto* e = engineFrom(handle)) e->setGbPalette(index);
}

JNIEXPORT jboolean JNICALL
Java_com_vbam_player_NativeCore_nativeCheatsAdd(JNIEnv* env, jobject, jlong handle, jint kind,
                                                jstring code, jstring desc)
{
    auto* e = engineFrom(handle);
    if (!e) return JNI_FALSE;
    return e->addCheat(kind, jstr(env, code), jstr(env, desc)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeCheatsClear(JNIEnv*, jobject, jlong handle)
{
    if (auto* e = engineFrom(handle)) e->clearCheats();
}

JNIEXPORT jint JNICALL
Java_com_vbam_player_NativeCore_nativeCheatsCount(JNIEnv*, jobject, jlong handle)
{
    auto* e = engineFrom(handle);
    return e ? e->cheatCount() : 0;
}

JNIEXPORT jstring JNICALL
Java_com_vbam_player_NativeCore_nativeSaveDiag(JNIEnv* env, jobject, jlong handle)
{
    auto* e = engineFrom(handle);
    return env->NewStringUTF(e ? e->saveDiag().c_str() : "no engine");
}

JNIEXPORT jstring JNICALL
Java_com_vbam_player_NativeCore_nativeDiagLine(JNIEnv* env, jobject, jlong handle)
{
    auto* e = engineFrom(handle);
    return env->NewStringUTF(e ? e->diagLine().c_str() : "no engine");
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeFormatBattery(JNIEnv*, jobject, jlong handle)
{
    if (auto* e = engineFrom(handle)) e->formatBattery();
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeSetSpeed(JNIEnv*, jobject, jlong handle, jint percent)
{
    if (auto* e = engineFrom(handle)) e->setSpeedPercent(percent);
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeReset(JNIEnv*, jobject, jlong handle)
{
    if (auto* e = engineFrom(handle)) e->reset();
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeFlushBattery(JNIEnv*, jobject, jlong handle)
{
    if (auto* e = engineFrom(handle)) e->flushBattery();
}

JNIEXPORT jlong JNICALL
Java_com_vbam_player_NativeCore_nativeFrameSeq(JNIEnv*, jobject, jlong handle)
{
    auto* e = engineFrom(handle);
    return e ? static_cast<jlong>(e->host().frameSeq()) : 0;
}

// 把最近一帧写进 Kotlin 侧的直接内存（RGBA8888，紧凑排列）
JNIEXPORT jboolean JNICALL
Java_com_vbam_player_NativeCore_nativeCopyFrame(JNIEnv* env, jobject, jlong handle,
                                                jobject buffer, jint stride)
{
    auto* e = engineFrom(handle);
    if (!e || !buffer) return JNI_FALSE;
    auto* dst = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (!dst) return JNI_FALSE;
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    if (capacity < static_cast<jlong>(stride) * e->height()) return JNI_FALSE;
    return e->host().copyFrame(dst, stride) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_vbam_player_NativeCore_nativeSaveState(JNIEnv* env, jobject, jlong handle, jint slot,
                                                jstring dir)
{
    auto* e = engineFrom(handle);
    return (e && e->saveState(slot, jstr(env, dir))) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_vbam_player_NativeCore_nativeLoadState(JNIEnv* env, jobject, jlong handle, jint slot,
                                                jstring dir)
{
    auto* e = engineFrom(handle);
    return (e && e->loadState(slot, jstr(env, dir))) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_vbam_player_NativeCore_nativeAudioQueued(JNIEnv*, jobject)
{
    return vbam::audioRing().availableBytes();
}

// 单独开声：不依赖 Activity 生命周期回调的时序，open() 成功就可以直接开流
JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeStartAudio(JNIEnv*, jobject, jint sampleRate)
{
    vbam::startAudio(sampleRate > 0 ? sampleRate : 48000);
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeStopAudio(JNIEnv*, jobject)
{
    vbam::stopAudio();
}

// "ok:<rate>:<queuedBytes>:<streamState>" 或 "err:<openResult>:<lastError>"
// 核心侧声音驱动是否就位（0 = 走的是空驱动，必然静音）
JNIEXPORT jint JNICALL
Java_com_vbam_player_NativeCore_nativeCoreAudioReady(JNIEnv*, jobject)
{
    return vbam::coreSoundDriverReady() ? 1 : 0;
}

// 丢弃积压的音频（抖动缓冲收敛用）
JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeDropAudio(JNIEnv*, jobject, jint bytes)
{
    vbam::audioRing().skip(bytes);
}

// 取走「上次清零以来核心写进来的最大采样绝对值」：0 说明核心压根没出声
JNIEXPORT jint JNICALL
Java_com_vbam_player_NativeCore_nativeTakePeak(JNIEnv*, jobject)
{
    return static_cast<jint>(vbam::audioStats().peak.exchange(0));
}

JNIEXPORT jstring JNICALL
Java_com_vbam_player_NativeCore_nativeAudioStatus(JNIEnv* env, jobject)
{
    return env->NewStringUTF(vbam::audioStatus().c_str());
}

}  // extern "C"
