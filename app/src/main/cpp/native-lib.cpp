#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <cstdarg>
#include <cstdio>
#include <cmath>
#include <ctime>
#include <algorithm>
#include <dlfcn.h>
#include <sys/time.h>
#include <android/log.h>
#include "llama.h"

#define LOG_TAG "LlamaJNI"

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

// === Безопасное получение выходной размерности эмбеддингов ===
// llama_model_n_embd_out есть только в llama.cpp >= b7628 [[40]].
// Если её нет в собранной библиотеке — фолбэк на llama_model_n_embd
// (в старых версиях буфер эмбеддингов и так имел размер n_embd).
typedef int32_t (*n_embd_out_fn_t)(const llama_model *);
static n_embd_out_fn_t resolve_n_embd_out(void) {
    static n_embd_out_fn_t fn = nullptr;
    static bool checked = false;
    if (!checked) {
        fn = (n_embd_out_fn_t)dlsym(RTLD_DEFAULT, "llama_model_n_embd_out");
        checked = true;
    }
    return fn;
}
static int embed_out_dim(const llama_model *model) {
    int dim = 0;
    n_embd_out_fn_t fn = resolve_n_embd_out();
    if (fn) dim = fn(model);
    if (dim <= 0) dim = llama_model_n_embd(model);
    return dim;
}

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
        std::string out = std::string("system\n") + systemStr + "\n";
        for (int i = 1; i < (int)chat_msgs.size(); i++) {
            out += std::string(chat_msgs[i].role) + "\n" + chat_msgs[i].content + "\n";
        }
        if (addAssistantPrefix) out += "assistant\n";
        LOGI("No chat template, using simple fallback");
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

    // === ОЧИСТКА КЭША (исправлено: seq_id = 0, а не -1) ===
    llama_synchronize(ctx);
    llama_memory_seq_rm(llama_get_memory(ctx), 0, 0, -1);
    LOGI("KV cache cleared for seq 0");

    // Декодируем промпт кусками
    const int n_batch = (int)llama_n_batch(ctx);
    int n_done = 0;
    bool decode_ok = true;
    while (n_done < n_tokens && decode_ok) {
        int chunk = std::min(n_batch, n_tokens - n_done);
        llama_batch pb = llama_batch_init(chunk, 0, 1);
        pb.n_tokens = chunk;
        for (int i = 0; i < chunk; i++) {
            int t = n_done + i;
            pb.token[i] = tokens[t];
            pb.pos[i] = t;
            pb.n_seq_id[i] = 1;
            pb.seq_id[i][0] = 0;
            pb.logits[i] = (t == n_tokens - 1);
        }
        if (llama_decode(ctx, pb) != 0) { LOGE("llama_decode failed on prompt chunk at %d", n_done); decode_ok = false; }
        llama_batch_free(pb);
        n_done += chunk;
    }
    if (!decode_ok) { env->CallVoidMethod(callback, onCompleteMethod); return; }
    LOGI("Prompt decoded OK (%d tokens)", n_tokens);

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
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
        if (generated % 50 == 0) LOGI("Generated %d tokens so far...", generated);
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

// ==================== EMBEDDINGS ====================
extern "C" JNIEXPORT jlong JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_loadEmbedModel(JNIEnv *env, jobject, jstring modelPath, jint nThreads) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    if (!g_backend_initialized) {
        llama_backend_init();
        g_backend_initialized = true;
        LOGI("Backend initialized (embed)");
    }
    LOGI("Loading embed model: %s (threads=%d)", path, nThreads);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model *model = llama_model_load_from_file(path, mp);
    env->ReleaseStringUTFChars(modelPath, path);
    if (model == nullptr) { LOGE("Failed to load embed model"); return 0; }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = 2048;
    cp.n_threads = nThreads;
    cp.n_threads_batch = nThreads;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.embeddings = true;   // ← ключевой флаг!
    llama_context *ctx = llama_init_from_model(model, cp);
    if (ctx == nullptr) { LOGE("Failed to create embed ctx"); llama_model_free(model); return 0; }

    ModelContext *mc = new ModelContext{model, ctx, 2048};
    LOGI("Embed model loaded OK, dim=%d, pooling=%d, n_embd_out_fn=%s",
         embed_out_dim(model), (int)llama_pooling_type(ctx),
         resolve_n_embd_out() ? "yes" : "no(fallback n_embd)");
    return reinterpret_cast<jlong>(mc);
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_embedText(JNIEnv *env, jobject, jlong contextPtr, jstring text) {
    if (contextPtr == 0) return nullptr;
    ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
    llama_context *ctx = mc->ctx;
    const llama_vocab *vocab = llama_model_get_vocab(mc->model);

    const char *chars = env->GetStringUTFChars(text, nullptr);
    std::string s(chars);
    env->ReleaseStringUTFChars(text, chars);

    std::vector<llama_token> tokens(s.length() + 8);
    int n = llama_tokenize(vocab, s.c_str(), s.length(), tokens.data(), tokens.size(), true, true);
    if (n < 0) { tokens.resize(-n); n = llama_tokenize(vocab, s.c_str(), s.length(), tokens.data(), tokens.size(), true, true); }
    if (n <= 0) return nullptr;
    if (n > mc->n_ctx - 4) n = mc->n_ctx - 4;
    tokens.resize(n);

    llama_memory_seq_rm(llama_get_memory(ctx), 0, 0, -1);

    llama_batch batch = llama_batch_init(n, 0, 1);
    batch.n_tokens = n;
    for (int i = 0; i < n; i++) {
        batch.token[i] = tokens[i];
        batch.pos[i] = i;
        batch.n_seq_id[i] = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i] = (i == n - 1);
    }
    if (llama_decode(ctx, batch) != 0) { LOGE("embed decode failed"); llama_batch_free(batch); return nullptr; }
    llama_batch_free(batch);

    // Для embeddinggemma pooling=mean → берём seq-эмбеддинги; fallback'и на случай NONE
    const float *emb = llama_get_embeddings_seq(ctx, 0);
    if (emb == nullptr) emb = llama_get_embeddings_ith(ctx, 0);
    if (emb == nullptr) emb = llama_get_embeddings(ctx);
    if (emb == nullptr) { LOGE("No embeddings returned"); return nullptr; }

    int dim = embed_out_dim(mc->model);
    if (dim <= 0) { LOGE("Invalid embed dim"); return nullptr; }

    // L2-нормализация: тогда поиск = просто скалярное произведение
    std::vector<float> out(dim);
    float norm = 0;
    for (int i = 0; i < dim; i++) norm += emb[i] * emb[i];
    norm = sqrtf(norm);
    if (norm < 1e-8f) norm = 1.0f;
    for (int i = 0; i < dim; i++) out[i] = emb[i] / norm;

    jfloatArray arr = env->NewFloatArray(dim);
    env->SetFloatArrayRegion(arr, 0, dim, out.data());
    return arr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_embedDim(JNIEnv *, jobject, jlong contextPtr) {
    if (contextPtr == 0) return 0;
    ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
    return embed_out_dim(mc->model);
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_freeEmbedModel(JNIEnv *, jobject, jlong contextPtr) {
    if (contextPtr != 0) {
        ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
        LOGI("Freeing embed model");
        if (mc->ctx) llama_free(mc->ctx);
        if (mc->model) llama_model_free(mc->model);
        delete mc;
        // llama_backend_free НЕ трогаем — основная модель ещё жива!
    }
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
