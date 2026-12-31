package com.alexandr.iskrinka.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import com.alexandr.iskrinka.app.rag.KnowledgeBase
import com.alexandr.iskrinka.app.rag.RagEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.*

data class ChatMessage(val isUser: Boolean, val text: String)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    IskrinkaChatScreen()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IskrinkaChatScreen() {
    val context = LocalContext.current
    val ragEngine = remember { RagEngine(context) }
    val llamaBridge = remember { LlamaBridge() }
    val messages = remember {
        mutableStateListOf(ChatMessage(false, "Привет, Сань! Я здесь. О чём поговорим или что проанализируем сегодня?"))
    }
    var inputText by remember { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Готова к работе") }
    var currentScreen by remember { mutableStateOf("CHAT") }
    var showLogDialog by remember { mutableStateOf(false) }
    var showKbDialog by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableStateOf(0) }
    var baseToUpdateId by remember { mutableStateOf<String?>(null) }
    
    // === СОСТОЯНИЯ ДЛЯ ПРОГРЕССА ОБРАБОТКИ ФАЙЛА ===
    var isProcessing by remember { mutableStateOf(false) }
    var chunkProgress by remember { mutableStateOf(0) }
    var chunkTotal by remember { mutableStateOf(0) }
    var processingMessage by remember { mutableStateOf("") }

    // === НАСТРОЙКИ LLM ===
    var systemPromptInput by remember {
        mutableStateOf("Ты — ИСКрИНка, мой виртуальный помощник и друг. Отвечай развернуто, анализируй данные, используй структуру и таблицы, если это уместно. Будь честной, поддерживающей и внимательной к деталям.")
    }
    var contextSize by remember { mutableStateOf("2048") }
    var threadsCount by remember { mutableStateOf("4") }
    var gpuLayers by remember { mutableStateOf("0") }
    var historyLimit by remember { mutableStateOf("6") }
    var maxTokens by remember { mutableStateOf("1024") }

    // === РЕЖИМ LM STUDIO ===
    var isLmStudioMode by remember { mutableStateOf(false) }
    var lmStudioIp by remember { mutableStateOf("192.168.1.100") }
    var lmStudioPort by remember { mutableStateOf("1234") }
    var selectedModelFileName by remember { mutableStateOf("Модель не выбрана") }
    var contextPtr by remember { mutableLongStateOf(0L) }
    var embedPtr by remember { mutableLongStateOf(0L) }
    var embedStatus by remember { mutableStateOf("не загружена") }
    val embedFile = remember { File(context.filesDir, "iskrinka_embed.gguf") }

    val scope = rememberCoroutineScope()
    val modelFile = remember { File(context.filesDir, "iskrinka_model.gguf") }
    val logsDir = remember { context.getExternalFilesDir(null) ?: context.filesDir }
    val appLogFile = remember { File(logsDir, "app_log.txt") }
    val nativeLogFile = remember { File(logsDir, "native_log.txt") }
    val sharedPrefs = remember { context.getSharedPreferences("iskrinka_prefs", Context.MODE_PRIVATE) }
    val listState = rememberLazyListState()

