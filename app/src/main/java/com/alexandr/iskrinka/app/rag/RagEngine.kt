package com.alexandr.iskrinka.app.rag

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStreamReader
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

data class KnowledgeBase(
    val id: String,
    val name: String,
    val fileName: String,
    val isActive: Boolean,
    val chunkCount: Int
)

data class Chunk(
    val text: String,
    val sourceName: String
)

class RagEngine(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("rag_prefs", Context.MODE_PRIVATE)
    private val chunkCache = mutableMapOf<String, List<Chunk>>()
    private var pdfBoxInitialized = false

    private fun ensurePdfBoxReady() {
        if (!pdfBoxInitialized) {
            try {
                PDFBoxResourceLoader.init(context)
                pdfBoxInitialized = true
            } catch (e: Exception) {
                Log.e("RagEngine", "PDFBox init failed: ${e.message}")
            }
        }
    }

    // Ищем файл базы: новый формат "rag_<id>.<ext>" и старый "rag_<id>" (без расширения)
    private fun findBaseFile(id: String): File? =
        context.filesDir.listFiles()?.firstOrNull { it.name == "rag_$id" || it.name.startsWith("rag_$id.") }

    // Формат определяется сначала по расширению, а если его нет — по сигнатуре содержимого
    private fun detectFormat(file: File): String {
        val ext = file.extension.lowercase()
        if (ext in setOf("txt", "md", "pdf", "docx")) return ext
        return try {
            val header = ByteArray(4)
            file.inputStream().use { it.read(header) }
            when {
                header[0] == '%'.code.toByte() && header[1] == 'P'.code.toByte() &&
                    header[2] == 'D'.code.toByte() && header[3] == 'F'.code.toByte() -> "pdf"
                header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte() -> "docx"
                else -> "txt"
            }
        } catch (e: Exception) {
            "txt"
        }
    }

    // --- УПРАВЛЕНИЕ БАЗАМИ ---
    fun getBaseIds(): Set<String> = prefs.getStringSet("base_ids", emptySet()) ?: emptySet()

    fun getAllBases(): List<KnowledgeBase> {
        return getBaseIds().mapNotNull { id ->
            val data = prefs.getString("base_$id", null)
            if (data != null) {
                val parts = data.split("|")
                if (parts.size == 4) KnowledgeBase(id, parts[0], parts[1], parts[2].toBoolean(), parts[3].toInt()) else null
            } else null
        }
    }

    fun saveBase(base: KnowledgeBase) {
        val editor = prefs.edit()
        editor.putString("base_${base.id}", "${base.name}|${base.fileName}|${base.isActive}|${base.chunkCount}")
        val ids = getBaseIds().toMutableSet()
        ids.add(base.id)
        editor.putStringSet("base_ids", ids)
        editor.apply()
    }

    fun toggleBaseActive(id: String, isActive: Boolean) {
        val base = getAllBases().find { it.id == id } ?: return
        saveBase(base.copy(isActive = isActive))
    }

    fun deleteBase(id: String) {
        val editor = prefs.edit()
        editor.remove("base_$id")
        val ids = getBaseIds().toMutableSet()
        ids.remove(id)
        editor.putStringSet("base_ids", ids)
        editor.apply()
        chunkCache.remove(id)
        // Удаляем файл с любым расширением (старые безрасширенные тоже)
        context.filesDir.listFiles()
            ?.filter { it.name == "rag_$id" || it.name.startsWith("rag_$id.") }
            ?.forEach { it.delete() }
    }

    // --- ЧТЕНИЕ ---
    suspend fun readFileContent(file: File): String = withContext(Dispatchers.IO) {
        readFileSync(file)
    }

    private fun readFileSync(file: File): String {
        if (!file.exists() || file.length() == 0L) {
            Log.e("RagEngine", "File empty or missing: ${file.absolutePath}")
            return ""
        }
        return try {
            when (detectFormat(file)) {
                "txt", "md" -> readTextWithEncoding(file)
                "pdf" -> readPdf(file)
                "docx" -> readDocx(file)
                else -> ""
            }
        } catch (e: Exception) {
            Log.e("RagEngine", "Read error: ${e.message}")
            ""
        }
    }

    private fun readTextWithEncoding(file: File): String {
        val utf8Text = file.readText(Charsets.UTF_8)
        val hasMojibake = utf8Text.contains("Р") && utf8Text.contains("С") &&
            (utf8Text.contains("Рђ") || utf8Text.contains("СЃ") || utf8Text.contains("Рї"))
        if (hasMojibake) {
            return try {
                val win1251 = Charset.forName("Windows-1251")
                InputStreamReader(file.inputStream(), win1251).use { it.readText() }
            } catch (e: Exception) {
                Log.w("RagEngine", "Windows-1251 failed, falling back to UTF-8: ${e.message}")
                utf8Text
            }
        }
        return utf8Text
    }

    private fun readPdf(file: File): String {
        ensurePdfBoxReady()
        val document = PDDocument.load(file)
        val stripper = PDFTextStripper()
        val text = stripper.getText(document)
        document.close()
        return text
    }

    private fun readDocx(file: File): String {
        ZipInputStream(file.inputStream()).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val xmlContent = zip.reader().readText()
                    return xmlContent
                        .replace(Regex("<[^>]+>"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                }
                entry = zip.nextEntry
            }
        }
        return ""
    }

    suspend fun loadAndChunkBase(id: String, file: File): Int = withContext(Dispatchers.IO) {
        try {
            val text = readFileSync(file)
            Log.d("RagEngine", "Read ${text.length} chars from ${file.name}")
            if (text.isBlank()) {
                Log.e("RagEngine", "Empty text after read")
                return@withContext 0
            }
            val base = getAllBases().find { it.id == id }
            if (base == null) {
                Log.e("RagEngine", "Base not found: $id")
                return@withContext 0
            }
            val chunks = chunkText(text, base.name)
            Log.d("RagEngine", "Created ${chunks.size} chunks")
            chunkCache[id] = chunks
            saveBase(base.copy(chunkCount = chunks.size))
            chunks.size
        } catch (e: Exception) {
            Log.e("RagEngine", "Chunking error: ${e.message}")
            0
        }
    }

    // Регулярки восстановлены (\\s, \\d), заголовки корректно извлекаются через findAll
    fun chunkText(text: String, sourceName: String): List<Chunk> {
        val chunks = mutableListOf<Chunk>()
        val headerRegex = Regex("(?m)^(#{1,3}\\s.+|Глава\\s+\\d+.*)$")
        val sections: List<Pair<String, String>>

        if (headerRegex.containsMatchIn(text)) {
            val result = mutableListOf<Pair<String, String>>()
            var prevEnd = 0
            var prevHeader = "Общий раздел"
            for (m in headerRegex.findAll(text)) {
                val content = text.substring(prevEnd, m.range.first)
                if (content.isNotBlank()) result.add(prevHeader to content)
                prevHeader = m.value.trim().removePrefix("#").trim()
                prevEnd = m.range.last + 1
            }
            val tail = text.substring(prevEnd)
            if (tail.isNotBlank()) result.add(prevHeader to tail)
            sections = result
        } else {
            sections = listOf("Общий раздел" to text)
        }

        for ((header, content) in sections) {
            val paragraphs = content.split("\n\n", "\n").filter { it.isNotBlank() }
            for (para in paragraphs) {
                val cleanPara = para.replace(Regex("\\s+"), " ").trim()
                if (cleanPara.length < 50) continue
                val words = cleanPara.split(Regex("\\s+"))
                if (words.size > 500) {
                    val sentences = cleanPara.split(Regex("(?<=[.!?])\\s+"))
                    var currentChunk = StringBuilder()
                    var currentWords = 0
                    for (sentence in sentences) {
                        val sWords = sentence.split(Regex("\\s+")).size
                        if (currentWords + sWords > 500 && currentWords > 0) {
                            chunks.add(Chunk(currentChunk.toString().trim(), "$sourceName: $header"))
                            currentChunk = StringBuilder()
                            currentWords = 0
                        }
                        currentChunk.append(sentence).append(" ")
                        currentWords += sWords
                    }
                    if (currentChunk.isNotEmpty()) chunks.add(Chunk(currentChunk.toString().trim(), "$sourceName: $header"))
                } else {
                    chunks.add(Chunk(cleanPara, "$sourceName: $header"))
                }
            }
        }
        return chunks
    }

    // --- ПОИСК ---
    // Если кэш пуст (приложение перезапустили) — подтягиваем чанки с диска
    fun search(query: String, activeBases: List<KnowledgeBase>): List<Chunk> {
        if (activeBases.isEmpty() || query.isBlank()) return emptyList()
        val keywords = extractKeywords(query)
        if (keywords.isEmpty()) return emptyList()

        val scoredChunks = mutableListOf<Pair<Chunk, Int>>()
        for (base in activeBases) {
            val chunks = chunkCache[base.id]
                ?: loadChunksFromDisk(base)?.also { chunkCache[base.id] = it }
                ?: continue
            for (chunk in chunks) {
                var score = 0
                val lowerText = chunk.text.lowercase()
                for (keyword in keywords) {
                    val regex = Regex("\\b${Regex.escape(keyword)}\\b", RegexOption.IGNORE_CASE)
                    score += regex.findAll(lowerText).count()
                }
                if (score > 0) scoredChunks.add(Pair(chunk, score))
            }
        }
        return scoredChunks.sortedByDescending { it.second }.take(3).map { it.first }
    }

    private fun loadChunksFromDisk(base: KnowledgeBase): List<Chunk>? {
        val file = findBaseFile(base.id) ?: return null
        val text = readFileSync(file)
        if (text.isBlank()) return null
        return chunkText(text, base.name)
    }

    private fun extractKeywords(query: String): List<String> {
        val stopWords = setOf("и", "в", "во", "не", "что", "он", "на", "я", "с", "со", "как", "а", "то", "все", "она", "так", "его", "но", "да", "ты", "к", "у", "же", "вы", "за", "бы", "по", "только", "ее", "мне", "было", "вот", "от", "меня", "еще", "нет", "о", "из", "ему", "теперь", "когда", "даже", "ну", "вдруг", "ли", "если", "уже", "или", "ни", "быть", "был", "него", "до", "вас", "нибудь", "опять", "уж", "вам", "ведь", "там", "потом", "себя", "ничего", "ей", "может", "они", "тут", "где", "есть", "надо", "ней", "для", "мы", "тебя", "их", "чем", "была", "сам", "чтоб", "без", "будто", "чего", "раз", "тоже", "себе", "под", "будет", "ж", "тогда", "кто", "этот", "того", "потому", "этого", "какой", "совсем", "ним", "здесь", "этом", "один", "почти", "мой", "тем", "чтобы", "нее", "сейчас", "были", "куда", "зачем", "всех", "никогда", "можно", "при", "наконец", "два", "об", "другой", "хоть", "после", "над", "больше", "тот", "через", "эти", "нас", "про", "всего", "них", "какая", "много", "разве", "три", "эту", "моя", "впрочем", "хорошо", "свою", "этой", "перед", "иногда", "лучше", "чуть", "том", "нельзя", "такой", "им", "более", "всегда", "конечно", "всю", "между", "расскажи", "про")
        return query.lowercase()
            .replace(Regex("[^а-яa-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && !stopWords.contains(it) }
            .distinct()
    }
}
