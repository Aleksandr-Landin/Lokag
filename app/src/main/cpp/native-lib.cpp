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
    // Оффлоадим слои на GPU, если указано (99 = все слои)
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
    // Уменьшаем батчи для мобилок, чтобы не забивать память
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

    // 1. Обрабатываем промпт
    llama_batch prompt_batch = llama_batch_init(tokens.size(), 0, 1);
    for (int i = 0; i < tokens.size(); i++) {
        prompt_batch.token[i] = tokens[i];
        prompt_batch.pos[i] = i;
        prompt_batch.n_seq_id[i] = 1;
        prompt_batch.seq_id[i][0] = 0;
        prompt_batch.logits[i] = (i == tokens.size() - 1);
    }

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(1234));

    if (llama_decode(ctx, prompt_batch) != 0) {
        LOGE("llama_decode failed during prompt");
        llama_batch_free(prompt_batch);
        llama_sampler_free(smpl);
        env->CallVoidMethod(callback, onCompleteMethod);
        return;
    }
    llama_batch_free(prompt_batch);

    int n_pos = tokens.size();

    // 2. Генерация токенов (ОПТИМИЗИРОВАНО)
    // Создаем батч для одного токена ОДИН РАЗ вне цикла
    llama_batch gen_batch = llama_batch_init(1, 0, 1);
    gen_batch.n_seq_id[0] = 1;
    gen_batch.seq_id[0][0] = 0;
    gen_batch.logits[0] = true;

    std::string token_buffer; // Буфер для накопления текста перед отправкой в JNI
    int jni_flush_counter = 0;

    for (int i = 0; i < maxTokens; i++) {
        llama_token id = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, id)) break;
        
        char buf[128];
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, true);
        if (n > 0) {
            token_buffer += std::string(buf, n);
            jni_flush_counter++;

            // Отправляем в Kotlin пачками (каждые 5 токенов или если есть пробел/знак препинания)
            if (jni_flush_counter >= 5 || token_buffer.find(' ') != std::string::npos || token_buffer.find('\n') != std::string::npos) {
                jstring jstr = env->NewStringUTF(token_buffer.c_str());
                env->CallVoidMethod(callback, onTokenMethod, jstr);
                env->DeleteLocalRef(jstr);
                token_buffer.clear();
                jni_flush_counter = 0;
            }
        }

        // Обновляем батч и декодируем
        gen_batch.token[0] = id;
        gen_batch.pos[0] = n_pos;

        if (llama_decode(ctx, gen_batch) != 0) {
            break; 
        }
        n_pos++;
    }

    // Отправляем остатки буфера
    if (!token_buffer.empty()) {
        jstring jstr = env->NewStringUTF(token_buffer.c_str());
        env->CallVoidMethod(callback, onTokenMethod, jstr);
        env->DeleteLocalRef(jstr);
    }

    env->CallVoidMethod(callback, onCompleteMethod);

    // Очистка ресурсов
    llama_batch_free(gen_batch);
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
