#include <jni.h>
#include <string>
#include <vector>
#include <android/log.h>
#include "llama.h"

#define LOG_TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

struct ModelContext {
    llama_model *model;
    llama_context *ctx;
};

static bool g_backend_initialized = false;

extern "C" JNIEXPORT jlong JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_loadModel(
    JNIEnv *env, jobject,
    jstring modelPath,
    jint nThreads,
    jint ctxSize,
    jint nGpuLayers,
    jint nBatch,
    jint nUBatch
) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);

    if (!g_backend_initialized) {
        llama_backend_init();
        g_backend_initialized = true;
        LOGI("Backend initialized");
    }

    LOGI("Loading model: %s (threads=%d, ctx=%d, gpu=%d, batch=%d, ubatch=%d)",
         path, nThreads, ctxSize, nGpuLayers, nBatch, nUBatch);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = nGpuLayers;

    // b3835: llama_load_model_from_file
    llama_model *model = llama_load_model_from_file(path, mparams);
    if (model == nullptr) {
        LOGE("Failed to load model");
        env->ReleaseStringUTFChars(modelPath, path);
        return 0;
    }

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = ctxSize;
    cparams.n_threads = nThreads;
    cparams.n_threads_batch = nThreads;
    cparams.n_batch = nBatch;
    cparams.n_ubatch = nUBatch;

    // b3835: llama_new_context_with_model
    llama_context *ctx = llama_new_context_with_model(model, cparams);
    env->ReleaseStringUTFChars(modelPath, path);

    if (ctx == nullptr) {
        LOGE("Failed to create context");
        llama_free_model(model);
        return 0;
    }

    ModelContext *mc = new ModelContext{model, ctx};
    LOGI("Model loaded OK");
    return reinterpret_cast<jlong>(mc);
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_generateStream(
    JNIEnv *env, jobject,
    jlong contextPtr,
    jstring prompt,
    jint maxTokens,
    jfloat temperature,
    jint topK,
    jfloat topP,
    jobject callback
) {
    if (contextPtr == 0) {
        LOGE("Null context");
        return;
    }

    ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
    llama_context *ctx = mc->ctx;
    llama_model *model = mc->model;

    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onTokenMethod = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");
    jmethodID onCompleteMethod = env->GetMethodID(cbClass, "onComplete", "()V");

    const char *promptChars = env->GetStringUTFChars(prompt, nullptr);
    std::string promptStr(promptChars);
    env->ReleaseStringUTFChars(prompt, promptChars);

    std::vector<llama_token> tokens(promptStr.length() + 128);
    // b3835: llama_tokenize принимает model, а не vocab
    int n_tokens = llama_tokenize(model, promptStr.c_str(), promptStr.length(),
                                  tokens.data(), tokens.size(), true, true);
    if (n_tokens < 0) {
        LOGE("Tokenization failed");
        env->CallVoidMethod(callback, onCompleteMethod);
        return;
    }
    tokens.resize(n_tokens);
    LOGI("Prompt: %d tokens", n_tokens);

    // Промпт-батч
    llama_batch prompt_batch = llama_batch_init(tokens.size(), 0, 1);
    for (int i = 0; i < (int)tokens.size(); i++) {
        prompt_batch.token[i] = tokens[i];
        prompt_batch.pos[i] = i;
        prompt_batch.n_seq_id[i] = 1;
        prompt_batch.seq_id[i][0] = 0;
        prompt_batch.logits[i] = (i == (int)tokens.size() - 1);
    }

    // Сэмплер с настраиваемыми параметрами
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(topK));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(1234));

    if (llama_decode(ctx, prompt_batch) != 0) {
        LOGE("llama_decode failed on prompt");
        llama_batch_free(prompt_batch);
        llama_sampler_free(smpl);
        env->CallVoidMethod(callback, onCompleteMethod);
        return;
    }
    llama_batch_free(prompt_batch);

    int n_pos = tokens.size();

    llama_batch gen_batch = llama_batch_init(1, 0, 1);
    gen_batch.n_seq_id[0] = 1;
    gen_batch.seq_id[0][0] = 0;
    gen_batch.logits[0] = true;

    std::string token_buffer;
    int jni_flush_counter = 0;
    int generated = 0;

    for (int i = 0; i < maxTokens; i++) {
        llama_token id = llama_sampler_sample(smpl, ctx, -1);

        // b3835: llama_token_is_eog принимает model
        if (llama_token_is_eog(model, id)) break;

        char buf[128];
        int n = llama_token_to_piece(model, id, buf, sizeof(buf), 0, true);
        if (n > 0) {
            token_buffer += std::string(buf, n);
            jni_flush_counter++;
            if (jni_flush_counter >= 5 ||
                token_buffer.find(' ') != std::string::npos ||
                token_buffer.find('\n') != std::string::npos) {
                jstring jstr = env->NewStringUTF(token_buffer.c_str());
                env->CallVoidMethod(callback, onTokenMethod, jstr);
                env->DeleteLocalRef(jstr);
                token_buffer.clear();
                jni_flush_counter = 0;
            }
        }

        gen_batch.token[0] = id;
        gen_batch.pos[0] = n_pos;

        if (llama_decode(ctx, gen_batch) != 0) {
            LOGE("llama_decode failed at token %d", i);
            break;
        }
        n_pos++;
        generated++;
    }

    if (!token_buffer.empty()) {
        jstring jstr = env->NewStringUTF(token_buffer.c_str());
        env->CallVoidMethod(callback, onTokenMethod, jstr);
        env->DeleteLocalRef(jstr);
    }

    LOGI("Generated %d tokens", generated);
    env->CallVoidMethod(callback, onCompleteMethod);

    llama_batch_free(gen_batch);
    llama_sampler_free(smpl);
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_freeModel(JNIEnv *, jobject, jlong contextPtr) {
    if (contextPtr != 0) {
        ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
        if (mc->ctx) llama_free(mc->ctx);
        // b3835: llama_free_model (именно так!)
        if (mc->model) llama_free_model(mc->model);
        delete mc;

        if (g_backend_initialized) {
            llama_backend_free();
            g_backend_initialized = false;
        }
    }
}
