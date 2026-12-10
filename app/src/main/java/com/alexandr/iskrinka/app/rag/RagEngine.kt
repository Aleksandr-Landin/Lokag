package com.alexandr.iskrinka.app.rag

import android.content.Context
import android.content.SharedPreferences
import com.tom-roush.pdfbox.pdmodel.PDDocument
import com.tom-roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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

    // =================================================================
    // 1. УПРАВЛЕНИЕ БАЗАМИ ЗНАНИЙ
    // =================================================================
    fun getBaseIds(): Set<String> {
        return prefs.getStringSet("base_ids", emptySet()) ?: emptySet()
    }

    fun getAllBases(): List<KnowledgeBase> {
        return getBaseIds().mapNotNull { id ->
            val data = prefs.getString("base_$id", null)
            if (data != null) {
                val parts = data.split("|")
                if (parts.size == 4) {
                    KnowledgeBase(id, parts[0], parts[1], parts[2].toBoolean(), parts[3].toInt())
                } else null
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
        val bases = getAllBases().associateBy { it.id }.toMutableMap()
        val base = bases[id] ?: return
        val updated = base.copy(isActive = isActive)
        bases[id] = updated
        
        val editor = prefs.edit()
        editor.putString("base_$id", "${updated.name}|${updated.fileName}|${updated.isActive}|${updated.chunkCount}")
        editor.apply()
    }

    fun deleteBase(id: String) {
        val editor = prefs.edit()
        editor.remove("base_$id")
        val ids = getBaseIds().toMutableSet()
        ids.remove(id)
        editor.putStringSet("base_ids", ids)
        editor.apply()
        
        // Удаляем физический файл из внутренней памяти
        val file = File(context.filesDir, "rag_$id")
        if (file.exists()) file.delete()
    }

    // =================================================================
    // 2. ЧТЕНИЕ И ЧАНКИНГ (УМНОЕ РАЗБИЕНИЕ)
    // =================================================================
    suspend fun readFileContent(file: File): String = withContext(Dispatchers.IO) {
        when (file.extension.lowercase()) {
            "txt", "md" -> file.readText()
            "pdf" -> readPdf(file)
            "docx" -> readDocx(file)
            else -> throw IllegalArgumentException("Неподдерживаемый формат: ${file.extension}")
        }
    }

    private fun readPdf(file: File): String {
        val document = PDDocument.load(file)
        val stripper = PDFTextStripper()
        val text = stripper.getText(document)
        document.close()
        return text
    }

    private fun readDocx(file: File): String {
        val zipInputStream = ZipInputStream(file.inputStream())
        val stringBuilder = StringBuilder()
        var entry = zipInputStream.nextEntry
        
        while (entry != null) {
            if (entry.name == "word/document.xml") {
                val xmlContent = zipInputStream.reader().readText()
                // Базовое извлечение: убираем все XML-теги <...>
                val textOnly = xmlContent.replace(Regex("<[^>]+>"), " ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                stringBuilder.append(textOnly).append("\n")
                break // Нам нужен только основной документ
            }
            entry = zipInputStream.nextEntry
        }
        zipInputStream.close()
        return stringBuilder.toString()
    }

    fun chunkText(text: String, sourceName: String): List<Chunk> {
        val chunks = mutableListOf<Chunk>()
        // Уровень 1: Разбивка по заголовкам (#, ##, ###, Глава X)
        val headerRegex = Regex("(?m)^(#{1,3}\\s.+|Глава\\s+\\d+.*)$")
        val parts = text.split(headerRegex)
        
        var currentHeader = "Общий раздел"
        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.isBlank()) continue
            
            if (headerRegex.matches(trimmed)) {
                currentHeader = trimmed
                continue
            }
            
            // Уровень 2: Разбивка по абзацам
            val paragraphs = trimmed.split("\n\n").filter { it.isNotBlank() }
            for (para in paragraphs) {
                val cleanPara = para.replace(Regex("\\s+"), " ").trim()
                val words = cleanPara.split(Regex("\\s+"))
                
                // Уровень 3: Если абзац > 500 слов, режем по предложениям
                if (words.size > 500) {
                    val sentences = cleanPara.split(Regex("(?<=[.!?])\\s+"))
                    var currentChunk = StringBuilder()
                    var currentWords = 0
                    for (sentence in sentences) {
                        val sWords = sentence.split(Regex("\\s+")).size
                        if (currentWords + sWords > 500 && currentWords > 0) {
                            chunks.add(Chunk(currentChunk.toString().trim(), "$sourceName: $currentHeader"))
                            currentChunk = StringBuilder()
                            currentWords = 0
                        }
                        currentChunk.append(sentence).append(" ")
                        currentWords += sWords
                    }
                    if (currentChunk.isNotEmpty()) {
                        chunks.add(Chunk(currentChunk.toString().trim(), "$sourceName: $currentHeader"))
                    }
                } else {
                    if (cleanPara.isNotEmpty()) {
                        chunks.add(Chunk(cleanPara, "$sourceName: $currentHeader"))
                    }
                }
            }
        }
        return chunks
    }

    // =================================================================
    // 3. ПОИСК ПО КЛЮЧЕВЫМ СЛОВАМ (BM25-подобный)
    // =================================================================
    fun search(query: String, activeBases: List<KnowledgeBase>, allChunks: Map<String, List<Chunk>>): List<Chunk> {
        if (activeBases.isEmpty() || query.isBlank()) return emptyList()
        
        val keywords = extractKeywords(query)
        if (keywords.isEmpty()) return emptyList()

        val scoredChunks = mutableListOf<Pair<Chunk, Int>>()
        
        for (base in activeBases) {
            val chunks = allChunks[base.id] ?: continue
            for (chunk in chunks) {
                var score = 0
                val lowerText = chunk.text.lowercase()
                for (keyword in keywords) {
                    val regex = Regex("\\b${Regex.escape(keyword)}\\b", RegexOption.IGNORE_CASE)
                    score += regex.findAll(lowerText).count()
                }
                if (score > 0) {
                    scoredChunks.add(Pair(chunk, score))
                }
            }
        }
        
        // Возвращаем топ-3 наиболее релевантных чанка
        return scoredChunks
            .sortedByDescending { it.second }
            .take(3)
            .map { it.first }
    }

    private fun extractKeywords(query: String): List<String> {
        // Базовый список стоп-слов (предлоги, союзы, местоимения)
        val stopWords = setOf(
            "и", "в", "во", "не", "что", "он", "на", "я", "с", "со", "как", "а", "то", "все", "она", "так", "его", 
            "но", "да", "ты", "к", "у", "же", "вы", "за", "бы", "по", "только", "ее", "мне", "было", "вот", "от", 
            "меня", "еще", "нет", "о", "из", "ему", "теперь", "когда", "даже", "ну", "вдруг", "ли", "если", "уже", 
            "или", "ни", "быть", "был", "него", "до", "вас", "нибудь", "опять", "уж", "вам", "ведь", "там", "потом", 
            "себя", "ничего", "ей", "может", "они", "тут", "где", "есть", "надо", "ней", "для", "мы", "тебя", "их", 
            "чем", "была", "сам", "чтоб", "без", "будто", "чего", "раз", "тоже", "себе", "под", "будет", "ж", "тогда", 
            "кто", "этот", "того", "потому", "этого", "какой", "совсем", "ним", "здесь", "этом", "один", "почти", "мой", 
            "тем", "чтобы", "нее", "сейчас", "были", "куда", "зачем", "всех", "никогда", "можно", "при", "наконец", "два", 
            "об", "другой", "хоть", "после", "над", "больше", "тот", "через", "эти", "нас", "про", "всего", "них", "какая", 
            "много", "разве", "три", "эту", "моя", "впрочем", "хорошо", "свою", "этой", "перед", "иногда", "лучше", "чуть", 
            "том", "нельзя", "такой", "им", "более", "всегда", "конечно", "всю", "между"
        )
        
        return query.lowercase()
            .replace(Regex("[^а-яa-z0-9\\s]"), " ") // Оставляем только буквы и цифры
            .split(Regex("\\s+"))
            .filter { it.length >= 3 && !stopWords.contains(it) }
            .distinct()
    }
}
