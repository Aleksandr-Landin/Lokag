package com.alexandr.iskrinka.app

import android.content.SharedPreferences
import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alexandr.iskrinka.app.rag.RagEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class SettingItem(val key: String, val icon: String, val title: String)

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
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
    modelFilePicker: ManagedActivityResultLauncher<String, Uri?>,
    sharedPrefs: SharedPreferences,
    scope: CoroutineScope,
    llamaBridge: LlamaBridge,
    contextPtr: Long,
    onContextPtrChange: (Long) -> Unit,
    modelFile: File,
    statusText: String,
    onStatusTextChange: (String) -> Unit,
    ragEngine: RagEngine,
    onOpenKnowledgeBase: () -> Unit,
    embedStatus: String,
    onPickEmbedModel: () -> Unit
) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF6750A4),
            onPrimary = Color.White,
            surface = Color(0xFF1E1E2E),
            onSurface = Color(0xFFE0E0E0),
            background = Color(0xFF0F0F1E),
            onBackground = Color(0xFFE0E0E0)
        )
    ) {
        var activeSetting by remember { mutableStateOf<String?>(null) }

        when (activeSetting) {
            null -> SettingsMenu(onBack = onBack, onSelect = { activeSetting = it })

            "PROMPT" -> PromptContent(
                systemPromptInput = systemPromptInput,
                onSystemPromptInputChange = onSystemPromptInputChange,
                sharedPrefs = sharedPrefs,
                onBack = { activeSetting = null }
            )

            "LOCAL_MODEL" -> LocalModelContent(
                selectedModelFileName = selectedModelFileName,
                modelFilePicker = modelFilePicker,
                statusText = statusText,
                onBack = { activeSetting = null }
            )

            "LM_STUDIO" -> LmStudioContent(
                isLmStudioMode = isLmStudioMode,
                onLmStudioModeChange = onLmStudioModeChange,
                lmStudioIp = lmStudioIp,
                onLmStudioIpChange = onLmStudioIpChange,
                lmStudioPort = lmStudioPort,
                onLmStudioPortChange = onLmStudioPortChange,
                sharedPrefs = sharedPrefs,
                onBack = { activeSetting = null }
            )

            "PERFORMANCE" -> PerformanceContent(
                contextSize = contextSize,
                onContextSizeChange = onContextSizeChange,
                threadsCount = threadsCount,
                onThreadsCountChange = onThreadsCountChange,
                gpuLayers = gpuLayers,
                onGpuLayersChange = onGpuLayersChange,
                historyLimit = historyLimit,
                onHistoryLimitChange = onHistoryLimitChange,
                maxTokens = maxTokens,
                onMaxTokensChange = onMaxTokensChange,
                sharedPrefs = sharedPrefs,
                scope = scope,
                llamaBridge = llamaBridge,
                contextPtr = contextPtr,
                onContextPtrChange = onContextPtrChange,
                modelFile = modelFile,
                onStatusTextChange = onStatusTextChange,
                onBack = { activeSetting = null }
            )

            "ABOUT" -> AboutScreen(onBack = { activeSetting = null })

            "RAG" -> RagSettingsContent(
                ragEngine = ragEngine,
                onOpenKnowledgeBase = onOpenKnowledgeBase,
                embedStatus = embedStatus,
                onPickEmbedModel = onPickEmbedModel,
                onBack = { activeSetting = null }
            )

            else -> PlaceholderContent(
                title = when (activeSetting) {
                    "GENERATION" -> "🎛️ Настройки генерации"
                    "LOGS" -> "📋 Логи"
                    "DATA" -> "🗑️ Управление данными"
                    else -> "⚙️ Настройки"
                },
                onBack = { activeSetting = null }
            )
        }
    }
}

@Composable
fun ScreenShell(
    title: String,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxSize().background(Color(0xFF0F0F1E))) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.horizontalGradient(listOf(Color(0xFF4A148C), Color(0xFF01579B))))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "←",
                fontSize = 24.sp,
                color = Color(0xFFE0E0E0),
                modifier = Modifier
                    .clickable { onBack() }
                    .padding(end = 16.dp)
            )
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color(0xFFE0E0E0))
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            content = content
        )
    }
}

@Composable
fun CardBlock(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF1E1E2E))
            .padding(16.dp),
        content = content
    )
}

