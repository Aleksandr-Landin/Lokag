#include <jni.h>
#include <string>
#include <vector>
#include <android/log.h>
#include "llama.h"

#define LOG_TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern "C" JNIEXPORT jlong JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_loadModel(JNIEnv *env, jobject, jstring modelPath, jint nThreads, jint ctxSize, jint nGpuLayers) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    llama_backend_init();

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = nGpuLayers;

    llama_model *model = llama_model_load_from_file(path, model_params);
    if (model == nullptr) {
        LOGE("Failed to load model");
        env->ReleaseStringUTFChars(modelPath, path);
        return 0;
    }

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = ctxSize;
    ctx_params.n_threads = nThreads;
    ctx_params.n_batch = 256;
    ctx_params.n_ubatch = 256;

    llama_context *ctx = llama_init_from_model(model, ctx_params);
    env->ReleaseStringUTFChars(modelPath, path);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_generateStream(JNIEnv *env, jobject, jlong contextPtr, jstring prompt, jint maxTokens, jobject callback) {
    if (contextPtr == 0) return;
    llama_context *ctx = reinterpret_cast<llama_context *>(contextPtr);
    const llama_model *model = llama_get_model(ctx);
    const llama_vocab *vocab = llama_model_get_vocab(model);

    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onTokenMethod = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");
    jmethodID onCompleteMethod = env->GetMethodID(cbClass, "onComplete", "()V");

    const char *promptChars = env->GetStringUTFChars(prompt, nullptr);
    std::string promptStr(promptChars);
    env->ReleaseStringUTFChars(prompt, promptChars);

    std::vector<llama_token> tokens(promptStr.length() + 128);
    int n_tokens = llama_tokenize(vocab, promptStr.c_str(), promptStr.length(), tokens.data(), tokens.size(), true, true);

    if (n_tokens < 0) {
        env->CallVoidMethod(callback, onCompleteMethod);
        return;
    }
    tokens.resize(n_tokens);

    // --- НОВЫЙ API: Обработка промпта ---
    llama_batch_ext *prompt_batch = llama_batch_ext_init(ctx);
    if (!prompt_batch) {
        LOGE("Failed to init prompt batch");
        env->CallVoidMethod(callback, onCompleteMethod);
        return;
    }

    for (int i = 0; i < tokens.size(); i++) {
        int32_t idx = llama_batch_ext_add_token(prompt_batch, 0, tokens[i]);
        if (idx < 0) {
            LOGE("Failed to add token to prompt batch: %d", idx);
            llama_batch_ext_free(prompt_batch);
            env->CallVoidMethod(callback, onCompleteMethod);
            return;
        }
        llama_pos pos = i;
        llama_batch_ext_set_pos(prompt_batch, idx, &pos);
        // Устанавливаем logits для последнего токена, чтобы получить предсказание
        llama_batch_ext_set_output_logits(prompt_batch, idx, (i == tokens.size() - 1));
    }

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(1234));

    if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, prompt_batch) != 0) {
        LOGE("llama_process failed during prompt");
        llama_batch_ext_free(prompt_batch);
        llama_sampler_free(smpl);
        env->CallVoidMethod(callback, onCompleteMethod);
        return;
    }
    llama_batch_ext_free(prompt_batch);

    int n_pos = tokens.size();

    // --- НОВЫЙ API: Генерация токенов ---
    std::string token_buffer;
    int jni_flush_counter = 0;

    for (int i = 0; i < maxTokens; i++) {
        llama_token id = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) break;

        char buf[128];
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, true);
        if (n > 0) {
            token_buffer += std::string(buf, n);
            jni_flush_counter++;

            if (jni_flush_counter >= 5 || token_buffer.find(' ') != std::string::npos || token_buffer.find('\n') != std::string::npos) {
                jstring jstr = env->NewStringUTF(token_buffer.c_str());
                env->CallVoidMethod(callback, onTokenMethod, jstr);
                env->DeleteLocalRef(jstr);
                token_buffer.clear();
                jni_flush_counter = 0;
            }
        }

        // Создаем батч для одного токена (можно оптимизировать, но для одного токена это нормально)
        llama_batch_ext *gen_batch = llama_batch_ext_init(ctx);
        if (!gen_batch) break;

        int32_t idx = llama_batch_ext_add_token(gen_batch, 0, id);
        if (idx < 0) {
            llama_batch_ext_free(gen_batch);
            break;
        }
        llama_pos pos = n_pos;
        llama_batch_ext_set_pos(gen_batch, idx, &pos);
        llama_batch_ext_set_output_logits(gen_batch, idx, true);

        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, gen_batch) != 0) {
            llama_batch_ext_free(gen_batch);
            break;
        }
        llama_batch_ext_free(gen_batch);
        n_pos++;
    }

    if (!token_buffer.empty()) {
        jstring jstr = env->NewStringUTF(token_buffer.c_str());
        env->CallVoidMethod(callback, onTokenMethod, jstr);
        env->DeleteLocalRef(jstr);
    }

    env->CallVoidMethod(callback, onCompleteMethod);
    llama_sampler_free(smpl);
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_freeModel(JNIEnv *, jobject, jlong contextPtr) {
    if (contextPtr != 0) {
        llama_context *ctx = reinterpret_cast<llama_context *>(contextPtr);
        llama_free(ctx);
        llama_backend_free();
    }
}
