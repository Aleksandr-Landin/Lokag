package com.alexandr.iskrinka.app

import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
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
}