@Composable
fun SettingsMenu(onBack: () -> Unit, onSelect: (String) -> Unit) {
    val groups = listOf(
        "Основные" to listOf(
            SettingItem("PROMPT", "📝", "Системный промпт"),
            SettingItem("LOCAL_MODEL", "🧠", "Локальная модель"),
            SettingItem("LM_STUDIO", "🌐", "Подключение к LM Studio")
        ),
        "Продвинутые" to listOf(
            SettingItem("PERFORMANCE", "⚡", "Производительность устройства"),
            SettingItem("GENERATION", "🎛️", "Настройки генерации")
        ),
        "Данные и отладка" to listOf(
            SettingItem("RAG", "📚", "База знаний (RAG)"),
            SettingItem("LOGS", "📋", "Логи"),
            SettingItem("DATA", "🗑️", "Управление данными"),
            SettingItem("ABOUT", "ℹ️", "О приложении")
        )
    )
    ScreenShell(title = "⚙️ Настройки", onBack = onBack) {
        groups.forEach { (groupTitle, items) ->
            Text(
                groupTitle, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                color = Color(0xFFB39DDB),
                modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
            )
            items.forEach { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1E1E2E))
                        .clickable { onSelect(item.key) }
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(item.icon, fontSize = 24.sp, modifier = Modifier.padding(end = 16.dp))
                    Text(item.title, fontSize = 16.sp, color = Color(0xFFE0E0E0), modifier = Modifier.weight(1f))
                    Text("→", color = Color(0xFF757575), fontSize = 16.sp)
                }
            }
        }
    }
}

@Composable
fun LocalModelContent(
    selectedModelFileName: String,
    modelFilePicker: ManagedActivityResultLauncher<String, Uri?>,
    statusText: String,
    onBack: () -> Unit
) {
    ScreenShell(title = "🧠 Локальная модель", onBack = onBack) {
        CardBlock {
            Text("Текущая модель:", color = Color(0xFFB39DDB), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(selectedModelFileName, color = Color(0xFFE0E0E0))
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { modelFilePicker.launch("*/*") },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6750A4))
            ) { Text("Выбрать файл GGUF", color = Color.White) }
            Spacer(Modifier.height(16.dp))
            Text("Статус: $statusText", fontSize = 13.sp, color = Color(0xFF757575))
            Spacer(Modifier.height(12.dp))
            Text(
                "💡 Файл скопируется в память приложения и модель загрузится автоматически с текущими настройками производительности.",
                fontSize = 13.sp, color = Color(0xFF757575)
            )
        }
    }
}

