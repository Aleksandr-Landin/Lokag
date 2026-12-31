package com.alexandr.iskrinka.app

import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.alexandr.iskrinka.app.rag.KnowledgeBase
import com.alexandr.iskrinka.app.rag.RagEngine

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KnowledgeBaseDialog(
    showKbDialog: Boolean,
    refreshTrigger: Int,
    onRefreshTriggerChange: (Int) -> Unit,
    baseToUpdateId: String?,
    onBaseToUpdateIdChange: (String?) -> Unit,
    addKbFilePickerLauncher: ManagedActivityResultLauncher<String, Uri?>,
    updateKbFilePickerLauncher: ManagedActivityResultLauncher<String, Uri?>,
    ragEngine: RagEngine,
    isProcessing: Boolean,
    onDismiss: () -> Unit
) {
    if (!showKbDialog) return

    val bases by produceState(initialValue = emptyList<KnowledgeBase>(), showKbDialog, refreshTrigger) {
        value = ragEngine.getAllBases()
    }

    // Состояние для открытия диалога настроек конкретной базы
    var showSettingsForBase by remember { mutableStateOf<KnowledgeBase?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("📚 База знаний") },
        text = {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                Button(
                    onClick = { addKbFilePickerLauncher.launch("*/*") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isProcessing
                ) {
                    Text(if (isProcessing) "⏳ Обработка..." else "➕ Добавить новый файл (TXT, MD, PDF, DOCX)")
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
                                    onRefreshTriggerChange(refreshTrigger + 1)
                                }
                            )
                            Column(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
                                Text(base.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                                Text(
                                    if (base.isActive) "✅ Активна (${base.chunkCount} чанков)" else "⏸️ Неактивна",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                // Индикатор индивидуальных настроек
                                if (base.customChunkSize > 0 || base.customTopK > 0) {
                                    Text(
                                        "⚙️ Индивидуальные настройки",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            
                            // Кнопка индивидуальных настроек
                            IconButton(onClick = { showSettingsForBase = base }) {
                                Icon(Icons.Default.Settings, contentDescription = "Настройки чанкинга")
                            }
                            
                            IconButton(onClick = {
                                onBaseToUpdateIdChange(base.id)
                                updateKbFilePickerLauncher.launch("*/*")
                            }) {
                                Icon(Icons.Default.Refresh, contentDescription = "Обновить файл")
                            }
                            
                            IconButton(onClick = {
                                ragEngine.deleteBase(base.id)
                                onRefreshTriggerChange(refreshTrigger + 1)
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
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        }
    )

    // Диалог индивидуальных настроек базы
    if (showSettingsForBase != null) {
        BaseSettingsDialog(
            base = showSettingsForBase!!,
            ragEngine = ragEngine,
            onDismiss = {
                showSettingsForBase = null
                onRefreshTriggerChange(refreshTrigger + 1) // Обновляем список после сохранения
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BaseSettingsDialog(
    base: KnowledgeBase,
    ragEngine: RagEngine,
    onDismiss: () -> Unit
) {
    val defaultChunkSize = ragEngine.getRagChunkSize()
    val defaultTopK = ragEngine.getRagTopK()

    var useCustom by remember { mutableStateOf(base.customChunkSize > 0 || base.customTopK > 0) }
    var customChunkSize by remember { 
        mutableStateOf(if (base.customChunkSize > 0) base.customChunkSize.toFloat() else defaultChunkSize.toFloat()) 
    }
    var customTopK by remember { 
        mutableStateOf(if (base.customTopK > 0) base.customTopK.toFloat() else defaultTopK.toFloat()) 
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("⚙️ Настройки: ${base.name}") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = useCustom, 
                        onCheckedChange = { useCustom = it }
                    )
                    Text("Использовать индивидуальные настройки")
                }
                
                Spacer(Modifier.height(8.dp))
                
                Text("Размер чанка: ${customChunkSize.toInt()} (по умолчанию: $defaultChunkSize)")
                Slider(
                    value = customChunkSize,
                    onValueChange = { customChunkSize = it },
                    valueRange = 200f..800f,
                    steps = 11,
                    enabled = useCustom
                )
                
                Text("Чанков в запросе (topK): ${customTopK.toInt()} (по умолчанию: $defaultTopK)")
                Slider(
                    value = customTopK,
                    onValueChange = { customTopK = it },
                    valueRange = 1f..8f,
                    steps = 6,
                    enabled = useCustom
                )
                
                Text(
                    "💡 Изменение применится при следующей загрузке/обновлении файла.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (useCustom) {
                    ragEngine.updateBaseSettings(base.id, customChunkSize.toInt(), customTopK.toInt())
                } else {
                    ragEngine.updateBaseSettings(base.id, -1, -1) // Сброс к общим настройкам
                }
                onDismiss()
            }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}
