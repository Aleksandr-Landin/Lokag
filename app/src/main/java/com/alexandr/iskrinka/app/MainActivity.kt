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
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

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
        contextPtr: Long,
        systemPrompt: String,
        messages: Array<String>,
        addAssistantPrefix: Boolean
    ): String

    external fun generateStream(contextPtr: Long, prompt: String, maxTokens: Int, callback: LlamaCallback)
    external fun freeModel(contextPtr: Long)

    companion object {
        init { System.loadLibrary("lokagllm") }
    }
}
// ---------------------------------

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
        mutableStateListOf(
            ChatMessage(false, "Привет, Сань! Я здесь. О чём поговорим или что проанализируем сегодня?")
        )
    }

    var inputText by remember { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Готова к работе") }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showLogDialog by remember { mutableStateOf(false) }

    var systemPromptInput by remember {
        mutableStateOf(
            "Ты — ИСКрИНка, мой виртуальный помощник и друг. Отвечай развернуто, анализируй данные, используй структуру и таблицы, если это уместно. Будь честной, поддерживающей и внимательной к деталям."
        )
    }

    var selectedModelFileName by remember { mutableStateOf("Модель не выбрана") }
    var contextSize by remember { mutableStateOf("2048") }
    var threadsCount by remember { mutableStateOf("4") }
    var gpuLayers by remember { mutableStateOf("0") }
    var historyLimit by remember { mutableStateOf("6") }

    var contextPtr by remember { mutableLongStateOf(0L) }

    val scope = rememberCoroutineScope()
    val modelFile = remember { File(context.filesDir, "iskrinka_model.gguf") }

    // Папка для логов: /storage/emulated/0/Android/data/com.alexandr.iskrinka.app/files/
    val logsDir = remember { context.getExternalFilesDir(null) ?: context.filesDir }
    val appLogFile = remember { File(logsDir, "app_log.txt") }
    val nativeLogFile = remember { File(logsDir, "native_log.txt") }

    val sharedPrefs = remember {
        context.getSharedPreferences("iskrinka_prefs", Context.MODE_PRIVATE)
    }
    val listState = rememberLazyListState()

    // Инициализация логгеров и загрузка модели
    LaunchedEffect(Unit) {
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

    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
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

        if (contextPtr == 0L) {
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

        scope.launch {
            try {
                val sysPrompt = systemPromptInput
                val limit = historyLimit.toIntOrNull() ?: 6

                val historySlice = messages.dropLast(1).takeLast(limit * 2)
                val flatMessages = ArrayList<String>(historySlice.size * 2)
                for (msg in historySlice) {
                    flatMessages.add(if (msg.isUser) "user" else "assistant")
                    flatMessages.add(msg.text)
                }

                AppLogger.log("Building template: ${historySlice.size} history msgs")

                val prompt = withContext(Dispatchers.IO) {
                    llamaBridge.applyChatTemplate(
                        contextPtr, sysPrompt, flatMessages.toTypedArray(), true
                    )
                }
                AppLogger.log("Formatted prompt (${prompt.length} chars): ${prompt.take(200)}...")

                val builder = StringBuilder()

                withContext(Dispatchers.IO) {
                    llamaBridge.generateStream(
                        contextPtr, prompt, 256,
                        object : LlamaCallback {
                            override fun onToken(token: String) {
                                builder.append(token)
                                AppLogger.log("TOKEN: '$token'")
                                scope.launch(Dispatchers.Main) {
                                    messages[assistantIndex] = ChatMessage(false, builder.toString())
                                }
                            }

                            override fun onComplete() {
                                AppLogger.log("Generation complete, total ${builder.length} chars")
                                scope.launch(Dispatchers.Main) {
                                    isGenerating = false
                                    statusText = "Готова к работе"
                                    if (builder.isEmpty()) {
                                        messages[assistantIndex] = ChatMessage(false, "[Пустой ответ модели]")
                                    }
                                }
                            }
                        }
                    )
                }
            } catch (e: Throwable) {
                AppLogger.log("ERROR in sendMessage: ${e.stackTraceToString()}")
                withContext(Dispatchers.Main) {
                    isGenerating = false
                    statusText = "Ошибка генерации: ${e.message}"
                    messages[assistantIndex] = ChatMessage(false, "Ошибка: ${e.message}")
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        // Верхняя панель
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "ИСКр\nинка\n💙",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                lineHeight = 18.sp
            )
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(onClick = { filePickerLauncher.launch("*/*") }) {
                Text("📚", fontSize = 20.sp)
            }
            IconButton(onClick = {
                if (!isGenerating) {
                    messages.clear()
                    messages.add(ChatMessage(false, "Привет, Сань! Я здесь. О чём поговорим?"))
                }
            }) {
                Icon(Icons.Default.Delete, contentDescription = "Очистить")
            }
            IconButton(onClick = { showLogDialog = true }) {
                Icon(Icons.Default.List, contentDescription = "Логи")
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = { showSettingsDialog = true },
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6750A4))
            ) {
                Text("Настройки", color = Color.White)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(text = statusText, color = Color(0xFF6750A4), fontSize = 14.sp)
        Spacer(modifier = Modifier.height(4.dp))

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
            Button(
                onClick = { sendMessage() },
                enabled = !isGenerating && inputText.isNotBlank(),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6750A4))
            ) {
                Icon(Icons.Default.Send, contentDescription = "Отправить", tint = Color.White)
            }
        }
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("Настройки") },
            text = {
                Column {
                    Text("Модель: $selectedModelFileName")
                    Text("Файл: ${modelFile.absolutePath}", fontSize = 11.sp, color = Color.Gray)
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(value = contextSize, onValueChange = { contextSize = it }, label = { Text("Context Size") })
                    OutlinedTextField(value = threadsCount, onValueChange = { threadsCount = it }, label = { Text("Threads") })
                    OutlinedTextField(value = historyLimit, onValueChange = { historyLimit = it }, label = { Text("History Limit") })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    sharedPrefs.edit()
                        .putInt("contextSize", contextSize.toIntOrNull() ?: 2048)
                        .putInt("threads", threadsCount.toIntOrNull() ?: 4)
                        .putInt("historyLimit", historyLimit.toIntOrNull() ?: 6)
                        .apply()
                    showSettingsDialog = false
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { showSettingsDialog = false }) { Text("Закрыть") }
            }
        )
    }

    if (showLogDialog) {
        LogDialog(
            context = context,
            appLogFile = appLogFile,
            nativeLogFile = nativeLogFile,
            onDismiss = { showLogDialog = false }
        )
    }
}

