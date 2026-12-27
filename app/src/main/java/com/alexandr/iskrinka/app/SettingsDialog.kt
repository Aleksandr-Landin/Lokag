package com.alexandr.iskrinka.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsDialog(
    isLmStudioMode: Boolean,
    onLmStudioModeChange: (Boolean) -> Unit,
    lmStudioIp: String,
    onLmStudioIpChange: (String) -> Unit,
    lmStudioPort: String,
    onLmStudioPortChange: (String) -> Unit,
    contextSize: String,
    onContextSizeChange: (String) -> Unit,
    threadsCount: String,
    onThreadsCountChange: (String) -> Unit,
    gpuLayers: String,
    onGpuLayersChange: (String) -> Unit,
    historyLimit: String,
    onHistoryLimitChange: (String) -> Unit,
    maxTokens: String,
    onMaxTokensChange: (String) -> Unit,
    systemPromptInput: String,
    onSystemPromptInputChange: (String) -> Unit,
    selectedModelFileName: String,
    modelFilePicker: androidx.activity.compose.ManagedActivityResultLauncher<String, android.net.Uri?>,
    sharedPrefs: android.content.SharedPreferences,
    scope: CoroutineScope,
    llamaBridge: LlamaBridge,
    contextPtr: Long,
    onContextPtrChange: (Long) -> Unit,
    modelFile: File,
    statusText: String,
    onStatusTextChange: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Настройки") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("Режим работы:", fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isLmStudioMode, onCheckedChange = onLmStudioModeChange)
                    Text("Подключение к LM Studio (ПК)")
                }
                if (isLmStudioMode) {
                    OutlinedTextField(
                        value = lmStudioIp,
                        onValueChange = onLmStudioIpChange,
                        label = { Text("IP компьютера") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = lmStudioPort,
                        onValueChange = onLmStudioPortChange,
                        label = { Text("Порт (обычно 1234)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "Убедись, что в LM Studio запущен сервер и он доступен в локальной сети.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("⚙️ Настройки производительности:", fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row {
                        OutlinedTextField(
                            value = contextSize,
                            onValueChange = onContextSizeChange,
                            label = { Text("Контекст (2048-8192)") },
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedTextField(
                            value = threadsCount,
                            onValueChange = onThreadsCountChange,
                            label = { Text("Потоки CPU (2-8)") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row {
                        OutlinedTextField(
                            value = gpuLayers,
                            onValueChange = onGpuLayersChange,
                            label = { Text("GPU слои (0=CPU)") },
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedTextField(
                            value = historyLimit,
                            onValueChange = onHistoryLimitChange,
                            label = { Text("Глубина памяти") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row {
                        OutlinedTextField(
                            value = maxTokens,
                            onValueChange = onMaxTokensChange,
                            label = { Text("Макс. токенов (512-4096)") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Text(
                        "💡 512 — быстрые ответы. 1024-2048 — развёрнутые. 4096 — для сложных задач (медленно!).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        "💡 Совет: Для слабых телефонов используй контекст 2048, 2-4 потока. Для мощных — контекст 4096+, 6-8 потоков.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                    Text("Локальная модель (.gguf):", fontWeight = FontWeight.Bold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(onClick = { modelFilePicker.launch("*/*") }) {
                            Text("Выбрать файл")
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(selectedModelFileName, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text("Системный промпт:", fontWeight = FontWeight.Bold)
                OutlinedTextField(
                    value = systemPromptInput,
                    onValueChange = onSystemPromptInputChange,
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                sharedPrefs.edit()
                    .putString("systemPrompt", systemPromptInput)
                    .putInt("contextSize", contextSize.toIntOrNull() ?: 2048)
                    .putInt("threads", threadsCount.toIntOrNull() ?: 4)
                    .putInt("gpuLayers", gpuLayers.toIntOrNull() ?: 0)
                    .putInt("historyLimit", historyLimit.toIntOrNull() ?: 6)
                    .putInt("maxTokens", maxTokens.toIntOrNull() ?: 1024)
                    .putBoolean("isLmStudioMode", isLmStudioMode)
                    .putString("lmStudioIp", lmStudioIp)
                    .putString("lmStudioPort", lmStudioPort)
                    .apply()
                if (!isLmStudioMode) {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            if (contextPtr != 0L) {
                                llamaBridge.freeModel(contextPtr)
                            }
                            val cSize = contextSize.toIntOrNull() ?: 2048
                            val tCount = threadsCount.toIntOrNull() ?: 4
                            val gLayers = gpuLayers.toIntOrNull() ?: 0
                            val newPtr = llamaBridge.loadModel(modelFile.absolutePath, tCount, cSize, gLayers)
                            onContextPtrChange(newPtr)
                        }
                        if (contextPtr != 0L) {
                            onStatusTextChange("Настройки применены, модель перезагружена")
                        } else {
                            onStatusTextChange("Ошибка перезагрузки модели")
                        }
                    }
                } else {
                    onStatusTextChange("Настройки LM Studio сохранены")
                }
                onDismiss()
            }) { Text("Сохранить") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        }
    )
}
