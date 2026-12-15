package com.alexandr.iskrinka.app

import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.window.Dialog
import androidx.documentfile.provider.DocumentFile
import com.alexandr.iskrinka.app.rag.KnowledgeBase
import com.alexandr.iskrinka.app.rag.RagEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

data class ChatMessage(val isUser: Boolean, val text: String)

// ============ ЛОГГЕР ПРИЛОЖЕНИЯ ============
object AppLogger {
    private val buffer: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val _version = MutableStateFlow(0)
    val version = _version.asStateFlow()
    var file: File? = null
    private val fileLock = Any()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(msg: String) {
        val line = "${fmt.format(Date())} [K] $msg"
        buffer.add(line)
        if (buffer.size > 3000) buffer.removeAt(0)
        _version.value++
        synchronized(fileLock) {
            try { file?.appendText(line + "\n") } catch (_: Exception) {}
        }
    }

    fun snapshot(): List<String> = synchronized(buffer) { buffer.toList() }

    fun clear() {
        buffer.clear()
        _version.value++
        synchronized(fileLock) {
            try { file?.writeText("") } catch (_: Exception) {}
        }
    }
}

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

    companion object {
        init { System.loadLibrary("lokagllm") }
    }
}

// --- КЛИЕНТ ДЛЯ LM STUDIO (ИСПРАВЛЕННЫЙ) ---
class LmStudioClient(private val baseUrl: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun generateStream(
        messages: List<Pair<String, String>>,
        systemPrompt: String,
        maxTokens: Int,
        callback: LlamaCallback
    ) {
        Thread {
            try {
                val messagesArray = JSONArray()
                messagesArray.put(JSONObject().put("role", "system").put("content", systemPrompt))
                for ((role, content) in messages) {
                    messagesArray.put(JSONObject().put("role", role).put("content", content))
                }
                val json = JSONObject().apply {
                    put("model", "local-model")
                    put("messages", messagesArray)
                    put("stream", true)
                    put("temperature", 0.7)
                    put("max_tokens", maxTokens)
                }
                val request = Request.Builder()
                    .url("$baseUrl/chat/completions")
                    .addHeader("Content-Type", "application/json")
                    .post(json.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                AppLogger.log("LM Studio: sending request to $baseUrl/chat/completions (max_tokens=$maxTokens)")
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        AppLogger.log("LM Studio error: ${response.code}")
                        callback.onComplete()
                        return@Thread
                    }
                    val source = response.body?.source() ?: return@Thread
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        if (line.startsWith("data: ")) {
                            val data = line.removePrefix("data: ").trim()
                            if (data == "[DONE]") break
                            try {
                                val jsonObj = JSONObject(data)
                                val choices = jsonObj.optJSONArray("choices") ?: continue
                                if (choices.length() > 0) {
                                    val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue
                                    val content = delta.optString("content", "")
                                    if (content.isNotEmpty()) callback.onToken(content)
                                }
                            } catch (_: Exception) {}
                        }
                    }
                    callback.onComplete()
                }
            } catch (e: Exception) {
                AppLogger.log("LM Studio connection error: ${e.message}")
                callback.onComplete()
            }
        }.start()
    }
}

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
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showLogDialog by remember { mutableStateOf(false) }
    var showKbDialog by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableStateOf(0) }
    var baseToUpdateId by remember { mutableStateOf<String?>(null) }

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

    // Выбор файла для RAG
    val addKbFilePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                try {
                    val fileName = DocumentFile.fromSingleUri(context, uri)?.name ?: uri.lastPathSegment ?: "unknown.txt"
                    val id = UUID.randomUUID().toString()
                    val ext = fileName.substringAfterLast('.', "txt").lowercase()
                    val destFile = File(context.filesDir, "rag_$id.$ext")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        destFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (destFile.length() == 0L) {
                        Toast.makeText(context, "Ошибка: файл пуст", Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    val newBase = KnowledgeBase(id, fileName, fileName, true, 0)
                    ragEngine.saveBase(newBase)
                    val chunkCount = ragEngine.loadAndChunkBase(id, destFile)
                    if (chunkCount > 0) {
                        Toast.makeText(context, "✅ База добавлена, чанков: $chunkCount", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(context, "⚠️ Файл не удалось разбить на чанки", Toast.LENGTH_LONG).show()
                    }
                    refreshTrigger++
                } catch (e: Exception) {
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
                    val chunks = ragEngine.search(userText, activeBases)
                    if (chunks.isNotEmpty()) {
                        "Контекст из базы знаний:\n" +
                                chunks.joinToString("\n---\n") {
                                    "Источник: ${it.sourceName}\nТекст: ${it.text.take(700)}"
                                } +
                                "\n\nОтвечай, опираясь на этот контекст. Если в контексте нет ответа, честно скажи об этом."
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
                            val clean = builder.toString()
                                .replace(Regex("<think>[\\s\\S]*?</think>"), "")
                                .replace(Regex("<think>[\\s\\S]*"), "")
                                .trim()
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
                                val clean = builder.toString()
                                    .replace(Regex("<think>[\\s\\S]*?</think>"), "")
                                    .replace(Regex("<think>[\\s\\S]*"), "")
                                    .trim()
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
            // Кнопка базы знаний
            val activeBases = ragEngine.getAllBases().filter { it.isActive }
            IconButton(onClick = {
                refreshTrigger++
                showKbDialog = true
            }) {
                Text(
                    if (activeBases.isNotEmpty()) "📚 (${activeBases.size})" else "📚",
                    fontSize = 20.sp
                )
            }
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
                onClick = { showSettingsDialog = true },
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

    // Диалог настроек
    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("Настройки") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text("Режим работы:", fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isLmStudioMode, onCheckedChange = { isLmStudioMode = it })
                        Text("Подключение к LM Studio (ПК)")
                    }
                    if (isLmStudioMode) {
                        OutlinedTextField(
                            value = lmStudioIp,
                            onValueChange = { lmStudioIp = it },
                            label = { Text("IP компьютера") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = lmStudioPort,
                            onValueChange = { lmStudioPort = it },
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
                                onValueChange = { contextSize = it },
                                label = { Text("Контекст (2048-8192)") },
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedTextField(
                                value = threadsCount,
                                onValueChange = { threadsCount = it },
                                label = { Text("Потоки CPU (2-8)") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row {
                            OutlinedTextField(
                                value = gpuLayers,
                                onValueChange = { gpuLayers = it },
                                label = { Text("GPU слои (0=CPU)") },
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedTextField(
                                value = historyLimit,
                                onValueChange = { historyLimit = it },
                                label = { Text("Глубина памяти") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row {
                            OutlinedTextField(
                                value = maxTokens,
                                onValueChange = { maxTokens = it },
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
                        onValueChange = { systemPromptInput = it },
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
                        // Перезагружаем модель с новыми настройками
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                if (contextPtr != 0L) {
                                    llamaBridge.freeModel(contextPtr)
                                    contextPtr = 0L
                                }
                                val cSize = contextSize.toIntOrNull() ?: 2048
                                val tCount = threadsCount.toIntOrNull() ?: 4
                                val gLayers = gpuLayers.toIntOrNull() ?: 0
                                contextPtr = llamaBridge.loadModel(modelFile.absolutePath, tCount, cSize, gLayers)
                            }
                            if (contextPtr != 0L) {
                                statusText = "Настройки применены, модель перезагружена"
                            } else {
                                statusText = "Ошибка перезагрузки модели"
                            }
                        }
                    } else {
                        statusText = "Настройки LM Studio сохранены"
                    }
                    showSettingsDialog = false
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { showSettingsDialog = false }) { Text("Закрыть") }
            }
        )
    }

    // Диалог базы знаний
    if (showKbDialog) {
        val bases by produceState(initialValue = emptyList<KnowledgeBase>(), showKbDialog, refreshTrigger) {
            value = ragEngine.getAllBases()
        }
        AlertDialog(
            onDismissRequest = { showKbDialog = false },
            title = { Text("📚 База знаний") },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                    Button(
                        onClick = { addKbFilePickerLauncher.launch("*/*") },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("➕ Добавить новый файл (TXT, MD, PDF, DOCX)")
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyColumn {
                        items(bases) { base ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = base.isActive,
                                    onCheckedChange = {
                                        ragEngine.toggleBaseActive(base.id, it)
                                        refreshTrigger++
                                    }
                                )
                                Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                    Text(base.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                    Text(
                                        if (base.isActive) "✅ Активна (${base.chunkCount} чанков)" else "⏸️ Неактивна",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = {
                                    baseToUpdateId = base.id
                                    updateKbFilePickerLauncher.launch("*/*")
                                }) {
                                    Icon(Icons.Default.Refresh, contentDescription = "Обновить")
                                }
                                IconButton(onClick = {
                                    ragEngine.deleteBase(base.id)
                                    refreshTrigger++
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showKbDialog = false }) { Text("Закрыть") }
            }
        )
    }

    // Диалог логов
    if (showLogDialog) {
        LogDialog(context, appLogFile, nativeLogFile) { showLogDialog = false }
    }
}

// ============ ДИАЛОГ ЛОГОВ ============
@Composable
fun LogDialog(context: Context, appLogFile: File, nativeLogFile: File, onDismiss: () -> Unit) {
    val loggerVersion by AppLogger.version.collectAsState()
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var autoRefresh by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()

    fun refreshLogs() {
        val app = try { appLogFile.readLines().takeLast(1000) } catch (_: Exception) { emptyList() }
        val nat = try { nativeLogFile.readLines().takeLast(1000) } catch (_: Exception) { emptyList() }
        val merged = (app + nat).sortedBy { line -> line.take(12) }
        logLines = merged
    }

    LaunchedEffect(loggerVersion) { refreshLogs() }
    LaunchedEffect(autoRefresh, logLines.size) {
        if (autoRefresh) {
            while (true) {
                delay(700)
                refreshLogs()
            }
        }
    }
    LaunchedEffect(logLines.size) {
        if (logLines.isNotEmpty()) listState.animateScrollToItem(logLines.lastIndex)
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f), shape = RoundedCornerShape(16.dp)) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Логи", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        val all = logLines.joinToString("\n")
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, all)
                        }
                        context.startActivity(Intent.createChooser(intent, "Поделиться логами"))
                    }) { Text("Поделиться") }
                }
                Text(
                    text = "Папка: ${appLogFile.parent}",
                    fontSize = 10.sp,
                    color = Color.Gray,
                    fontFamily = FontFamily.Monospace
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { refreshLogs() }, modifier = Modifier.height(36.dp)) {
                        Text("Обновить", fontSize = 12.sp)
                    }
                    Button(
                        onClick = {
                            AppLogger.clear()
                            nativeLogFile.writeText("")
                            refreshLogs()
                        },
                        modifier = Modifier.height(36.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB3261E))
                    ) {
                        Text("Очистить", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { autoRefresh = !autoRefresh },
                        modifier = Modifier.height(36.dp)
                    ) {
                        Text(if (autoRefresh) "Авто: ON" else "Авто: OFF", fontSize = 12.sp)
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(6.dp))
                LazyColumn(state = listState, modifier = Modifier.weight(1f).fillMaxWidth()) {
                    items(logLines.size) { idx ->
                        Text(
                            text = logLines[idx],
                            fontSize = 10.sp,
                            fontFamily = FontFamily.Monospace,
                            lineHeight = 13.sp
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Закрыть") }
            }
        }
    }
}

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
