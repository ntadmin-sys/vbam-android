// Kotlin ↔ C++ 边界。UI 只认这十几个函数，核心不知道安卓存在。
#include <android/log.h>
#include <jni.h>

#include <cstring>
#include <string>

#include "engine.h"
#include "host.h"

namespace {

vbam::Engine* engineFrom(jlong handle)
{
    return reinterpret_cast<vbam::Engine*>(handle);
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
}  // namespace vbam

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_vbam_player_NativeCore_nativeCreate(JNIEnv*, jobject)
{
    return reinterpret_cast<jlong>(new vbam::Engine());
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
Java_com_vbam_player_NativeCore_nativeResume(JNIEnv*, jobject, jlong handle, jint sampleRate)
{
    if (auto* e = engineFrom(handle)) {
        e->resume();
        vbam::startAudio(sampleRate > 0 ? sampleRate : 48000);
    }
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
    delete engineFrom(handle);
}

JNIEXPORT void JNICALL
Java_com_vbam_player_NativeCore_nativeSetButtons(JNIEnv*, jobject, jlong handle, jint mask)
{
    if (auto* e = engineFrom(handle))
        e->setButtons(static_cast<uint32_t>(mask));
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
JNIEXPORT jstring JNICALL
Java_com_vbam_player_NativeCore_nativeAudioStatus(JNIEnv* env, jobject)
{
    return env->NewStringUTF(vbam::audioStatus().c_str());
}

}  // extern "C"
