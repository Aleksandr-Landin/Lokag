package com.alexandr.iskrinka.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.alexandr.iskrinka.app.rag.Chunk
import com.alexandr.iskrinka.app.rag.KnowledgeBase
import com.alexandr.iskrinka.app.rag.RagEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.codeshipping.llamakotlin.LlamaConfig
import org.codeshipping.llamakotlin.LlamaModel
import java.io.File
import java.util.UUID

// ✅ ИМПОРТЫ ДЛЯ СЕТИ (LM Studio)
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import org.json.JSONObject
import org.json.JSONArray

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

    val messages = remember { mutableStateListOf(ChatMessage(false, "Привет, Сань! Я здесь. О чём поговорим или что проанализируем сегодня?")) }
    var inputText by remember { mutableStateOf("") }
    var isGenerating by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Готова к работе") }

    var showSettingsDialog by remember { mutableStateOf(false) }
    var showKbDialog by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableStateOf(0) }
    var baseToUpdateId by remember { mutableStateOf<String?>(null) }

    var systemPromptInput by remember { mutableStateOf("Ты — ИСКрИНка, мой виртуальный помощник и друг. Отвечай развернуто, анализируй данные, используй структуру и таблицы, если это уместно. Будь честной, поддерживающей и внимательной к деталям.") }

    // ✅ ПЕРЕМЕННЫЕ ДЛЯ LM STUDIO (Wi-Fi)
    var isLmStudioMode by remember { mutableStateOf(false) }
    var lmStudioIp by remember { mutableStateOf("192.168.1.100") }
    var lmStudioPort by remember { mutableStateOf("1234") }

    var selectedModelUri by remember { mutableStateOf<Uri?>(null) }
    var selectedModelFileName by remember { mutableStateOf("Модель не выбрана") }
    var contextSize by remember { mutableStateOf("1024") }
    var threadsCount by remember { mutableStateOf("4") }
    var historyLimit by remember { mutableStateOf("6") }

    var llamaModel by remember { mutableStateOf<LlamaModel?>(null) }
    val scope = rememberCoroutineScope()
    val modelFile = remember { File(context.filesDir, "iskrinka_model.gguf") }
    val sharedPrefs = remember { context.getSharedPreferences("iskrinka_prefs", Context.MODE_PRIVATE) }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    fun autoLoadModel() {
        contextSize = sharedPrefs.getInt("contextSize", 1024).toString()
        threadsCount = sharedPrefs.getInt("threads", 4).toString()
        historyLimit = sharedPrefs.getInt("historyLimit", 6).toString()
        if (modelFile.exists() && llamaModel == null) {
            statusText = "Загружаю локальную модель..."
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val config = LlamaConfig(contextSize = sharedPrefs.getInt("contextSize", 1024), threads = sharedPrefs.getInt("threads", 4))
                        llamaModel = LlamaModel.load(modelPath = modelFile.absolutePath, config = config)
                    }
                    statusText = "Локальная модель успешно загружена!"
                    selectedModelFileName = modelFile.name
                } catch (e: Throwable) {
                    statusText = "Ошибка загрузки модели: ${e.message}"
                }
            }
        }
    }

    LaunchedEffect(Unit) { autoLoadModel() }

    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            selectedModelUri = uri
            selectedModelFileName = uri.lastPathSegment ?: "Выбранный файл"
        }
    }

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

    val updateKbFilePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && baseToUpdateId != null) {
            val id = baseToUpdateId!!
            scope.launch {
                try {
                    val destFile = context.filesDir.listFiles()?.firstOrNull { it.name == "rag_$id" || it.name.startsWith("rag_$id.") }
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("ИСКрИНка 💙") },
                actions = {
                    val activeBases = ragEngine.getAllBases().filter { it.isActive }
                    IconButton(onClick = {
                        refreshTrigger++
                        showKbDialog = true
                    }) {
                        Text(if (activeBases.isNotEmpty()) "📚 (${activeBases.size})" else "📚", style = MaterialTheme.typography.titleLarge)
                    }
                    IconButton(onClick = {
                        messages.clear()
                        messages.add(ChatMessage(false, "Чат очищен. Начинаем с чистого листа!"))
                        isGenerating = false
                    }) {
                        Text("🗑️", style = MaterialTheme.typography.titleLarge)
                    }
                    Button(onClick = { showSettingsDialog = true }, modifier = Modifier.padding(end = 8.dp)) {
                        Text("Настройки")
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding).fillMaxSize().padding(16.dp)) {
            Text(text = statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.height(8.dp))

            LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                items(messages) { message ->
                    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = if (message.isUser) Arrangement.End else Arrangement.Start) {
                        Card(colors = CardDefaults.cardColors(containerColor = if (message.isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                            Text(text = message.text, modifier = Modifier.padding(8.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Напиши сообщение...") },
                    enabled = !isGenerating && (isLmStudioMode || llamaModel != null)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(onClick = {
                    val userMessage = inputText
                    if (userMessage.isNotBlank() && (isLmStudioMode || llamaModel != null)) {
                        messages.add(ChatMessage(true, userMessage))
                        inputText = ""
                        isGenerating = true
                        messages.add(ChatMessage(false, ""))
                        val aiMessageIndex = messages.lastIndex

                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    val limit = sharedPrefs.getInt("historyLimit", 6).coerceAtLeast(1)
                                    val historySlice = messages.dropLast(1).takeLast(limit)
                                    val historyPrompt = historySlice.joinToString("\n") { msg ->
                                        if (msg.isUser) "
