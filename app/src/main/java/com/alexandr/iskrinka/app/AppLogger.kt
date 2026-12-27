package com.alexandr.iskrinka.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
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
