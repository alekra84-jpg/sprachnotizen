// Schlanke JNI-Schicht zu whisper.cpp: initContext, transcribe, freeContext.
#include <jni.h>
#include <string>
#include <android/log.h>
#include <dlfcn.h>
#include <mutex>
#include "whisper.h"
#include "ggml-backend.h"

#define TAG "WhisperJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

static void log_cb(ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN) LOGW("%s", text);
}

// CPU-Variante von ggml laden (libggml-cpu-android_armv*.so neben dieser Bibliothek): ggml wählt
// die schnellste, die der Prozessor kann. Einmal je Prozess.
static void load_backends() {
    static std::once_flag once;
    std::call_once(once, [] {
        Dl_info info{};
        std::string dir;
        if (dladdr(reinterpret_cast<void *>(&load_backends), &info) && info.dli_fname) {
            dir = info.dli_fname;
            dir = dir.substr(0, dir.find_last_of('/'));
        }
        ggml_backend_load_all_from_path(dir.empty() ? nullptr : dir.c_str());
        for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
            ggml_backend_dev_t d = ggml_backend_dev_get(i);
            LOGI("Backend %s (%s) aus %s", ggml_backend_dev_name(d), ggml_backend_dev_description(d), dir.c_str());
        }
    });
}

extern "C" JNIEXPORT jlong JNICALL
Java_de_sprachnotizen_app_whisper_WhisperLib_initContext(JNIEnv *env, jobject, jstring modelPath) {
    whisper_log_set(log_cb, nullptr);
    load_backends();
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(path, cp);
    LOGI("Modell %s: %s", path, ctx ? "geladen" : "FEHLER");
    env->ReleaseStringUTFChars(modelPath, path);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_de_sprachnotizen_app_whisper_WhisperLib_freeContext(JNIEnv *, jobject, jlong ctx) {
    if (ctx) whisper_free(reinterpret_cast<whisper_context *>(ctx));
}

// Liefert den erkannten Text (Segmente aneinandergehängt) oder null bei Fehler.
extern "C" JNIEXPORT jstring JNICALL
Java_de_sprachnotizen_app_whisper_WhisperLib_transcribe(JNIEnv *env, jobject, jlong ctxPtr, jfloatArray samples,
                                                        jint threads, jstring language, jstring prompt) {
    auto *ctx = reinterpret_cast<whisper_context *>(ctxPtr);
    if (!ctx) return nullptr;

    const char *lang = env->GetStringUTFChars(language, nullptr);
    const char *prm = prompt ? env->GetStringUTFChars(prompt, nullptr) : nullptr;

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads;
    p.language = lang;
    p.translate = false;
    p.no_timestamps = true;
    p.single_segment = false;
    p.no_context = true;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.suppress_blank = true;
    p.suppress_nst = true;           // Nicht-Sprache-Tokens („[Musik]“, „*räusper*“) unterdrücken
    p.initial_prompt = prm;

    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    int rc = whisper_full(ctx, p, data, n);
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);

    std::string text;
    if (rc == 0) {
        int segs = whisper_full_n_segments(ctx);
        for (int i = 0; i < segs; i++) text += whisper_full_get_segment_text(ctx, i);
    } else {
        LOGW("whisper_full fehlgeschlagen: %d", rc);
    }
    env->ReleaseStringUTFChars(language, lang);
    if (prm) env->ReleaseStringUTFChars(prompt, prm);
    if (rc != 0) return nullptr;
    return env->NewStringUTF(text.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_de_sprachnotizen_app_whisper_WhisperLib_systemInfo(JNIEnv *env, jobject) {
    load_backends();
    return env->NewStringUTF(whisper_print_system_info());
}
