package com.alexandr.iskrinka.app

import java.io.File

// ============ ФУНКЦИЯ ЗАГРУЗКИ МОДЕЛИ ============
fun autoLoadModelInternal(
    modelFile: File,
    llamaBridge: LlamaBridge,
    sharedPrefs: android.content.SharedPreferences,
    onStatus: (String) -> Unit,
    onPtr: (Long) -> Unit,
    onFileName: (String) -> Unit
) {
    val cSize = sharedPrefs.getInt("contextSize", 2048)
    val tCount = sharedPrefs.getInt("threads", 4)
    val gLayers = sharedPrefs.getInt("gpuLayers", 0)
    if (!modelFile.exists()) {
        AppLogger.log("Model file does not exist: ${modelFile.absolutePath}")
        onStatus("Модель не найдена")
        return
    }
    onStatus("Загружаю локальную модель...")
    AppLogger.log("autoLoadModel: path=${modelFile.absolutePath}, threads=$tCount, ctx=$cSize, gpuLayers=$gLayers, size=${modelFile.length()}")
    Thread {
        try {
            val ptr = llamaBridge.loadModel(modelFile.absolutePath, tCount, cSize, gLayers)
            AppLogger.log("loadModel returned ptr=$ptr")
            if (ptr != 0L) {
                onPtr(ptr)
                onStatus("Локальная модель успешно загружена!")
                onFileName(modelFile.name)
            } else {
                onStatus("Ошибка загрузки: неверный формат модели")
            }
        } catch (e: Throwable) {
            AppLogger.log("ERROR in autoLoadModel: ${e.stackTraceToString()}")
            onStatus("Ошибка загрузки модели: ${e.message}")
        }
    }.start()
}
