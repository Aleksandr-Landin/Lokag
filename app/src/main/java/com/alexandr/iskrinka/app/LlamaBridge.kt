package com.alexandr.iskrinka.app

// --- МОСТ ДЛЯ C++ ДВИЖКА ---
interface LlamaCallback {
    fun onToken(token: String)
    fun onComplete()
}

class LlamaBridge {
    external fun initLogger(path: String)
    external fun closeLogger()
    external fun loadModel(modelPath: String, threads: Int, contextSize: Int, gpuLayers: Int): Long
    external fun applyChatTemplate(
        contextPtr: Long, systemPrompt: String, messages: Array<String>, addAssistantPrefix: Boolean
    ): String
    external fun generateStream(contextPtr: Long, prompt: String, maxTokens: Int, callback: LlamaCallback)
    external fun freeModel(contextPtr: Long)

    // === EMBEDDINGS ===
    external fun loadEmbedModel(modelPath: String, nThreads: Int): Long
    external fun embedText(contextPtr: Long, text: String): FloatArray?
    external fun embedDim(contextPtr: Long): Int
    external fun freeEmbedModel(contextPtr: Long)

    companion object {
        init { System.loadLibrary("lokagllm") }
    }
}