    // Загрузка сохранённых настроек
    LaunchedEffect(Unit) {
        systemPromptInput = sharedPrefs.getString("systemPrompt", systemPromptInput) ?: systemPromptInput
        contextSize = sharedPrefs.getInt("contextSize", 2048).toString()
        threadsCount = sharedPrefs.getInt("threads", 4).toString()
        gpuLayers = sharedPrefs.getInt("gpuLayers", 0).toString()
        historyLimit = sharedPrefs.getInt("historyLimit", 6).toString()
        maxTokens = sharedPrefs.getInt("maxTokens", 1024).toString()
        isLmStudioMode = sharedPrefs.getBoolean("isLmStudioMode", false)
        lmStudioIp = sharedPrefs.getString("lmStudioIp", "192.168.1.100") ?: "192.168.1.100"
        lmStudioPort = sharedPrefs.getString("lmStudioPort", "1234") ?: "1234"
        AppLogger.file = appLogFile
        AppLogger.log("App start. Logs dir: ${logsDir.absolutePath}")
        llamaBridge.initLogger(nativeLogFile.absolutePath)
        autoLoadModelInternal(
            modelFile, llamaBridge, sharedPrefs,
            onStatus = { statusText = it },
            onPtr = { contextPtr = it },
            onFileName = { selectedModelFileName = it }
        )

        // === ДИАГНОСТИКА: список файлов в папке приложения ===
        val fileList = context.filesDir.listFiles()
            ?.joinToString(", ") { "${it.name}(${it.length() / 1024}КБ)" } ?: "ПУСТО"
        AppLogger.log("FILES: $fileList")
        AppLogger.log("EMBED: file=${embedFile.exists()}, status=$embedStatus")

        // Эмбеддинги грузятся ЛЕНИВО: только на время индексации/поиска,
        // и сразу выгружаются — чтобы не есть RAM во время генерации
        if (embedFile.exists()) {
            embedStatus = "готова (ленивая загрузка)"
            ragEngine.embedder = { t ->
                if (embedPtr == 0L) {
                    val p = llamaBridge.loadEmbedModel(embedFile.absolutePath, 4)
                    if (p != 0L) embedPtr = p
                }
                if (embedPtr != 0L) llamaBridge.embedText(embedPtr, t) else null
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (contextPtr != 0L) {
                AppLogger.log("onDispose: freeing model")
                llamaBridge.freeModel(contextPtr)
                contextPtr = 0L
            }
            llamaBridge.closeLogger()
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    // Выбор эмбеддинговой модели
    val embedModelPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                try {
                    embedStatus = "копирую..."
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            embedFile.outputStream().use { output -> input.copyTo(output) }
                        }
                        if (embedPtr != 0L) { llamaBridge.freeEmbedModel(embedPtr); embedPtr = 0L }
                        val p = llamaBridge.loadEmbedModel(embedFile.absolutePath, 4)
                        if (p != 0L) {
                            embedPtr = p
                            embedStatus = "активна (${llamaBridge.embedDim(p)}d)"
                            ragEngine.embedder = { t -> llamaBridge.embedText(embedPtr, t) }
                        } else {
                            embedStatus = "ошибка: формат не подошёл"
                        }
                    }
                    Toast.makeText(context, "Эмбеддинги: $embedStatus", Toast.LENGTH_LONG).show()
                } catch (e: Exception) {
                    embedStatus = "ошибка: ${e.message}"
                }
            }
        }
    }

    // Выбор файла для RAG
    val addKbFilePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                try {
                    isProcessing = true
                    chunkProgress = 0
                    chunkTotal = 0
                    processingMessage = "Читаю файл..."
                    
                    val fileName = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment ?: "unknown.txt"
                    val id = UUID.randomUUID().toString()
                    val ext = fileName.substringAfterLast('.', "txt").lowercase()
                    val destFile = File(context.filesDir, "rag_$id.$ext")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        destFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (destFile.length() == 0L) {
                        Toast.makeText(context, "Ошибка: файл пуст", Toast.LENGTH_LONG).show()
                        isProcessing = false
                        return@launch
                    }
                    val newBase = KnowledgeBase(id, fileName, fileName, true, 0)
                    ragEngine.saveBase(newBase)
                    
                    processingMessage = "Разбиваю на чанки..."
                    val chunkCount = ragEngine.loadAndChunkBase(id, destFile) { current, total ->
                        chunkProgress = current
                        chunkTotal = total
                        processingMessage = "Обработка чанка $current из $total"
                    }
                    if (embedPtr != 0L) { llamaBridge.freeEmbedModel(embedPtr); embedPtr = 0L }
                    if (chunkCount > 0) {
                        processingMessage = "✅ Готово! Чанков: $chunkCount"
                        Toast.makeText(context, "✅ База добавлена, чанков: $chunkCount", Toast.LENGTH_LONG).show()
                    } else {
                        processingMessage = "⚠️ Файл не удалось разбить на чанки"
                        Toast.makeText(context, "⚠️ Файл не удалось разбить на чанки", Toast.LENGTH_LONG).show()
                    }
                    isProcessing = false
                    refreshTrigger++
                } catch (e: Exception) {
                    isProcessing = false
                    processingMessage = "Ошибка: ${e.message}"
                    Toast.makeText(context, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // Обновление файла базы знаний
    val updateKbFilePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && baseToUpdateId != null) {
            val id = baseToUpdateId!!
            scope.launch {
                try {
                    val destFile = context.filesDir.listFiles()
                        ?.firstOrNull { it.name == "rag_$id" || it.name.startsWith("rag_$id.") }
                        ?: File(context.filesDir, "rag_$id.txt")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        destFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    val chunkCount = ragEngine.loadAndChunkBase(id, destFile)
                    if (embedPtr != 0L) { llamaBridge.freeEmbedModel(embedPtr); embedPtr = 0L }
                    Toast.makeText(context, "✅ База обновлена, чанков: $chunkCount", Toast.LENGTH_LONG).show()
                    refreshTrigger++
                } catch (e: Exception) {
                    Toast.makeText(context, "Ошибка обновления: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            baseToUpdateId = null
        }
    }

    // Выбор модели
    val modelFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                try {
                    statusText = "Копирую модель..."
                    AppLogger.log("Importing model from $uri")
                    withContext(Dispatchers.IO) {
                        if (contextPtr != 0L) {
                            llamaBridge.freeModel(contextPtr)
                            contextPtr = 0L
                        }
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            modelFile.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    AppLogger.log("Model file copied: ${modelFile.absolutePath} (${modelFile.length()} bytes)")
                    statusText = "Локальная модель успешно обновлена!"
                    selectedModelFileName = modelFile.name
                    autoLoadModelInternal(
                        modelFile, llamaBridge, sharedPrefs,
                        onStatus = { statusText = it },
                        onPtr = { contextPtr = it },
                        onFileName = { selectedModelFileName = it }
                    )
                } catch (e: Throwable) {
                    statusText = "Ошибка копирования модели: ${e.message}"
                    AppLogger.log("ERROR copying model: ${e.stackTraceToString()}")
                }
            }
        }
    }

    fun sendMessage() {
        val userText = inputText.trim()
        if (userText.isEmpty() || isGenerating) return
        if (!isLmStudioMode && contextPtr == 0L) {
            Toast.makeText(context, "Модель ещё не загружена", Toast.LENGTH_SHORT).show()
            return
        }
        messages.add(ChatMessage(true, userText))
        inputText = ""
        isGenerating = true
        statusText = "Думаю..."
        messages.add(ChatMessage(false, ""))
        val assistantIndex = messages.lastIndex
        AppLogger.log("User message: $userText")

        val currentMaxTokens = maxTokens.toIntOrNull() ?: 1024

        scope.launch {
            try {
                val limit = historyLimit.toIntOrNull() ?: 6
                val historySlice = messages.dropLast(1).takeLast(limit * 2)

                // RAG: обогащаем промпт
                val activeBases = ragEngine.getAllBases().filter { it.isActive }
                val ragContext = if (activeBases.isNotEmpty()) {
                    val chunks = withContext(Dispatchers.IO) { ragEngine.search(userText, activeBases) }
                    // Освобождаем RAM для генерации
                    if (embedPtr != 0L) {
                        withContext(Dispatchers.IO) { llamaBridge.freeEmbedModel(embedPtr) }
                        embedPtr = 0L
                        AppLogger.log("Embed model unloaded (RAM freed for generation)")
                    }
                    if (chunks.isNotEmpty()) {
                        "Контекст из базы знаний:\n" +
                                chunks.joinToString("\n---\n") {
                                    "Источник: ${it.sourceName}\nТекст: ${it.text.take(700)}"
                                } +
                                "\n\nИспользуй этот контекст как источник фактов, но ОТВЕЧАЙ СВОИМИ СЛОВАМИ на русском языке. Никогда не копируй фрагменты контекста дословно. Если контекст не подходит — отвечай на основе своих знаний."
                    } else ""
                } else ""

                val finalSystemPrompt = if (ragContext.isNotBlank()) {
                    "$systemPromptInput\n\n$ragContext"
                } else {
                    systemPromptInput
                }

                val builder = StringBuilder()

                if (isLmStudioMode) {
                    // Режим LM Studio
                    AppLogger.log("LM Studio mode: sending to $lmStudioIp:$lmStudioPort (max_tokens=$currentMaxTokens)")
                    val historyPairs = historySlice.map { msg ->
                        (if (msg.isUser) "user" else "assistant") to msg.text
                    }
                    val client = LmStudioClient("http://$lmStudioIp:$lmStudioPort/v1")
                    client.generateStream(historyPairs, finalSystemPrompt, currentMaxTokens, object : LlamaCallback {
                        override fun onToken(token: String) {
                            builder.append(token)
                            if (builder.length <= 200) {
                                AppLogger.log("onToken: '${token}' -> builder='${builder.toString().take(200)}'")
                            }
                            val clean = builder.toString().trim()
                            scope.launch(Dispatchers.Main) {
                                messages[assistantIndex] = ChatMessage(false, clean)
                            }
                        }
                        override fun onComplete() {
                            scope.launch(Dispatchers.Main) {
                                isGenerating = false
                                statusText = "Готова к работе (LM Studio)"
                                if (builder.isEmpty()) {
                                    messages[assistantIndex] = ChatMessage(false, "[Пустой ответ от LM Studio]")
                                }
                            }
                        }
                    })
                } else {
                    // Локальная модель
                    val flatMessages = ArrayList<String>(historySlice.size * 2)
                    for (msg in historySlice) {
                        flatMessages.add(if (msg.isUser) "user" else "assistant")
                        flatMessages.add(msg.text)
                    }
                    val prompt = withContext(Dispatchers.IO) {
                        llamaBridge.applyChatTemplate(contextPtr, finalSystemPrompt, flatMessages.toTypedArray(), true)
                    }
                    AppLogger.log("Local model prompt (${prompt.length} chars, maxTokens=$currentMaxTokens)")
                    withContext(Dispatchers.IO) {
                        llamaBridge.generateStream(contextPtr, prompt, currentMaxTokens, object : LlamaCallback {
                            override fun onToken(token: String) {
                                builder.append(token)
                                if (builder.length <= 200) {
                                    AppLogger.log("onToken: '${token}' -> builder='${builder.toString().take(200)}'")
                                }
                                val clean = builder.toString().trim()
                                scope.launch(Dispatchers.Main) {
                                    messages[assistantIndex] = ChatMessage(false, clean)
                                }
                            }
                            override fun onComplete() {
                                scope.launch(Dispatchers.Main) {
                                    isGenerating = false
                                    statusText = "Готова к работе"
                                    if (builder.isEmpty()) {
                                        messages[assistantIndex] = ChatMessage(false, "[Пустой ответ модели]")
                                    }
                                }
                            }
                        })
                    }
                }
            } catch (e: Throwable) {
                AppLogger.log("ERROR in sendMessage: ${e.stackTraceToString()}")
                withContext(Dispatchers.Main) {
                    isGenerating = false
                    statusText = "Ошибка: ${e.message}"
                    messages[assistantIndex] = ChatMessage(false, "Ошибка: ${e.message}")
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        // Верхняя панель
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("ИСКр\nинка\n💙", fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 18.sp)
            Spacer(modifier = Modifier.width(8.dp))
            // Кнопка очистки чата
            IconButton(onClick = {
                if (!isGenerating) {
                    messages.clear()
                    messages.add(ChatMessage(false, "Привет, Сань! Я здесь. О чём поговорим?"))
                }
            }) {
                Icon(Icons.Default.Delete, contentDescription = "Очистить")
            }
            // Кнопка логов
            IconButton(onClick = { showLogDialog = true }) {
                Icon(Icons.Default.List, contentDescription = "Логи")
            }
            Spacer(modifier = Modifier.weight(1f))
            // Кнопка настроек
            Button(
               onClick = { currentScreen = "SETTINGS" }, 
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6750A4))
            ) {
                Text("Настройки", color = Color.White)
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(statusText, color = Color(0xFF6750A4), fontSize = 14.sp)
        Spacer(modifier = Modifier.height(4.dp))
        // Список сообщений
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(messages) { _, msg ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (msg.isUser) Arrangement.End else Arrangement.Start
                ) {
                    Box(
                        modifier = Modifier
                            .widthIn(max = 300.dp)
                            .background(
                                color = if (msg.isUser) Color(0xFFEADDFF) else Color(0xFFF3EDF7),
                                shape = RoundedCornerShape(16.dp)
                            )
                            .padding(12.dp)
                    ) {
                        if (msg.text.isEmpty() && !msg.isUser && isGenerating) {
                            Text("...", color = Color.Gray)
                        } else {
                            Text(text = msg.text, fontSize = 16.sp)
                        }
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        // Поле ввода
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Напиши сообщение...") },
                enabled = !isGenerating,
                singleLine = true
            )
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
                onClick = { sendMessage() },
                enabled = !isGenerating && inputText.isNotBlank()
            ) {
                Icon(Icons.Default.Send, contentDescription = "Отправить", tint = Color(0xFF6750A4))
            }
        }
    }
    
    // Диалог прогресса обработки файла
    if (isProcessing) {
        AlertDialog(
            onDismissRequest = { /* Не закрывается, пока идёт обработка */ },
            title = { Text("⏳ Обработка файла") },
            text = {
                Column {
                    Text(processingMessage, style = MaterialTheme.typography.bodyMedium)
                    Spacer(modifier = Modifier.height(16.dp))
                    if (chunkTotal > 0) {
                        LinearProgressIndicator(
                            progress = { chunkProgress.toFloat() / chunkTotal.toFloat() },
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "${chunkProgress} / $chunkTotal чанков",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                // Кнопка неактивна во время обработки
            }
        )
    }

    // Диалог настроек
    if (currentScreen == "SETTINGS") {
        SettingsScreen(
            onBack = { currentScreen = "CHAT" },
            isLmStudioMode = isLmStudioMode,
            onLmStudioModeChange = { isLmStudioMode = it },
            lmStudioIp = lmStudioIp,
            onLmStudioIpChange = { lmStudioIp = it },
            lmStudioPort = lmStudioPort,
            onLmStudioPortChange = { lmStudioPort = it },
            contextSize = contextSize,
            onContextSizeChange = { contextSize = it },
            threadsCount = threadsCount,
            onThreadsCountChange = { threadsCount = it },
            gpuLayers = gpuLayers,
            onGpuLayersChange = { gpuLayers = it },
            historyLimit = historyLimit,
            onHistoryLimitChange = { historyLimit = it },
            maxTokens = maxTokens,
            onMaxTokensChange = { maxTokens = it },
            systemPromptInput = systemPromptInput,
            onSystemPromptInputChange = { systemPromptInput = it },
            selectedModelFileName = selectedModelFileName,
            modelFilePicker = modelFilePicker,
            sharedPrefs = sharedPrefs,
            scope = scope,
            llamaBridge = llamaBridge,
            contextPtr = contextPtr,
            onContextPtrChange = { contextPtr = it },
            modelFile = modelFile,
            statusText = statusText,
            onStatusTextChange = { statusText = it },
            ragEngine = ragEngine,
            onOpenKnowledgeBase = { showKbDialog = true },
            embedStatus = embedStatus,
            onPickEmbedModel = { embedModelPicker.launch("*/*") }
        )
    }
    
    // Диалог базы знаний
    if (showKbDialog) {
        KnowledgeBaseDialog(
            showKbDialog = showKbDialog,
            refreshTrigger = refreshTrigger,
            onRefreshTriggerChange = { refreshTrigger = it },
            baseToUpdateId = baseToUpdateId,
            onBaseToUpdateIdChange = { baseToUpdateId = it },
            addKbFilePickerLauncher = addKbFilePickerLauncher,
            updateKbFilePickerLauncher = updateKbFilePickerLauncher,
            ragEngine = ragEngine,
            isProcessing = isProcessing,
            onDismiss = { showKbDialog = false }
        )
    }
    // Диалог логов
    if (showLogDialog) {
        LogDialog(context, appLogFile, nativeLogFile) { showLogDialog = false }
    }
}
