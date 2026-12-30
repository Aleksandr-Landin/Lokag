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
    onDismiss: () -> Unit
) {
    if (!showKbDialog) return

    val bases by produceState(initialValue = emptyList<KnowledgeBase>(), showKbDialog, refreshTrigger) {
        value = ragEngine.getAllBases()
    }

    var showSettingsDialog by remember { mutableStateOf(false) }
    var selectedBase by remember { mutableStateOf<KnowledgeBase?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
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
                            }
                            IconButton(onClick = {
                                selectedBase = base
                                showSettingsDialog = true
                            }) {
                                Icon(Icons.Default.Settings, contentDescription = "Настройки")
                            }
                            IconButton(onClick = {
                                onBaseToUpdateIdChange(base.id)
                                updateKbFilePickerLauncher.launch("*/*")
                            }) {
                                Icon(Icons.Default.Refresh, contentDescription = "Обновить")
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

    // Диалог индивидуальных настроек
    if (showSettingsDialog && selectedBase != null) {
        IndividualSettingsDialog(
            base = selectedBase!!,
            ragEngine = ragEngine,
            onDismiss = {
                showSettingsDialog = false
                selectedBase = null
            },
            onSaved = {
                onRefreshTriggerChange(refreshTrigger + 1)
                showSettingsDialog = false
                selectedBase = null
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IndividualSettingsDialog(
    base: KnowledgeBase,
    ragEngine: RagEngine,
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val defaultChunkSize = ragEngine.getRagChunkSize()
    val defaultTopK = ragEngine.getRagTopK()

    var useCustom by remember { mutableStateOf(base.customChunkSize > 0 || base.customTopK > 0) }
    var customChunkSize by remember { mutableStateOf(if (base.customChunkSize > 0) base.customChunkSize.toFloat() else defaultChunkSize.toFloat()) }
    var customTopK by remember { mutableStateOf(if (base.customTopK > 0) base.customTopK.toFloat() else defaultTopK.toFloat()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("⚙️ Настройки: ${base.name}") },
        text = {
            Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Использовать общие настройки", modifier = Modifier.weight(1f))
                    Checkbox(
                        checked = !useCustom,
                        onCheckedChange = { useCustom = !it }
                    )
                }

                if (useCustom) {
                    Spacer(modifier = Modifier.height(16.dp))

                    Text("Размер чанка: ${customChunkSize.toInt()} символов")
                    Slider(
                        value = customChunkSize,
                        onValueChange = { customChunkSize = it },
                        valueRange = 200f..800f,
                        steps = 11
                    )

                    Text("Чанков в запросе: ${customTopK.toInt()}")
                    Slider(
                        value = customTopK,
                        onValueChange = { customTopK = it },
                        valueRange = 1f..8f,
                        steps = 6
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (useCustom) {
                        ragEngine.updateBaseSettings(
                            base.id,
                            customChunkSize.toInt(),
                            customTopK.toInt()
                        )
                    } else {
                        ragEngine.updateBaseSettings(base.id, -1, -1)
                    }
                    onSaved()
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
            ) {
                Text("Применить", color = MaterialTheme.colorScheme.onPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}
