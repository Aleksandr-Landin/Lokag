package com.alexandr.iskrinka.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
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
import androidx.compose.ui.window.Dialog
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
import java.util.Collections
import java.util.Date
import java.util.Locale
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
        synchronized(fileLock) { try { file?.writeText("") } catch (_: Exception) {} }
    }
}
// ===========================================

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

    companion object { init { System.loadLibrary("lokagllm") } }
}

// ===========================================
// --- КЛИЕНТ ДЛЯ LM STUDIO (ЛОКАЛЬНАЯ СЕТЬ) ---
class LmStudioClient(private val baseUrl: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun generateStream(prompt: String, callback: LlamaCallback) {
        Thread {
            try {
                val json = JSONObject().apply {
                    put("model", "local-model")
                    put("prompt", prompt)
                    put("max_tokens", 256)
                    put("stream", true)
                }
                val request = Request.Builder()
                    .url("$baseUrl/completions")
                    .post(json.toString().toRequestBody("application/json".toMediaType()))
                    .build()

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
                                val delta = JSONObject(data).optString("choices", "")
                                if (delta.isNotEmpty()) {
                                    val choices = JSONArray(delta)
                                    val text = choices.getJSONObject(0).optString("text", "")
                                    if (text.isNotEmpty()) callback.onToken(text)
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

// ===========================================
// --- RAG ENGINE (УПРОЩЁННАЯ ВЕРСИЯ) ---
class SimpleRagEngine(private val context: Context) {
    private val chunks = mutableListOf<String>()

    fun indexFile(uri: Uri) {
        try {
            val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return
            // Разбиваем на фрагменты по 500 символов
            text.chunked(500).forEach { if (it.isNotBlank()) chunks.add(it) }
            AppLogger.log("RAG: indexed ${chunks.size} chunks from $uri")
        } catch (e: Exception) {
            AppLogger.log("RAG indexing error: ${e.message}")
        }
    }

    fun buildPrompt(query: String, userPrompt: String): String {
        if (chunks.isEmpty()) return userPrompt
        // Простой поиск по совпадению слов
        val scored = chunks.map { chunk ->
            val score = query.lowercase().split(" ").count { chunk.lowercase().contains(it) }
            chunk to score
        }.sortedByDescending { it.second }.take(3).map { it.first }

        return "Контекст:\n${scored.joinToString("\n---\n")}\n\nВопрос: $userPrompt"
    }
}
// ===========================================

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
    val llamaBridge = remember { LlamaBridge() }
    val ragEngine = remember { SimpleRagEngine(context) }

    val messages = remember { mutableStateListOf(ChatMessage(false, "Привет, Сань! Я здесь. О чём поговорим?")) }
    var inputText by remember { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Готова к работе") }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showLogDialog by remember { mutableStateOf(false) }
    var showKbDialog by remember { mutableStateOf(false) }

    // === НАСТРОЙКИ LLM (возвращены) ===
    var systemPromptInput by remember {
        mutableStateOf(
            "Ты — ИСКрИНка, мой виртуальный помощник и друг. Отвечай развернуто, анализируй данные, используй структуру и таблицы, если это уместно. Будь честной, поддерживающей и внимательной к деталям."
        )
    }
    var contextSize by remember { mutableStateOf("2048") }
    var threadsCount by remember { mutableStateOf("4") }
    var historyLimit by remember { mutableStateOf("6") }

    // === РЕЖИМ LM STUDIO (возвращён) ===
    var isLmStudioMode by remember { mutableStateOf(false) }
    var lmStudioIp by remember { mutableStateOf("192.168.1.100") }
    var lmStudioPort by remember { mutableStateOf("1234") }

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
        historyLimit = sharedPrefs.getInt("historyLimit", 6).toString()
        isLmStudioMode = sharedPrefs.getBoolean("isLmStudioMode", false)
        lmStudioIp = sharedPrefs.getString("lmStudioIp", "192.168.1.100") ?: "192.168.1.100"
        lmStudioPort = sharedPrefs.getString("lmStudioPort", "1234") ?: "1234"

        AppLogger.file = appLogFile
        llamaBridge.initLogger(nativeLogFile.absolutePath)
        autoLoadModel()
    }

    DisposableEffect(Unit) {
        onDispose {
            if (contextPtr != 0L) llamaBridge.freeModel(contextPtr)
            llamaBridge.closeLogger()
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    fun saveSettings() {
        sharedPrefs.edit()
            .putString("systemPrompt", systemPromptInput)
            .putInt("contextSize", contextSize.toIntOrNull() ?: 2048)
            .putInt("threads", threadsCount.toIntOrNull() ?: 4)
            .putInt("historyLimit", historyLimit.toIntOrNull() ?: 6)
            .putBoolean("isLmStudioMode", isLmStudioMode)
            .putString("lmStudioIp", lmStudioIp)
            .putString("lmStudioPort", lmStudioPort)
            .apply()
    }

    fun autoLoadModel() {
        if (modelFile.exists() && contextPtr == 0L) {
            statusText = "Загружаю локальную модель..."
            Thread {
                val cSize = sharedPrefs.getInt("contextSize", 2048)
                val tCount = sharedPrefs.getInt("threads", 4)
                val ptr = llamaBridge.loadModel(modelFile.absolutePath, tCount, cSize, 0)
                scope.launch(Dispatchers.Main) {
                    contextPtr = ptr
                    if (ptr != 0L) statusText = "Локальная модель успешно загружена!"
                    else statusText = "Ошибка загрузки модели"
                }
            }.start()
        }
    }

    // Выбор файла для RAG
    val ragFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                statusText = "Индексирую документ..."
                withContext(Dispatchers.IO) { ragEngine.indexFile(uri) }
                statusText = "Документ добавлен в базу знаний!"
            }
        }
    }

    // Выбор модели
    val modelFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                statusText = "Копирую модель..."
                withContext(Dispatchers.IO) {
                    if (contextPtr != 0L) { llamaBridge.freeModel(contextPtr); contextPtr = 0L }
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        modelFile.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                statusText = "Модель обновлена!"
                autoLoadModel()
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

        scope.launch {
            try {
                val limit = historyLimit.toIntOrNull() ?: 6
                val historySlice = messages.dropLast(1).takeLast(limit * 2)
                val flatMessages = ArrayList<String>(historySlice.size * 2)
                for (msg in historySlice) {
                    flatMessages.add(if (msg.isUser) "user" else "assistant")
                    flatMessages.add(msg.text)
                }

                // === RAG: обогащаем промпт, если есть документы ===
                val enrichedUserText = ragEngine.buildPrompt(userText, userText)
                if (enrichedUserText != userText) {
                    // Заменяем последнее сообщение пользователя на обогащённое
                    flatMessages[flatMessages.size - 1] = enrichedUserText
                }

                val builder = StringBuilder()
                if (isLmStudioMode) {
                    // === РЕЖИМ LM STUDIO ===
                    val prompt = llamaBridge.applyChatTemplate(0, systemPromptInput, flatMessages.toTypedArray(), true)
                    val client = LmStudioClient("http://$lmStudioIp:$lmStudioPort/v1")
                    client.generateStream(prompt, object : LlamaCallback {
                        override fun onToken(token: String) {
                            builder.append(token)
                            scope.launch(Dispatchers.Main) { messages[assistantIndex] = ChatMessage(false, builder.toString()) }
                        }
                        override fun onComplete() {
                            scope.launch(Dispatchers.Main) {
                                isGenerating = false
                                statusText = "Готова к работе (LM Studio)"
                            }
                        }
                    })
                } else {
                    // === ЛОКАЛЬНАЯ МОДЕЛЬ ===
                    val prompt = withContext(Dispatchers.IO) {
                        llamaBridge.applyChatTemplate(contextPtr, systemPromptInput, flatMessages.toTypedArray(), true)
                    }
                    withContext(Dispatchers.IO) {
                        llamaBridge.generateStream(contextPtr, prompt, 256, object : LlamaCallback {
                            override fun onToken(token: String) {
                                builder.append(token)
                                scope.launch(Dispatchers.Main) { messages[assistantIndex] = ChatMessage(false, builder.toString()) }
                            }
                            override fun onComplete() {
                                scope.launch(Dispatchers.Main) { isGenerating = false; statusText = "Готова к работе" }
                            }
                        })
                    }
                }
            } catch (e: Throwable) {
                withContext(Dispatchers.Main) {
                    isGenerating = false
                    statusText = "Ошибка: ${e.message}"
                    messages[assistantIndex] = ChatMessage(false, "Ошибка: ${e.message}")
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("ИСКр\nинка\n💙", fontWeight = FontWeight.Bold, fontSize = 16.sp, lineHeight = 18.sp)
            IconButton(onClick = { modelFilePicker.launch("*/*") }) { Text("📚", fontSize = 20.sp) }
            IconButton(onClick = { ragFilePicker.launch("*/*") }) { Text("📄", fontSize = 20.sp) }
            IconButton(onClick = { showLogDialog = true }) { Icon(Icons.Default.List, contentDescription = "Логи") }
            Spacer(modifier = Modifier.weight(1f))
            Button(onClick = { showSettingsDialog = true }, shape = RoundedCornerShape(20.dp)) { Text("Настройки") }
        }
        Text(statusText, color = Color(0xFF6750A4), fontSize = 14.sp)
        LazyColumn(state = listState, modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(messages) { _, msg ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = if (msg.isUser) Arrangement.End else Arrangement.Start) {
                    Box(modifier = Modifier.widthIn(max = 300.dp).background(if (msg.isUser) Color(0xFFEADDFF) else Color(0xFFF3EDF7), RoundedCornerShape(16.dp)).padding(12.dp)) {
                        Text(if (msg.text.isEmpty() && isGenerating) "..." else msg.text, fontSize = 16.sp)
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = inputText, onValueChange = { inputText = it }, modifier = Modifier.weight(1f), placeholder = { Text("Сообщение...") }, enabled = !isGenerating)
            IconButton(onClick = { sendMessage() }, enabled = !isGenerating) { Icon(Icons.Default.Send, contentDescription = "Send") }
        }
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("Настройки") },
            text = {
                Column {
                    Text("Режим работы:", fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isLmStudioMode, onCheckedChange = { isLmStudioMode = it })
                        Text("Подключение к LM Studio (ПК)")
                    }
                    if (isLmStudioMode) {
                        OutlinedTextField(value = lmStudioIp, onValueChange = { lmStudioIp = it }, label = { Text("IP компьютера") })
                        OutlinedTextField(value = lmStudioPort, onValueChange = { lmStudioPort = it }, label = { Text("Порт") })
                    } else {
                        OutlinedTextField(value = contextSize, onValueChange = { contextSize = it }, label = { Text("Context Size") })
                        OutlinedTextField(value = threadsCount, onValueChange = { threadsCount = it }, label = { Text("Threads") })
                    }
                    OutlinedTextField(value = historyLimit, onValueChange = { historyLimit = it }, label = { Text("Лимит истории") })
                    OutlinedTextField(value = systemPromptInput, onValueChange = { systemPromptInput = it }, label = { Text("Системный промпт") }, maxLines = 4)
                }
            },
            confirmButton = {
                TextButton(onClick = { saveSettings(); showSettingsDialog = false }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showSettingsDialog = false }) { Text("Закрыть") } }
        )
    }

    if (showLogDialog) {
        LogDialog(context, appLogFile, nativeLogFile) { showLogDialog = false }
    }
}

// ============ ДИАЛОГ ЛОГОВ ============
@Composable
fun LogDialog(context: Context, appLogFile: File, nativeLogFile: File, onDismiss: () -> Unit) {
    val loggerVersion by AppLogger.version.collectAsState()
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    val listState = rememberLazyListState()

    fun refresh() {
        val app = try { appLogFile.readLines().takeLast(1000) } catch (_: Exception) { emptyList() }
        val nat = try { nativeLogFile.readLines().takeLast(1000) } catch (_: Exception) { emptyList() }
        logLines = (app + nat).sortedBy { it.take(12) }
    }
    LaunchedEffect(loggerVersion) { refresh() }
    LaunchedEffect(Unit) { while (true) { delay(700); refresh() } }
    LaunchedEffect(logLines.size) { if (logLines.isNotEmpty()) listState.animateScrollToItem(logLines.lastIndex) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f), shape = RoundedCornerShape(16.dp)) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("Логи", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("Папка: ${appLogFile.parent}", fontSize = 10.sp, color = Color.Gray, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.height(6.dp))
                LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                    items(logLines.size) { idx -> Text(logLines[idx], fontSize = 10.sp, fontFamily = FontFamily.Monospace) }
                }
                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Закрыть") }
            }
        }
    }
}
