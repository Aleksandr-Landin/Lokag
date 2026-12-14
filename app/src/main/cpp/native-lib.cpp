#include <jni.h>
#include <string>
#include <vector>
#include <android/log.h>
#include "llama.h"

#define LOG_TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Структура для хранения модели и контекста вместе
struct ModelContext {
    llama_model *model;
    llama_context *ctx;
};

// Флаг для отслеживания инициализации бэкенда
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
    
    // Инициализируем бэкенд только один раз
    if (!g_backend_initialized) {
        llama_backend_init();
        g_backend_initialized = true;
        LOGI("Backend initialized");
    }
    
    LOGI("Loading model: %s", path);
    LOGI("Params: threads=%d, ctx=%d, gpu_layers=%d, batch=%d, ubatch=%d", 
         nThreads, ctxSize, nGpuLayers, nBatch, nUBatch);
    
    // Параметры модели
    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = nGpuLayers;
    
    // В новых версиях llama.cpp: llama_load_model_from_file
    llama_model *model = llama_load_model_from_file(path, model_params);
    if (model == nullptr) {
        LOGE("Failed to load model from: %s", path);
        env->ReleaseStringUTFChars(modelPath, path);
        return 0;
    }
    
    LOGI("Model loaded successfully");
    
    // Параметры контекста
    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = ctxSize;
    ctx_params.n_threads = nThreads;
    ctx_params.n_threads_batch = nThreads;
    ctx_params.n_batch = nBatch;
    ctx_params.n_ubatch = nUBatch;
    
    // В новых версиях: llama_new_context_with_model
    llama_context *ctx = llama_new_context_with_model(model, ctx_params);
    if (ctx == nullptr) {
        LOGE("Failed to create context");
        // В новых версиях: llama_model_free (не llama_free_model!)
        llama_model_free(model);
        env->ReleaseStringUTFChars(modelPath, path);
        return 0;
    }
    
    env->ReleaseStringUTFChars(modelPath, path);
    
    // Сохраняем оба указателя
    ModelContext *mc = new ModelContext{model, ctx};
    LOGI("Model and context created successfully");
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
        LOGE("Invalid context pointer");
        return;
    }
    
    ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
    llama_context *ctx = mc->ctx;
    const llama_model *model = mc->model;
    const llama_vocab *vocab = llama_model_get_vocab(model);
    
    // Получаем методы callback
    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onTokenMethod = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");
    jmethodID onCompleteMethod = env->GetMethodID(cbClass, "onComplete", "()V");
    
    const char *promptChars = env->GetStringUTFChars(prompt, nullptr);
    std::string promptStr(promptChars);
    env->ReleaseStringUTFChars(prompt, promptChars);
    
    // Токенизация промпта
    std::vector<llama_token> tokens(promptStr.length() + 128);
    int n_tokens = llama_tokenize(vocab, promptStr.c_str(), promptStr.length(), 
                                   tokens.data(), tokens.size(), true, true);
    if (n_tokens < 0) {
        LOGE("Tokenization failed");
        env->CallVoidMethod(callback, onCompleteMethod);
        return;
    }
    tokens.resize(n_tokens);
    LOGI("Prompt tokenized: %d tokens", n_tokens);
    
    // Обработка промпта
    llama_batch prompt_batch = llama_batch_init(tokens.size(), 0, 1);
    for (int i = 0; i < (int)tokens.size(); i++) {
        prompt_batch.token[i] = tokens[i];
        prompt_batch.pos[i] = i;
        prompt_batch.n_seq_id[i] = 1;
        prompt_batch.seq_id[i][0] = 0;
        prompt_batch.logits[i] = (i == (int)tokens.size() - 1);
    }
    
    if (llama_decode(ctx, prompt_batch) != 0) {
        LOGE("llama_decode failed during prompt processing");
        llama_batch_free(prompt_batch);
        env->CallVoidMethod(callback, onCompleteMethod);
        return;
    }
    llama_batch_free(prompt_batch);
    
    int n_pos = tokens.size();
    
    // Инициализация сэмплера с настройками
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(topK));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(42));
    
    // Генерация токенов
    llama_batch gen_batch = llama_batch_init(1, 0, 1);
    gen_batch.n_seq_id[0] = 1;
    gen_batch.seq_id[0][0] = 0;
    gen_batch.logits[0] = true;
    
    std::string token_buffer;
    int jni_flush_counter = 0;
    int generated_tokens = 0;
    
    for (int i = 0; i < maxTokens; i++) {
        // Сэмплинг следующего токена
        llama_token id = llama_sampler_sample(smpl, ctx, -1);
        
        // Проверка на конец генерации
        if (llama_vocab_is_eog(vocab, id)) {
            LOGI("End of generation token detected");
            break;
        }
        
        // Декодирование токена в текст
        char buf[128];
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf), 0, true);
        if (n > 0) {
            token_buffer += std::string(buf, n);
            jni_flush_counter++;
            
            // Отправляем в UI пачками для производительности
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
        
        // Подготовка следующего батча
        gen_batch.token[0] = id;
        gen_batch.pos[0] = n_pos;
        
        if (llama_decode(ctx, gen_batch) != 0) {
            LOGE("llama_decode failed during generation at token %d", i);
            break;
        }
        
        n_pos++;
        generated_tokens++;
    }
    
    // Отправляем оставшийся буфер
    if (!token_buffer.empty()) {
        jstring jstr = env->NewStringUTF(token_buffer.c_str());
        env->CallVoidMethod(callback, onTokenMethod, jstr);
        env->DeleteLocalRef(jstr);
    }
    
    LOGI("Generation complete: %d tokens generated", generated_tokens);
    
    env->CallVoidMethod(callback, onCompleteMethod);
    
    llama_batch_free(gen_batch);
    llama_sampler_free(smpl);
}

extern "C" JNIEXPORT void JNICALL
Java_com_alexandr_iskrinka_app_LlamaBridge_freeModel(JNIEnv *, jobject, jlong contextPtr) {
    if (contextPtr != 0) {
        ModelContext *mc = reinterpret_cast<ModelContext *>(contextPtr);
        
        if (mc->ctx != nullptr) {
            llama_free(mc->ctx);
            LOGI("Context freed");
        }
        
        if (mc->model != nullptr) {
            // ИСПРАВЛЕНО: llama_model_free вместо llama_free_model!
            llama_model_free(mc->model);
            LOGI("Model freed");
        }
        
        // Освобождаем бэкенд только если он был инициализирован
        if (g_backend_initialized) {
            llama_backend_free();
            g_backend_initialized = false;
            LOGI("Backend freed");
        }
        
        delete mc;
    }
}
