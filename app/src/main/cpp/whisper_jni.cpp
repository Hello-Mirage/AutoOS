#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include "whisper.h"

#define LOG_TAG "WhisperJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_minimal_ailauncher_voice_WhisperLib_nativeInitContext(
        JNIEnv *env,
        jobject /* thiz */,
        jstring model_path) {
    const char *path = env->GetStringUTFChars(model_path, nullptr);
    if (path == nullptr) return 0L;

    struct whisper_context_params cparams = whisper_context_default_params();
    struct whisper_context *ctx = whisper_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(model_path, path);

    if (ctx == nullptr) {
        LOGE("Failed to initialize whisper context");
        return 0L;
    }
    LOGI("Initialized whisper context at %p", ctx);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT void JNICALL
Java_com_minimal_ailauncher_voice_WhisperLib_nativeFreeContext(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong context_ptr) {
    if (context_ptr != 0L) {
        auto *ctx = reinterpret_cast<struct whisper_context *>(context_ptr);
        whisper_free(ctx);
    }
}

JNIEXPORT jstring JNICALL
Java_com_minimal_ailauncher_voice_WhisperLib_nativeTranscribe(
        JNIEnv *env,
        jobject /* thiz */,
        jlong context_ptr,
        jfloatArray audio_data,
        jint num_threads) {
    if (context_ptr == 0L || audio_data == nullptr) {
        return env->NewStringUTF("");
    }

    auto *ctx = reinterpret_cast<struct whisper_context *>(context_ptr);
    jsize len = env->GetArrayLength(audio_data);
    if (len <= 0) {
        return env->NewStringUTF("");
    }

    std::vector<float> samples(len);
    env->GetFloatArrayRegion(audio_data, 0, len, samples.data());

    struct whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = num_threads > 0 ? num_threads : 4;
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.single_segment = true;
    params.no_timestamps = true;
    params.language = "auto";

    if (whisper_full(ctx, params, samples.data(), len) != 0) {
        LOGE("whisper_full failed");
        return env->NewStringUTF("");
    }

    std::string result;
    const int n_segments = whisper_full_n_segments(ctx);
    for (int i = 0; i < n_segments; ++i) {
        const char *text = whisper_full_get_segment_text(ctx, i);
        if (text != nullptr) {
            result += text;
        }
    }

    return env->NewStringUTF(result.c_str());
}

} // extern "C"
