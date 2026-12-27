package ru.valera.assistant

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Fully on-device language model runtime. Model weights stay in app storage;
 * no API key or remote inference endpoint is involved.
 */
class LocalModelEngine(context: Context) {
    private val appContext = context.applicationContext
    private var engine: Engine? = null
    private var conversation: Conversation? = null

    suspend fun load(modelFile: File) = withContext(Dispatchers.IO) {
        require(modelFile.isFile) { "Файл модели не найден" }
        closeInternal()
        val newEngine = Engine(
            EngineConfig(
                modelPath = modelFile.absolutePath,
                backend = Backend.CPU(),
                cacheDir = appContext.cacheDir.absolutePath
            )
        )
        try {
            newEngine.initialize()
            engine = newEngine
            conversation = newEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(
                        "Ты Валера, локальный русскоязычный помощник. Отвечай естественно, ясно и по делу."
                    )
                )
            )
        } catch (error: Throwable) {
            newEngine.close()
            throw error
        }
    }

    fun stream(prompt: String): Flow<String> = flow {
        val activeConversation = checkNotNull(conversation) {
            "Сначала выбери и загрузи локальную модель"
        }
        activeConversation.sendMessageStream(prompt).collect { message ->
            if (message.text.isNotEmpty()) emit(message.text)
        }
    }

    fun isLoaded(): Boolean = conversation != null

    suspend fun close() = withContext(Dispatchers.IO) {
        closeInternal()
    }

    private fun closeInternal() {
        conversation?.close()
        conversation = null
        engine?.close()
        engine = null
    }
}