@Composable
fun PerformanceContent(
    contextSize: String, onContextSizeChange: (String) -> Unit,
    threadsCount: String, onThreadsCountChange: (String) -> Unit,
    gpuLayers: String, onGpuLayersChange: (String) -> Unit,
    historyLimit: String, onHistoryLimitChange: (String) -> Unit,
    maxTokens: String, onMaxTokensChange: (String) -> Unit,
    sharedPrefs: SharedPreferences,
    scope: CoroutineScope,
    llamaBridge: LlamaBridge,
    contextPtr: Long,
    onContextPtrChange: (Long) -> Unit,
    modelFile: File,
    onStatusTextChange: (String) -> Unit,
    onBack: () -> Unit
) {
    ScreenShell(title = "⚡ Производительность", onBack = onBack) {
        CardBlock {
            OutlinedTextField(contextSize, onContextSizeChange, label = { Text("Контекст (2048-8192)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(threadsCount, onThreadsCountChange, label = { Text("Потоки CPU (2-8)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(gpuLayers, onGpuLayersChange, label = { Text("GPU слои (0=CPU)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(historyLimit, onHistoryLimitChange, label = { Text("Глубина памяти") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(maxTokens, onMaxTokensChange, label = { Text("Макс. токенов (512-4096)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    sharedPrefs.edit()
                        .putInt("contextSize", contextSize.toIntOrNull() ?: 2048)
                        .putInt("threads", threadsCount.toIntOrNull() ?: 4)
                        .putInt("gpuLayers", gpuLayers.toIntOrNull() ?: 0)
                        .putInt("historyLimit", historyLimit.toIntOrNull() ?: 6)
                        .putInt("maxTokens", maxTokens.toIntOrNull() ?: 1024)
                        .apply()
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            if (contextPtr != 0L) llamaBridge.freeModel(contextPtr)
                            val cSize = contextSize.toIntOrNull() ?: 2048
                            val tCount = threadsCount.toIntOrNull() ?: 4
                            val gLayers = gpuLayers.toIntOrNull() ?: 0
                            val newPtr = llamaBridge.loadModel(modelFile.absolutePath, tCount, cSize, gLayers)
                            onContextPtrChange(newPtr)
                        }
                        onStatusTextChange(if (contextPtr != 0L) "Настройки применены, модель перезагружена" else "Ошибка перезагрузки модели")
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6750A4))
            ) { Text("Сохранить и перезагрузить", color = Color.White) }
            Spacer(Modifier.height(12.dp))
            Text("💡 Для слабого телефона: контекст 2048, 2-4 потока.", fontSize = 13.sp, color = Color(0xFF757575))
        }
    }
}

@Composable
fun LmStudioContent(
    isLmStudioMode: Boolean, onLmStudioModeChange: (Boolean) -> Unit,
    lmStudioIp: String, onLmStudioIpChange: (String) -> Unit,
    lmStudioPort: String, onLmStudioPortChange: (String) -> Unit,
    sharedPrefs: SharedPreferences,
    onBack: () -> Unit
) {
    ScreenShell(title = "🌐 LM Studio", onBack = onBack) {
        CardBlock {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = isLmStudioMode, onCheckedChange = onLmStudioModeChange)
                Text("Подключение к LM Studio (ПК)", color = Color(0xFFE0E0E0))
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(lmStudioIp, onLmStudioIpChange, label = { Text("IP компьютера") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(lmStudioPort, onLmStudioPortChange, label = { Text("Порт (обычно 1234)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    sharedPrefs.edit()
                        .putBoolean("isLmStudioMode", isLmStudioMode)
                        .putString("lmStudioIp", lmStudioIp)
                        .putString("lmStudioPort", lmStudioPort)
                        .apply()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6750A4))
            ) { Text("Сохранить", color = Color.White) }
            Spacer(Modifier.height(12.dp))
            Text("Убедись, что в LM Studio запущен сервер и он доступен в локальной сети.", fontSize = 13.sp, color = Color(0xFF757575))
        }
    }
}

@Composable
fun PromptContent(
    systemPromptInput: String,
    onSystemPromptInputChange: (String) -> Unit,
    sharedPrefs: SharedPreferences,
    onBack: () -> Unit
) {
    ScreenShell(title = "📝 Системный промпт", onBack = onBack) {
        CardBlock {
            OutlinedTextField(
                value = systemPromptInput,
                onValueChange = onSystemPromptInputChange,
                minLines = 5,
                maxLines = 10,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = {
                    sharedPrefs.edit().putString("systemPrompt", systemPromptInput).apply()
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6750A4))
            ) { Text("Сохранить", color = Color.White) }
        }
    }
}

@Composable
fun PlaceholderContent(title: String, onBack: () -> Unit) {
    ScreenShell(title = title, onBack = onBack) {
        CardBlock {
            Text("🚧", fontSize = 48.sp, modifier = Modifier.fillMaxWidth().padding(16.dp))
            Text("Раздел в разработке.", color = Color(0xFFE0E0E0))
        }
    }
}

// === Подэкран: RAG и база знаний ===
@Composable
fun RagSettingsContent(
    ragEngine: RagEngine,
    onOpenKnowledgeBase: () -> Unit,
    embedStatus: String,
    onPickEmbedModel: () -> Unit,
    onBack: () -> Unit
) {
    val prefs = ragEngine.getRagPrefs()
    var topK by remember { mutableStateOf(prefs.getInt("rag_top_k", 3).toFloat()) }
    var chunkSize by remember { mutableStateOf(prefs.getInt("rag_chunk_size", 400).toFloat()) }
    var maxPromptChars by remember { mutableStateOf(prefs.getInt("rag_max_prompt_chars", 1500).toFloat()) }

    ScreenShell(title = "📚 RAG и база знаний", onBack = onBack) {
        CardBlock {
            Text("Общие настройки", color = Color(0xFFB39DDB), fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(8.dp))
            Text(
                "💡 Применяются только при добавлении нового документа. Для уже загруженных — используй индивидуальные настройки (кнопка ⚙️ в списке баз).",
                fontSize = 13.sp, color = Color(0xFF757575)
            )
            Spacer(Modifier.height(16.dp))

            Text("Чанков в запросе (topK): ${topK.toInt()}", color = Color(0xFFE0E0E0))
            Slider(
                value = topK,
                onValueChange = { topK = it },
                valueRange = 1f..8f,
                steps = 6,
                onValueChangeFinished = {
                    prefs.edit().putInt("rag_top_k", topK.toInt()).apply()
                }
            )
            Spacer(Modifier.height(8.dp))

            Text("Размер чанка (символов): ${chunkSize.toInt()}", color = Color(0xFFE0E0E0))
            Slider(
                value = chunkSize,
                onValueChange = { chunkSize = it },
                valueRange = 200f..800f,
                steps = 11,
                onValueChangeFinished = {
                    prefs.edit().putInt("rag_chunk_size", chunkSize.toInt()).apply()
                }
            )
            Spacer(Modifier.height(8.dp))

            Text("Макс. символов в промпте: ${maxPromptChars.toInt()}", color = Color(0xFFE0E0E0))
            Slider(
                value = maxPromptChars,
                onValueChange = { maxPromptChars = it },
                valueRange = 500f..3000f,
                steps = 24,
                onValueChangeFinished = {
                    prefs.edit().putInt("rag_max_prompt_chars", maxPromptChars.toInt()).apply()
                }
            )
            Spacer(Modifier.height(16.dp))

            Spacer(Modifier.height(16.dp))
            Text("Эмбеддинговая модель: $embedStatus", color = Color(0xFFB39DDB), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(
                "💡 Файл embeddinggemma-300m-qat-Q4_0.gguf (~190 МБ, Hugging Face: ggml-org/embeddinggemma-300M-GGUF). После загрузки нужно ПЕРЕЗАГРУЗИТЬ документы (🔄), чтобы они проиндексировались по смыслу.",
                fontSize = 12.sp, color = Color(0xFF757575)
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onPickEmbedModel,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF01579B)),
                modifier = Modifier.fillMaxWidth()
            ) { Text("🔢 Выбрать эмбеддинговую GGUF", color = Color.White) }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onOpenKnowledgeBase,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6750A4)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("📁 Управление базами знаний", color = Color.White)
            }
        }
    }
}
