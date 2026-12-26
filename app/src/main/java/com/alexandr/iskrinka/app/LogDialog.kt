package com.alexandr.iskrinka.app

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import java.io.File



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
