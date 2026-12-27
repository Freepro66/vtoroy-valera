package ru.valera.assistant

import android.content.Context
import org.json.JSONArray
import java.io.File

/**
 * Explicit, private, on-device memory. Nothing is uploaded or trained into model weights.
 */
object LocalMemoryStore {
    private fun file(context: Context) = File(context.filesDir, "valera_memory.json")

    @Synchronized
    fun add(context: Context, fact: String): Int {
        val clean = fact.trim().take(500)
        require(clean.isNotBlank()) { "Пустую заметку сохранить нельзя" }
        val items = read(context)
        if ((0 until items.length()).none { items.optString(it).equals(clean, ignoreCase = true) }) {
            items.put(clean)
            write(context, items)
        }
        return items.length()
    }

    @Synchronized
    fun remove(context: Context, phrase: String): Int {
        val items = read(context)
        val kept = JSONArray()
        for (i in 0 until items.length()) {
            val item = items.optString(i)
            if (!item.contains(phrase, ignoreCase = true)) kept.put(item)
        }
        write(context, kept)
        return kept.length()
    }

    @Synchronized
    fun clear(context: Context) {
        file(context).delete()
    }

    @Synchronized
    fun all(context: Context): List<String> {
        val items = read(context)
        return (0 until items.length()).map { items.optString(it) }
    }

    fun contextForPrompt(context: Context): String =
        all(context).takeLast(40).joinToString("\n") { "• $it" }

    private fun read(context: Context): JSONArray = try {
        val source = file(context)
        if (source.isFile) JSONArray(source.readText()) else JSONArray()
    } catch (_: Exception) {
        JSONArray()
    }

    private fun write(context: Context, items: JSONArray) {
        val target = file(context)
        val temp = File(context.filesDir, "valera_memory.tmp")
        temp.writeText(items.toString())
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }
}
