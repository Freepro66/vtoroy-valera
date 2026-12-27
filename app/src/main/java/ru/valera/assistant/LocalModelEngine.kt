package ru.valera.assistant

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/**
 * Single-owner on-device LiteRT-LM runtime.
 * Engine and Conversation are only touched on one dedicated thread.
 */
class LocalModelEngine(context: Context) {
    private val appContext = context.applicationContext
    private val dispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ValeraLocalAI")
    }.asCoroutineDispatcher()

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    @Volatile private var loaded = false

    suspend fun load(modelFile: File) = withContext(dispatcher) {
        require(modelFile.isFile) { "Файл модели не найден" }
        releaseInternal()

        val candidate = Engine(
            EngineConfig(
                modelPath = modelFile.absolutePath,
                backend = Backend.CPU(),
                cacheDir = appContext.cacheDir.absolutePath
            )
        )
        candidate.initialize()
        engine = candidate
        conversation = candidate.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(
                    "Ты Валера 2.0, локальный русскоязычный ИИ-помощник. " +
                        "Отвечай естественно, точно, с чувством юмора и по делу. " +
                        "Не выдумывай факты и честно говори, если чего-то не знаешь."
                )
            )
        )
        loaded = true
    }

    fun stream(prompt: String, memoryContext: String = ""): Flow<String> = channelFlow {
        withContext(dispatcher) {
            val activeConversation = checkNotNull(conversation) {
                "Сначала скачай и загрузи локальную модель"
            }
            val fullPrompt = if (memoryContext.isBlank()) prompt else
                "Локальная память о пользователе (используй только если относится к вопросу):\n" +
                    memoryContext + "\n\nСообщение пользователя:\n" + prompt
            activeConversation.sendMessageAsync(fullPrompt).collect { message ->
                send(message.toString())
            }
        }
    }

    fun isLoaded(): Boolean = loaded

    suspend fun close() {
        withContext(dispatcher) { releaseInternal() }
        dispatcher.close()
    }

    private fun releaseInternal() {
        conversation?.close()
        conversation = null
        engine?.close()
        engine = null
        loaded = false
    }
}
