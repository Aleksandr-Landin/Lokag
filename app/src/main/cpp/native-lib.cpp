#include <jni.h>
#include <string>
#include <vector>
#include <android/log.h>
#include "llama.h"

#define LOG_TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

extern "C" JNIEXPORT jlong JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_loadModel(JNIEnv *env, jobject, jstring modelPath, jint nThreads, jint ctxSize) {
    const char *path = env->GetStringUTFChars(modelPath, nullptr);
    llama_backend_init();
    llama_model_params model_params = llama_model_default_params();
    
    // ✅ ИСПРАВЛЕНО: новое имя функции
    llama_model *model = llama_model_load_from_file(path, model_params);
    if (model == nullptr) {
        LOGE("Failed to load model");
        env->ReleaseStringUTFChars(modelPath, path);
        return 0;
    }

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = ctxSize;
    ctx_params.n_threads = nThreads;
    ctx_params.n_batch = 512;
    ctx_params.n_ubatch = 512;

    // ✅ ИСПРАВЛЕНО: используем llama_init_from_model
    llama_context *ctx = llama_init_from_model(model, ctx_params);
    env->ReleaseStringUTFChars(modelPath, path);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_generateStream(JNIEnv *env, jobject, jlong contextPtr, jstring prompt, jint maxTokens, jobject callback) {
    if (contextPtr == 0) return;
    llama_context *ctx = reinterpret_cast<llama_context *>(contextPtr);
    const llama_model *model = llama_get_model(ctx);
    const llama_vocab *vocab = llama_model_get_vocab(model); // ✅ ИСПРАВЛЕНО: получаем словарь

    const char *promptChars = env->GetStringUTFChars(prompt, nullptr);
    std::string promptStr(promptChars);
    env->ReleaseStringUTFChars(prompt, promptChars);

    std::vector<llama_token> tokens;
    int n_max = promptStr.length() + 128;
    tokens.resize(n_max);
    // ✅ ИСПРАВЛЕНО: передаем vocab вместо model
    int n_tokens = llama_tokenize(vocab, promptStr.c_str(), promptStr.length(), tokens.data(), tokens.size(), true, true);
    if (n_tokens < 0) return;
    tokens.resize(n_tokens);

    auto sparams = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(0.7f));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    // ✅ ИСПРАВЛЕНО: добавлен обязательный второй аргумент (min_keep)
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(1234));

    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onTokenMethod = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");

    int n_pos = 0;
    // ✅ ИСПРАВЛЕНО: убраны лишние аргументы (n_pos, 0)
    if (llama_decode(ctx, llama_batch_get_one(tokens.data(), tokens.size())) != 0) {
        return;
    }
    n_pos += tokens.size();

    for (int i = 0; i < maxTokens; i++) {
        llama_token id = llama_sampler_sample(smpl, ctx, -1);
        // ✅ ИСПРАВЛЕНО: проверяем конец генерации через словарь
        if (llama_vocab_is_eog(vocab, id)) break;
        
        char buf[128];
        // ✅ ИСПРАВЛЕНО: передаем vocab
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, true);
        if (n > 0) {
            std::string tokenStr(buf, n);
            jstring jstr = env->NewStringUTF(tokenStr.c_str());
            env->CallVoidMethod(callback, onTokenMethod, jstr);
            env->DeleteLocalRef(jstr);
        }

        // ✅ ИСПРАВЛЕНО: упрощен вызов для одного токена
        llama_batch batch = llama_batch_get_one(&id, 1);
        if (llama_decode(ctx, batch) != 0) break;
        n_pos++;
    }

    llama_sampler_free(smpl);
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_freeModel(JNIEnv *, jobject, jlong contextPtr) {
    if (contextPtr != 0) {
        llama_context *ctx = reinterpret_cast<llama_context *>(contextPtr);
        // ✅ ИСПРАВЛЕНО: контекст освобождается отдельно от модели
        llama_free(ctx);
        llama_backend_free();
    }
}