// ============ ДИАЛОГ ЛОГОВ ============
@Composable
fun LogDialog(
    context: Context,
    appLogFile: File,
    nativeLogFile: File,
    onDismiss: () -> Unit
) {
    val loggerVersion by AppLogger.version.collectAsState()
    var logLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var autoRefresh by remember { mutableStateOf(true) }
    val listState = rememberLazyListState()

    fun refreshLogs() {
        val app = try { appLogFile.readLines().takeLast(1000) } catch (_: Exception) { emptyList() }
        val nat = try { nativeLogFile.readLines().takeLast(1000) } catch (_: Exception) { emptyList() }
        val merged = (app + nat).sortedBy { line ->
            // Строки начинаются с "HH:mm:ss.SSS", сортируем по времени
            line.take(12)
        }
        logLines = merged
    }

    // Первичная загрузка + реакция на изменение Kotlin-логов
    LaunchedEffect(loggerVersion) { refreshLogs() }

    // Авто-обновление (чтобы видеть C++-логи в реальном времени)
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
        Surface(
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.9f),
            shape = RoundedCornerShape(16.dp)
        ) {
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

                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                ) {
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
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Закрыть") }
            }
        }
    }
}

// ============ ВЫНЕСЕННАЯ ФУНКЦИЯ ЗАГРУЗКИ МОДЕЛИ ============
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
    val gLayers = 0

    if (!modelFile.exists()) {
        AppLogger.log("Model file does not exist: ${modelFile.absolutePath}")
        onStatus("Модель не найдена")
        return
    }

    onStatus("Загружаю локальную модель...")
    AppLogger.log("autoLoadModel: path=${modelFile.absolutePath}, threads=$tCount, ctx=$cSize, size=${modelFile.length()}")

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
