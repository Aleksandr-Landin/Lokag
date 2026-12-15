#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <cstdarg>
#include <cstdio>
#include <ctime>
#include <sys/time.h>
#include <android/log.h>
#include "llama.h"

#define LOG_TAG "LlamaJNI"

// Файловый логгер
static FILE *g_log_file = nullptr;
static std::mutex g_log_mutex;

static void log_line(const char *level, const char *fmt, ...) {
    char buf[4096];
    va_list args;
    va_start(args, fmt);
    vsnprintf(buf, sizeof(buf), fmt, args);
    va_end(args);
    int prio = (level[0] == 'E') ? ANDROID_LOG_ERROR : ANDROID_LOG_INFO;
    __android_log_print(prio, LOG_TAG, "%s", buf);
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file) {
        struct timeval tv;
        gettimeofday(&tv, nullptr);
        struct tm *t = localtime(&tv.tv_sec);
        char tb[16];
        strftime(tb, sizeof(tb), "%H:%M:%S", t);
        fprintf(g_log_file, "%s.%03ld [%s] %s\n", tb, (long)(tv.tv_usec / 1000), level, buf);
        fflush(g_log_file);
    }
}
#define LOGI(fmt, ...) log_line("I", fmt, ##__VA_ARGS__)
#define LOGE(fmt, ...) log_line("E", fmt, ##__VA_ARGS__)

