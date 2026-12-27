package ru.valera.assistant

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class ChatMessage(val role: String, val text: String)

class MainActivity : ComponentActivity() {
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) tts?.language = Locale("ru", "RU")
        }
        val prefs = getSharedPreferences("valera", MODE_PRIVATE)
        setContent {
            MaterialTheme {
                ValeraScreen(
                    initialEndpoint = prefs.getString("endpoint", "https://api.openai.com/v1") ?: "",
                    initialModel = prefs.getString("model", "gpt-4o-mini") ?: "",
                    initialKey = prefs.getString("key", "") ?: "",
                    onSpeak = { text -> tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "valera_reply") },
                    onSave = { endpoint, model, key ->
                        prefs.edit().putString("endpoint", endpoint).putString("model", model).putString("key", key).apply()
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ValeraScreen(
    initialEndpoint: String,
    initialModel: String,
    initialKey: String,
    onSpeak: (String) -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var endpoint by remember { mutableStateOf(initialEndpoint) }
    var model by remember { mutableStateOf(initialModel) }
    var apiKey by remember { mutableStateOf(initialKey) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val messages = remember { mutableStateListOf(ChatMessage("assistant", "Я Валера. Напиши мне или нажми на микрофон. Для ответов по сети укажи API-ключ в настройках.")) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val context = LocalContext.current
    var voiceMode by remember { mutableStateOf(false) }
    var speechStatus by remember { mutableStateOf("Голосовой режим выключен") }
    lateinit var speechLoop: ContinuousSpeechLoop

    fun sendMessage() {
        val prompt = input.trim()
        if (prompt.isEmpty() || busy) return
        input = ""
        messages.add(ChatMessage("user", prompt))
        busy = true
        error = null
        scope.launch {
            try {
                val answer = withContext(Dispatchers.IO) {
                    val cleanBase = endpoint.trim().trimEnd('/')
                    val url = if (cleanBase.endsWith("/chat/completions")) cleanBase else "$cleanBase/chat/completions"
                    val history = JSONArray()
                    messages.takeLast(20).forEach { msg ->
                        history.put(JSONObject().put("role", msg.role).put("content", msg.text))
                    }
                    val body = JSONObject().put("model", model.trim()).put("messages", history).toString()
                        .toRequestBody("application/json; charset=utf-8".toMediaType())
                    val request = Request.Builder().url(url).post(body)
                        .header("Authorization", "Bearer ${apiKey.trim()}")
                        .header("Content-Type", "application/json")
                        .build()
                    OkHttpClient().newCall(request).execute().use { response ->
                        val raw = response.body?.string().orEmpty()
                        if (!response.isSuccessful) throw IllegalStateException("Ошибка API ${response.code}: ${raw.take(500)}")
                        JSONObject(raw).getJSONArray("choices").getJSONObject(0)
                            .getJSONObject("message").getString("content").trim()
                    }
                }
                messages.add(ChatMessage("assistant", answer))
                onSpeak(answer)
                if (voiceMode) {
                    scope.launch {
                        // Allow the spoken reply to finish before reopening the microphone.
                        delay((answer.length * 65L).coerceIn(1400L, 14000L))
                        if (voiceMode) speechLoop.listenAgain()
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "Не удалось получить ответ"
            } finally {
                busy = false
            }
        }
    }

    speechLoop = remember(context) {
        ContinuousSpeechLoop(
            context = context,
            onFinalText = { phrase ->
                scope.launch {
                    if (voiceMode && !busy) {
                        input = phrase
                        delay(120)
                        sendMessage()
                    }
                }
            },
            onStatus = { speechStatus = it },
            onFailure = { message ->
                speechStatus = message
                if (voiceMode && !busy) {
                    scope.launch {
                        delay(900)
                        if (voiceMode) speechLoop.listenAgain()
                    }
                }
            }
        )
    }
    val microphonePermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            voiceMode = true
            speechLoop.start()
        } else {
            error = "Нужен доступ к микрофону для голосового разговора"
        }
    }
    DisposableEffect(speechLoop) {
        onDispose { speechLoop.destroy() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Column { Text("Второй Валера"); Text("Твой отдельный Android-помощник", style = MaterialTheme.typography.labelSmall) } },
                actions = { TextButton(onClick = { showSettings = true }) { Text("Настройки") } }
            )
        },
        bottomBar = {
            Surface(shadowElevation = 6.dp) {
                if (voiceMode) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Button(
                            onClick = {
                                voiceMode = false
                                speechLoop.stop()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) {
                            Text("Завершить разговор")
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { microphonePermission.launch(Manifest.permission.RECORD_AUDIO) }) {
                            Text("🎙")
                        }
                        OutlinedTextField(
                            value = input, onValueChange = { input = it },
                            modifier = Modifier.weight(1f), placeholder = { Text("Напиши Валере…") },
                            maxLines = 4
                        )
                        Spacer(Modifier.width(6.dp))
                        Button(onClick = { sendMessage() }, enabled = !busy && input.isNotBlank()) { Text("➤") }
                    }
                }
            }
        }
    ) { padding ->
        if (voiceMode) {
            Box(
                Modifier.fillMaxSize().padding(padding).padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(22.dp)) {
                    Surface(
                        modifier = Modifier.size(190.dp),
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary,
                        shadowElevation = 24.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text("В", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.displayLarge)
                        }
                    }
                    Text(
                        when {
                            busy -> "Валера отвечает…"
                            speechStatus.contains("Слушаю") || speechStatus.contains("Говори") -> "Слушаю тебя"
                            else -> speechStatus
                        },
                        style = MaterialTheme.typography.headlineSmall
                    )
                    Text("Голосовой разговор", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp)) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(messages) { msg ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (msg.role == "user") Arrangement.End else Arrangement.Start) {
                        Surface(
                            color = if (msg.role == "user") MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            shape = MaterialTheme.shapes.large,
                            modifier = Modifier.widthIn(max = 320.dp)
                        ) { Text(msg.text, Modifier.padding(12.dp)) }
                    }
                }
                if (busy) item { Text("Валера думает…", style = MaterialTheme.typography.labelMedium) }
            }
            LaunchedEffect(messages.size, busy) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1) }
            if (voiceMode) Text(speechStatus, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(6.dp))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp)) }
        }
        }
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Подключение ИИ") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(endpoint, { endpoint = it }, label = { Text("Адрес API") }, singleLine = true)
                    OutlinedTextField(model, { model = it }, label = { Text("Модель") }, singleLine = true)
                    OutlinedTextField(apiKey, { apiKey = it }, label = { Text("API-ключ") }, singleLine = true)
                    Text("Ключ хранится только на этом телефоне. Не отправляй его никому.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = { onSave(endpoint, model, apiKey); showSettings = false }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showSettings = false }) { Text("Отмена") } }
        )
    }
}