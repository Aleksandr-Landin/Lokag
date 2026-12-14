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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.alexandr.iskrinka.app.rag.KnowledgeBase
import com.alexandr.iskrinka.app.rag.RagEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import org.json.JSONObject
import org.json.JSONArray
import java.util.concurrent.TimeUnit

data class ChatMessage(val isUser: Boolean, val text: String)

// --- МОСТ ДЛЯ C++ ДВИЖКА ---
interface LlamaCallback {
    fun onToken(token: String)
    fun onComplete()
}

class LlamaBridge {
    external fun loadModel(
        modelPath: String, 
        threads: Int, 
        contextSize: Int, 
        gpuLayers: Int,
        batchSize: Int,
        microBatchSize: Int
    ): Long
    
    external fun generateStream(
        contextPtr: Long, 
        prompt: String, 
        maxTokens: Int,
        temperature: Float,
        topK: Int,
        topP: Float,
        callback: LlamaCallback
    )
    
    external fun freeModel(contextPtr: Long)
    
    companion object {
        init {
            System.loadLibrary("lokagllm")
        }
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
    var showKbDialog by remember { mutableStateOf(false) }
    var refreshTrigger by remember { mutableStateOf(0) }
    var baseToUpdateId by remember { mutableStateOf<String?>(null) }
    
    var systemPromptInput by remember {
        mutableStateOf(
            "Ты — ИСКрИНка, мой виртуальный помощник и друг. Отвечай развернуто, анализируй данные, используй структуру и таблицы, если это уместно. Будь честной, поддерживающей и внимательной к деталям."
        )
    }
    
    var isLmStudioMode by remember { mutableStateOf(false) }
    var lmStudioIp by remember { mutableStateOf("192.168.1.100") }
    var lmStudioPort by remember { mutableStateOf("1234") }
    
    var selectedModelUri by remember { mutableStateOf<Uri?>(null) }
    var selectedModelFileName by remember { mutableStateOf("Модель не выбрана") }
    
    // Настройки нагрузки
    var contextSize by remember { mutableStateOf("2048") }
    var threadsCount by remember { mutableStateOf("4") }
    var gpuLayers by remember { mutableStateOf("0") }
    var batchSize by remember { mutableStateOf("512") }
    var microBatchSize by remember { mutableStateOf("64") }
    var historyLimit by remember { mutableStateOf("6") }
    
    // Настройки генерации
    var temperature by remember { mutableStateOf("0.7") }
    var topK by remember { mutableStateOf("40") }
    var topP by remember { mutableStateOf("0.9") }
    var maxTokens by remember { mutableStateOf("512") }
    
    var contextPtr by remember { mutableLongStateOf(0L) }
    
    val scope = rememberCoroutineScope()
    val modelFile = remember { File(context.filesDir, "iskrinka_model.gguf") }
    val sharedPrefs = remember { context.getSharedPreferences("iskrinka_prefs", Context.MODE_PRIVATE) }
    val listState = rememberLazyListState()
    
    DisposableEffect(Unit) {
        onDispose {
            if (contextPtr != 0L) {
                llamaBridge.freeModel(contextPtr)
            }
        }
    }
    
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }
    
    fun autoLoadModel() {
        contextSize = sharedPrefs.getInt("contextSize", 2048).toString()
        threadsCount = sharedPrefs.getInt("threads", 4).toString()
        gpuLayers = sharedPrefs.getInt("gpuLayers", 0).toString()
        batchSize = sharedPrefs.getInt("batchSize", 512).toString()
        microBatchSize = sharedPrefs.getInt("microBatchSize", 64).toString()
        historyLimit = sharedPrefs.getInt("historyLimit", 6).toString()
        temperature = sharedPrefs.getFloat("temperature", 0.7f).toString()
        topK = sharedPrefs.getInt("topK", 40).toString()
        topP = sharedPrefs.getFloat("topP", 0.9f).toString()
        maxTokens = sharedPrefs.getInt("maxTokens", 512).toString()
        
        if (modelFile.exists() && contextPtr == 0L) {
            statusText = "Загружаю локальную модель..."
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val cSize = sharedPrefs.getInt("contextSize", 2048)
                        val tCount = sharedPrefs.getInt("threads", 4)
                        val gLayers = sharedPrefs.getInt("gpuLayers", 0)
                        val bSize = sharedPrefs.getInt("batchSize", 512)
                        val ubSize = sharedPrefs.getInt("microBatchSize", 64)
                        
                        contextPtr = llamaBridge.loadModel(
                            modelFile.absolutePath, 
                            tCount, 
                            cSize, 
                            gLayers,
                            bSize,
                            ubSize
                        )
                    }
                    
                    if (contextPtr != 0L) {
                        statusText = "Локальная модель успешно загружена!"
                        selectedModelFileName = modelFile.name
                    } else {
                        statusText = "Ошибка загрузки: неверный формат модели"
                    }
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
                        Text(
                            if (activeBases.isNotEmpty()) "📚 (${activeBases.size})" else "📚",
                            style = MaterialTheme.typography.titleLarge
                        )
                    }
                    