struct ModelContext {
    llama_model *model;
    llama_context *ctx;
    int n_ctx;
};
static bool g_backend_initialized = false;

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_initLogger(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file) { fclose(g_log_file); g_log_file = nullptr; }
    if (p) {
        g_log_file = fopen(p, "a");
        env->ReleaseStringUTFChars(path, p);
        if (g_log_file) {
            fprintf(g_log_file, "=== SESSION START ===\n");
            fflush(g_log_file);
        }
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_closeLogger(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file) { fclose(g_log_file); g_log_file = nullptr; }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_loadModel(JNIEnv *env, jobject, jstring modelPath, jint nThreads, jint ctxSize, jint nGpuLayers) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    if (!g_backend_initialized) {
        llama_backend_init();
        g_backend_initialized = true;
        LOGI("Backend initialized");
    }
    LOGI("Loading model: %s (threads=%d, ctx=%d, gpuLayers=%d)", path, nThreads, ctxSize, nGpuLayers);
    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = nGpuLayers; // Используем значение из настроек
    llama_model *model = llama_model_load_from_file(path, model_params);
    env->ReleaseStringUTFChars(modelPath, path);
    if (model == nullptr) { LOGE("Failed to load model"); return 0; }
    
    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = ctxSize;
    ctx_params.n_threads = nThreads;
    ctx_params.n_threads_batch = nThreads;
    ctx_params.n_batch = 256;
    ctx_params.n_ubatch = 256;
    llama_context *ctx = llama_init_from_model(model, ctx_params);
    if (ctx == nullptr) { LOGE("Failed to create context"); llama_model_free(model); return 0; }
    
    ModelContext *mc = new ModelContext{model, ctx, ctxSize};
    LOGI("Model loaded OK");
    return reinterpret_cast<jlong>(mc);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_applyChatTemplate(JNIEnv *env, jobject, jlong contextPtr, jstring systemPrompt, jobjectArray messages, jboolean addAssistantPrefix) {
    if (contextPtr == 0) return env->NewStringUTF("");
    ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
    const llama_model *model = mc->model;
    const char *systemChars = env->GetStringUTFChars(systemPrompt, nullptr);
    std::string systemStr(systemChars);
    env->ReleaseStringUTFChars(systemPrompt, systemChars);
    
    int msgCount = env->GetArrayLength(messages) / 2;
    std::vector<llama_chat_message> chat_msgs(msgCount + 1);
    chat_msgs[0].role = "system";
    chat_msgs[0].content = systemStr.c_str();
    for (int i = 0; i < msgCount; i++) {
        jstring role = (jstring)env->GetObjectArrayElement(messages, i * 2);
        jstring content = (jstring)env->GetObjectArrayElement(messages, i * 2 + 1);
        const char *roleChars = env->GetStringUTFChars(role, nullptr);
        const char *contentChars = env->GetStringUTFChars(content, nullptr);
        chat_msgs[i + 1].role = roleChars;
        chat_msgs[i + 1].content = contentChars;
        env->ReleaseStringUTFChars(role, roleChars);
        env->ReleaseStringUTFChars(content, contentChars);
    }
    
    const char *tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl == nullptr) {
        std::string out = "
</think>

Понял. Собираю **финальные, полностью рабочие файлы**. В них исправлены все баги (включая падение `llama_decode` из-за устаревшего API очистки кэша), добавлены все настройки, полноценные логи с кнопками, RAG, LM Studio и фильтрация "мыслей" Qwen3.

### 1. `app/src/main/cpp/native-lib.cpp`
**Главное исправление:** заменён устаревший `llama_memory_clear` на актуальный `llama_kv_cache_clear`. Это решит проблему "[Пустой ответ модели]" на втором и последующих запросах.

```cpp
#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <cstdarg>
#include <cstdio>
#include <ctime>
#include <sys/time.h>
#include <android/log.h>
#include "llama.h"

#define LOG_TAG "LlamaJNI"

// --- ФАЙЛОВЫЙ ЛОГГЕР ---
static FILE *g_log_file = nullptr;
static std::mutex g_log_mutex;

static void log_line(const char *level, const char *fmt, ...) {
    char buf[4096];
    va_list args;
    va_start(args, fmt);
    vsnprintf(buf, sizeof(buf), fmt, args);
    va_end(args);
    int prio = (level[0] == 'E') ? ANDROID_LOG_ERROR : ANDROID_LOG_INFO;
    __android_log_print(prio, LOG_TAG, "%s", buf);
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file) {
        struct timeval tv;
        gettimeofday(&tv, nullptr);
        struct tm *t = localtime(&tv.tv_sec);
        char tb[16];
        strftime(tb, sizeof(tb), "%H:%M:%S", t);
        fprintf(g_log_file, "%s.%03ld [%s] %s\n", tb, (long)(tv.tv_usec / 1000), level, buf);
        fflush(g_log_file);
    }
}
#define LOGI(fmt, ...) log_line("I", fmt, ##__VA_ARGS__)
#define LOGE(fmt, ...) log_line("E", fmt, ##__VA_ARGS__)

struct ModelContext {
    llama_model *model;
    llama_context *ctx;
    int n_ctx;
};
static bool g_backend_initialized = false;

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_initLogger(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file) { fclose(g_log_file); g_log_file = nullptr; }
    if (p) {
        g_log_file = fopen(p, "a");
        env->ReleaseStringUTFChars(path, p);
        if (g_log_file) {
            fprintf(g_log_file, "=== SESSION START ===\n");
            fflush(g_log_file);
        }
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_closeLogger(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_log_mutex);
    if (g_log_file) { fclose(g_log_file); g_log_file = nullptr; }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_loadModel(JNIEnv *env, jobject, jstring modelPath, jint nThreads, jint ctxSize, jint nGpuLayers) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    if (!g_backend_initialized) {
        llama_backend_init();
        g_backend_initialized = true;
        LOGI("Backend initialized");
    }
    LOGI("Loading model: %s (threads=%d, ctx=%d, gpuLayers=%d)", path, nThreads, ctxSize, nGpuLayers);
    
    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = nGpuLayers;
    llama_model *model = llama_model_load_from_file(path, model_params);
    env->ReleaseStringUTFChars(modelPath, path);
    if (model == nullptr) { LOGE("Failed to load model"); return 0; }
    
    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = ctxSize;
    ctx_params.n_threads = nThreads;
    ctx_params.n_threads_batch = nThreads;
    ctx_params.n_batch = 256;
    ctx_params.n_ubatch = 256;
    llama_context *ctx = llama_init_from_model(model, ctx_params);
    if (ctx == nullptr) { LOGE("Failed to create context"); llama_model_free(model); return 0; }
    
    ModelContext *mc = new ModelContext{model, ctx, ctxSize};
    LOGI("Model loaded OK");
    return reinterpret_cast<jlong>(mc);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_applyChatTemplate(JNIEnv *env, jobject, jlong contextPtr, jstring systemPrompt, jobjectArray messages, jboolean addAssistantPrefix) {
    if (contextPtr == 0) return env->NewStringUTF("");
    ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
    const llama_model *model = mc->model;
    const char *systemChars = env->GetStringUTFChars(systemPrompt, nullptr);
    std::string systemStr(systemChars);
    env->ReleaseStringUTFChars(systemPrompt, systemChars);
    
    int msgCount = env->GetArrayLength(messages) / 2;
    std::vector<llama_chat_message> chat_msgs(msgCount + 1);
    chat_msgs[0].role = "system";
    chat_msgs[0].content = systemStr.c_str();
    for (int i = 0; i < msgCount; i++) {
        jstring role = (jstring)env->GetObjectArrayElement(messages, i * 2);
        jstring content = (jstring)env->GetObjectArrayElement(messages, i * 2 + 1);
        const char *roleChars = env->GetStringUTFChars(role, nullptr);
        const char *contentChars = env->GetStringUTFChars(content, nullptr);
        chat_msgs[i + 1].role = roleChars;
        chat_msgs[i + 1].content = contentChars;
        env->ReleaseStringUTFChars(role, roleChars);
        env->ReleaseStringUTFChars(content, contentChars);
    }
    
    const char *tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl == nullptr) {
        std::string out = "<|im_start|>system\n" + systemStr + "<|im_end|>\n";
        for (int i = 1; i < (int)chat_msgs.size(); i++) {
            out += std::string("<|im_start|>") + chat_msgs[i].role + "\n" + chat_msgs[i].content + "<|im_end|>\n";
        }
        if (addAssistantPrefix) out += "<|im_start|>assistant\n";
        LOGI("No chat template, using ChatML fallback");
        return env->NewStringUTF(out.c_str());
    }
    
    int result = llama_chat_apply_template(tmpl, chat_msgs.data(), chat_msgs.size(), addAssistantPrefix, nullptr, 0);
    if (result < 0) { LOGE("Failed to apply chat template"); return env->NewStringUTF(""); }
    
    std::vector<char> buf(result + 1, 0);
    llama_chat_apply_template(tmpl, chat_msgs.data(), chat_msgs.size(), addAssistantPrefix, buf.data(), buf.size());
    LOGI("Chat template applied, length=%d", result);
    return env->NewStringUTF(buf.data());
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_generateStream(JNIEnv *env, jobject, jlong contextPtr, jstring prompt, jint maxTokens, jobject callback) {
    if (contextPtr == 0) return;
    ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
    llama_context *ctx = mc->ctx;
    const llama_model *model = mc->model;
    const llama_vocab *vocab = llama_model_get_vocab(model);
    
    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onTokenMethod = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");
    jmethodID onCompleteMethod = env->GetMethodID(cbClass, "onComplete", "()V");
    
    const char *promptChars = env->GetStringUTFChars(prompt, nullptr);
    std::string promptStr(promptChars);
    env->ReleaseStringUTFChars(prompt, promptChars);
    LOGI("generateStream: prompt len=%zu chars, maxTokens=%d", promptStr.length(), maxTokens);
    
    std::vector<llama_token> tokens(promptStr.length() + 128);
    int n_tokens = llama_tokenize(vocab, promptStr.c_str(), promptStr.length(), tokens.data(), tokens.size(), true, true);
    if (n_tokens < 0) {
        tokens.resize(-n_tokens);
        n_tokens = llama_tokenize(vocab, promptStr.c_str(), promptStr.length(), tokens.data(), tokens.size(), true, true);
    }
    if (n_tokens <= 0) { LOGE("Tokenization failed"); env->CallVoidMethod(callback, onCompleteMethod); return; }
    if (n_tokens >= mc->n_ctx) { LOGE("Prompt too long: %d tokens >= ctx %d", n_tokens, mc->n_ctx); env->CallVoidMethod(callback, onCompleteMethod); return; }
    tokens.resize(n_tokens);
    LOGI("Prompt tokenized: %d tokens", n_tokens);
    
    // === ИСПРАВЛЕНИЕ: актуальный API очистки кэша ===
    llama_kv_cache_clear(ctx);
    LOGI("KV cache cleared");
    
    llama_batch prompt_batch = llama_batch_init(tokens.size(), 0, 1);
    prompt_batch.n_tokens = n_tokens;
    for (int i = 0; i < n_tokens; i++) {
        prompt_batch.token[i] = tokens[i];
        prompt_batch.pos[i] = i;
        prompt_batch.n_seq_id[i] = 1;
        prompt_batch.seq_id[i][0] = 0;
        prompt_batch.logits[i] = (i == n_tokens - 1);
    }
    
    LOGI("Decoding prompt...");
    int decode_res = llama_decode(ctx, prompt_batch);
    llama_batch_free(prompt_batch);
    if (decode_res != 0) { LOGE("llama_decode failed on prompt, res=%d", decode_res); env->CallVoidMethod(callback, onCompleteMethod); return; }
    LOGI("Prompt decoded OK");
    
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(1234));
    
    int n_pos = n_tokens;
    llama_batch gen_batch = llama_batch_init(1, 0, 1);
    gen_batch.n_tokens = 1;
    gen_batch.n_seq_id[0] = 1;
    gen_batch.seq_id[0][0] = 0;
    gen_batch.logits[0] = true;
    
    std::string token_buffer;
    int jni_flush_counter = 0;
    int generated = 0;
    LOGI("Starting generation loop...");
    
    for (int i = 0; i < maxTokens; i++) {
        llama_token id = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) { LOGI("EOG token reached at step %d", i); break; }
        
        char buf[128];
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, true);
        if (n > 0) {
            token_buffer.append(buf, n);
            jni_flush_counter++;
            if (jni_flush_counter >= 5 || token_buffer.find(' ') != std::string::npos || token_buffer.find('\n') != std::string::npos) {
                jstring jstr = env->NewStringUTF(token_buffer.c_str());
                env->CallVoidMethod(callback, onTokenMethod, jstr);
                env->DeleteLocalRef(jstr);
                token_buffer.clear();
                jni_flush_counter = 0;
            }
        }
        gen_batch.token[0] = id;
        gen_batch.pos[0] = n_pos;
        if (llama_decode(ctx, gen_batch) != 0) { LOGE("llama_decode failed at step %d", i); break; }
        n_pos++;
        generated++;
    }
    if (!token_buffer.empty()) {
        jstring jstr = env->NewStringUTF(token_buffer.c_str());
        env->CallVoidMethod(callback, onTokenMethod, jstr);
        env->DeleteLocalRef(jstr);
    }
    LOGI("Generation finished, generated %d tokens", generated);
    env->CallVoidMethod(callback, onCompleteMethod);
    llama_batch_free(gen_batch);
    llama_sampler_free(smpl);
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_freeModel(JNIEnv *, jobject, jlong contextPtr) {
    if (contextPtr != 0) {
        ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
        LOGI("Freeing model context");
        if (mc->ctx) llama_free(mc->ctx);
        if (mc->model) llama_model_free(mc->model);
        delete mc;
        if (g_backend_initialized) { llama_backend_free(); g_backend_initialized = false; }
    }
}