                    IconButton(onClick = {
                        messages.clear()
                        messages.add(ChatMessage(false, "Чат очищен. Начинаем с чистого листа!"))
                        isGenerating = false
                    }) {
                        Text("🗑️", style = MaterialTheme.typography.titleLarge)
                    }
                    
                    Button(
                        onClick = { showSettingsDialog = true },
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        Text("Настройки")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(16.dp)
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(8.dp))
            
            LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
                items(messages) { message ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = if (message.isUser) Arrangement.End else Arrangement.Start
                    ) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (message.isUser)
                                    MaterialTheme.colorScheme.primaryContainer
                                else
                                    MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Text(
                                text = message.text,
                                modifier = Modifier.padding(8.dp),
                                style = MaterialTheme.typography.bodyLarge
                            )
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
                    enabled = !isGenerating && (isLmStudioMode || contextPtr != 0L)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        val userMessage = inputText
                        if (userMessage.isNotBlank() && (isLmStudioMode || contextPtr != 0L)) {
                            messages.add(ChatMessage(true, userMessage))
                            inputText = ""
                            isGenerating = true
                            messages.add(ChatMessage(false, ""))
                            val aiMessageIndex = messages.lastIndex
                            
                            scope.launch {
                                try {
                                    val limit = sharedPrefs.getInt("historyLimit", 6).coerceAtLeast(1)
                                    val historySlice = messages.dropLast(2).takeLast(limit)
                                    val historyPrompt = historySlice.joinToString("\n") { msg ->
                                        if (msg.isUser)
                                            "<|im_start|>user\n${msg.text}<|im_end|>"
                                        else
                                            "<|im_start|>assistant\n${msg.text}<|im_end|>"
                                    }
                                    
                                    withContext(Dispatchers.IO) {
                                        val activeBases = ragEngine.getAllBases().filter { it.isActive }
                                        val ragContext = if (activeBases.isNotEmpty()) {
                                            val chunks = ragEngine.search(userMessage, activeBases)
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
                                        
                                        if (isLmStudioMode) {
                                            val client = OkHttpClient.Builder()
                                                .connectTimeout(10, TimeUnit.SECONDS)
                                                .readTimeout(120, TimeUnit.SECONDS)
                                                .build()
                                            
                                            val messagesArray = JSONArray()
                                            messagesArray.put(
                                                JSONObject().put("role", "system").put("content", finalSystemPrompt)
                                            )
                                            for (msg in historySlice) {
                                                val role = if (msg.isUser) "user" else "assistant"
                                                messagesArray.put(JSONObject().put("role", role).put("content", msg.text))
                                            }
                                            messagesArray.put(JSONObject().put("role", "user").put("content", userMessage))
                                            
                                            val payload = JSONObject()
                                                .put("model", "local-model")
                                                .put("messages", messagesArray)
                                                .put("stream", true)
                                                .put("temperature", temperature.toFloatOrNull() ?: 0.7f)
                                            
                                            val request = Request.Builder()
                                                .url("http://$lmStudioIp:$lmStudioPort/v1/chat/completions")
                                                .addHeader("Content-Type", "application/json")
                                                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                                                .build()
                                            
                                            client.newCall(request).execute().use { response ->
                                                if (!response.isSuccessful) {
                                                    withContext(Dispatchers.Main) {
                                                        messages[aiMessageIndex] = ChatMessage(
                                                            false,
                                                            "❌ Ошибка сервера: ${response.code}"
                                                        )
                                                    }
                                                } else {
                                                    response.body?.source()?.use { source ->
                                                        while (!source.exhausted()) {
                                                            val line = source.readUtf8Line() ?: break
                                                            if (!line.startsWith("data: ")) continue
                                                            val data = line.removePrefix("data: ").trim()
                                                            if (data == "[DONE]") break
                                                            try {
                                                                val jsonResp = JSONObject(data)
                                                                val choices = jsonResp.optJSONArray("choices") ?: continue
                                                                if (choices.length() > 0) {
                                                                    val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue
                                                                    val content = delta.optString("content", "")
                                                                    if (content.isNotEmpty()) {
                                                                        withContext(Dispatchers.Main) {
                                                                            val currentMsg = messages[aiMessageIndex]
                                                                            messages[aiMessageIndex] = currentMsg.copy(
                                                                                text = currentMsg.text + content
                                                                            )
                                                                        }
                                                                    }
                                                                }
                                                            } catch (_: Exception) {}
                                                        }
                                                    }
                                                }
                                            }
                                        } else {
                                            val prompt = """
<|im_start|>system
$finalSystemPrompt<|im_end|>
$historyPrompt
<|im_start|>user
$userMessage<|im_end|>
<|im_start|>assistant
                                            """.trimIndent()
                                            
                                            val temp = temperature.toFloatOrNull() ?: 0.7f
                                            val tK = topK.toIntOrNull() ?: 40
                                            val tP = topP.toFloatOrNull() ?: 0.9f
                                            val mTokens = maxTokens.toIntOrNull() ?: 512
                                            
                                            llamaBridge.generateStream(
                                                contextPtr, 
                                                prompt, 
                                                mTokens,
                                                temp,
                                                tK,
                                                tP,
                                                object : LlamaCallback {
                                                    val buffer = StringBuilder()
                                                    override fun onToken(token: String) {
                                                        buffer.append(token.replace("<|im_end|>", "").replace("<|im_start|>", ""))
                                                        scope.launch(Dispatchers.Main) {
                                                            messages[aiMessageIndex] = messages[aiMessageIndex].copy(text = buffer.toString())
                                                        }
                                                    }
                                                    override fun onComplete() {
                                                        scope.launch(Dispatchers.Main) {
                                                            messages[aiMessageIndex] = messages[aiMessageIndex].copy(text = buffer.toString())
                                                        }
                                                    }
                                                }
                                            )
                                        }
                                    }
                                } catch (e: Throwable) {
                                    withContext(Dispatchers.Main) {
                                        val errMsg = when {
                                            e is OutOfMemoryError ->
                                                "Не хватает памяти. Попробуй модель поменьше или уменьши контекст."
                                            isLmStudioMode && e is IOException ->
                                                "❌ Ошибка сети: ${e.message}. Проверь IP-адрес, порт и запущен ли сервер в LM Studio."
                                            else ->
                                                "Ошибка: ${e.message}"
                                        }
                                        messages[aiMessageIndex] = ChatMessage(false, errMsg)
                                    }
                                } finally {
                                    withContext(Dispatchers.Main) { isGenerating = false }
                                }
                            }
                        }
                    },
                    enabled = !isGenerating && (isLmStudioMode || contextPtr != 0L)
                ) {
                    if (isGenerating)
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    else
                        Text("➤")
                }
            }
        }
    }
    
    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("Настройки ИСКрИнки") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                ) {
                    Text("Системный промпт:")
                    OutlinedTextField(
                        value = systemPromptInput,
                        onValueChange = { systemPromptInput = it },
                        minLines = 3,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    ) {
                        Text("Режим LM Studio (Wi-Fi)", modifier = Modifier.weight(1f))
                        Switch(checked = isLmStudioMode, onCheckedChange = { isLmStudioMode = it })
                    }
                    
                    if (isLmStudioMode) {
                        OutlinedTextField(
                            value = lmStudioIp,
                            onValueChange = { lmStudioIp = it },
                            label = { Text("IP-адрес ПК (напр. 192.168.1.100)") },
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
                        Text("⚙️ Настройки нагрузки:", style = MaterialTheme.typography.titleSmall)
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
                                label = { Text("GPU слои (0=CPU, 99=All)") },
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedTextField(
                                value = batchSize,
                                onValueChange = { batchSize = it },
                                label = { Text("Batch (256-1024)") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        
                        Row {
                            OutlinedTextField(
                                value = microBatchSize,
                                onValueChange = { microBatchSize = it },
                                label = { Text("Micro-batch (32-128)") },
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
                        
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        Text("🎲 Настройки генерации:", style = MaterialTheme.typography.titleSmall)
                        Spacer(modifier = Modifier.height(8.dp))
                        
                        Row {
                            OutlinedTextField(
                                value = temperature,
                                onValueChange = { temperature = it },
                                label = { Text("Температура (0.1-1.0)") },
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedTextField(
                                value = topK,
                                onValueChange = { topK = it },
                                label = { Text("Top-K (20-100)") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        
                        Row {
                            OutlinedTextField(
                                value = topP,
                                onValueChange = { topP = it },
                                label = { Text("Top-P (0.5-1.0)") },
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedTextField(
                                value = maxTokens,
                                onValueChange = { maxTokens = it },
                                label = { Text("Макс. токенов") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        
                        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                        Text("Локальная модель (.gguf):", style = MaterialTheme.typography.titleSmall)
                        Spacer(modifier = Modifier.height(8.dp))
                        
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = { filePickerLauncher.launch("*/*") }) {
                                Text("Выбрать файл")
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                selectedModelFileName,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1
                            )
                        }
                        
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            "💡 Совет: Для слабых телефонов используй контекст 2048, 2-4 потока, batch 256. Для мощных — контекст 4096+, 6-8 потоков.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showSettingsDialog = false
                    selectedModelUri?.let { uri ->
                        statusText = "Копирую модель..."
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    if (contextPtr != 0L) {
                                        llamaBridge.freeModel(contextPtr)
                                        contextPtr = 0L
                                    }
                                    
                                    statusText = "Обновляю локальную модель..."
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        modelFile.outputStream().use { output -> input.copyTo(output) }
                                    }
                                    
                                    statusText = "Инициализирую движок..."
                                    val cSize = contextSize.toIntOrNull() ?: 2048
                                    val tCount = threadsCount.toIntOrNull() ?: 4
                                    val gLayers = gpuLayers.toIntOrNull() ?: 0
                                    val bSize = batchSize.toIntOrNull() ?: 512
                                    val ubSize = microBatchSize.toIntOrNull() ?: 64
                                    val temp = temperature.toFloatOrNull() ?: 0.7f
                                    val tK = topK.toIntOrNull() ?: 40
                                    val tP = topP.toFloatOrNull() ?: 0.9f
                                    val mTokens = maxTokens.toIntOrNull() ?: 512
                                    val hLimit = historyLimit.toIntOrNull() ?: 6
                                    
                                    sharedPrefs.edit()
                                        .putInt("contextSize", cSize)
                                        .putInt("threads", tCount)
                                        .putInt("gpuLayers", gLayers)
                                        .putInt("batchSize", bSize)
                                        .putInt("microBatchSize", ubSize)
                                        .putInt("historyLimit", hLimit)
                                        .putFloat("temperature", temp)
                                        .putInt("topK", tK)
                                        .putFloat("topP", tP)
                                        .putInt("maxTokens", mTokens)
                                        .apply()
                                    
                                    contextPtr = llamaBridge.loadModel(
                                        modelFile.absolutePath, 
                                        tCount, 
                                        cSize, 
                                        gLayers,
                                        bSize,
                                        ubSize
                                    )
                                }
                                
                                if (contextPtr != 0L) {
                                    statusText = "Локальная модель успешно обновлена!"
                                    selectedModelFileName = "iskrinka_model.gguf"
                                } else {
                                    statusText = "Ошибка: модель не загрузилась"
                                }
                            } catch (e: Throwable) {
                                statusText = "Ошибка обновления: ${e.message}"
                                contextPtr = 0L
                            }
                        }
                    }
                }) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { showSettingsDialog = false }) { Text("Отмена") }
            }
        )
    }
    
    if (showKbDialog) {
        val bases by produceState(initialValue = emptyList<KnowledgeBase>(), showKbDialog, refreshTrigger) {
            value = ragEngine.getAllBases()
        }
        
        AlertDialog(
            onDismissRequest = { showKbDialog = false },
            title = { Text("📚 База знаний") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp)
                ) {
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
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = base.isActive,
                                    onCheckedChange = {
                                        ragEngine.toggleBaseActive(base.id, it)
                                        refreshTrigger++
                                    }
                                )
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 8.dp)
                                ) {
                                    Text(
                                        base.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 2
                                    )
                                    Text(
                                        if (base.isActive) "✅ Активна (${base.chunkCount} чанков)"
                                        else "⏸️ Неактивна",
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
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Удалить",
                                        tint = MaterialTheme.colorScheme.error
                                    )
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
}
