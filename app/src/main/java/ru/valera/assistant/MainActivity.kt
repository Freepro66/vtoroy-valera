package ru.valera.assistant

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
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
import kotlinx.coroutines.flow.collect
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
    private var speechFinished: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts ?: return@TextToSpeech
                engine.language = Locale("ru", "RU")
                val russianVoices = engine.voices.orEmpty()
                    .filter { it.locale.language == "ru" }
                    .sortedByDescending { it.quality }
                val preferredVoice = russianVoices.firstOrNull { !it.isNetworkConnectionRequired }
                    ?: russianVoices.firstOrNull()
                if (preferredVoice != null) engine.voice = preferredVoice
                engine.setSpeechRate(0.96f)
                engine.setPitch(0.92f)
            }
        }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                if (utteranceId == "valera_reply") runOnUiThread {
                    speechFinished?.invoke()
                    speechFinished = null
                }
            }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == "valera_reply") runOnUiThread {
                    speechFinished?.invoke()
                    speechFinished = null
                }
            }
        })
        val prefs = getSharedPreferences("valera", MODE_PRIVATE)
        setContent {
            MaterialTheme {
                ValeraScreen(
                    initialEndpoint = prefs.getString("endpoint", "https://api.openai.com/v1") ?: "",
                    initialModel = prefs.getString("model", "gpt-4o-mini") ?: "",
                    initialKey = prefs.getString("key", "") ?: "",
                    onSpeak = { text, finished ->
                        speechFinished = finished
                        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "valera_reply")
                    },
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
    onSpeak: (String, () -> Unit) -> Unit,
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
    val personalityPrefs = remember(context) { context.getSharedPreferences("valera_personality", 0) }
    var friendliness by remember { mutableFloatStateOf(personalityPrefs.getFloat("friendliness", 0.35f)) }
    var enthusiasm by remember { mutableFloatStateOf(personalityPrefs.getFloat("enthusiasm", 0.75f)) }
    var useHeadings by remember { mutableStateOf(personalityPrefs.getBoolean("headings", false)) }
    var useEmoji by remember { mutableStateOf(personalityPrefs.getBoolean("emoji", false)) }
    var style by remember { mutableStateOf(personalityPrefs.getString("style", "Циничный") ?: "Циничный") }
    var voiceMode by remember { mutableStateOf(false) }
    var speechStatus by remember { mutableStateOf("Голосовой режим выключен") }
    val localEngine = remember(context) { LocalModelEngine(context) }
    var localModelReady by remember { mutableStateOf(false) }
    var downloadingModel by remember { mutableStateOf(false) }
    var modelProgress by remember { mutableStateOf(0) }
    var modelStatus by remember { mutableStateOf("Локальная модель не установлена") }
    lateinit var speechLoop: ContinuousSpeechLoop

    LaunchedEffect(localEngine) {
        val installed = ModelStore.modelFile(context)
        if (installed.isFile) {
            modelStatus = "Загружаю локальную модель…"
            try {
                localEngine.load(installed)
                localModelReady = true
                modelStatus = "Локальная модель готова. Работаю без интернета · ${localEngine.activeBackend}."
            } catch (e: Exception) {
                modelStatus = "Модель не загрузилась: ${e.message ?: "ошибка"}"
            }
        }
    }

    fun personalityInstruction(): String {
        val warmth = when {
            friendliness < 0.25f -> "сдержанно и по делу, без лишней теплоты"
            friendliness < 0.65f -> "дружелюбно, естественно, без заискивания"
            else -> "очень дружелюбно, тепло и поддерживающе"
        }
        val energy = when {
            enthusiasm < 0.25f -> "спокойная, ровная подача"
            enthusiasm < 0.65f -> "умеренно энергичная подача"
            else -> "живая, энергичная подача с выразительными реакциями"
        }
        return "Стиль общения: " + style + ". Тон: " + warmth + ". Энергия: " + energy + ". " +
            (if (useHeadings) "Используй заголовки и списки, когда это помогает. " else "Не злоупотребляй заголовками и списками. Пиши естественными абзацами. ") +
            (if (useEmoji) "Уместно используй эмодзи. " else "Не используй эмодзи. ") +
            "Отвечай на русском, кратко и по существу, не повторяй выводы."
    }

    fun sendMessage() {
        val prompt = input.trim()
        if (prompt.isEmpty() || busy) return
        input = ""
        messages.add(ChatMessage("user", prompt))
        val lowerPrompt = prompt.lowercase(Locale.ROOT)
        when {
            lowerPrompt.startsWith("запомни") -> {
                val fact = prompt.substringAfter("запомни").trim().trimStart(',', ':', '-', ' ')
                    .removePrefix("что ").trim()
                if (fact.isNotBlank()) {
                    val count = LocalMemoryStore.add(context, fact)
                    messages.add(ChatMessage("assistant", "Сохранил в локальную память на телефоне. Записей: $count."))
                } else {
                    messages.add(ChatMessage("assistant", "Скажи, что именно запомнить. Например: «Запомни, что я люблю короткие ответы»."))
                }
                return
            }
            lowerPrompt == "забудь всё" || lowerPrompt == "забудь все" -> {
                LocalMemoryStore.clear(context)
                messages.add(ChatMessage("assistant", "Локальная память очищена."))
                return
            }
            lowerPrompt.startsWith("забудь ") -> {
                val phrase = prompt.substringAfter("забудь").trim().trimStart(':', '-', ' ')
                val count = if (phrase.isBlank()) LocalMemoryStore.all(context).size
                    else LocalMemoryStore.remove(context, phrase)
                if (phrase.isBlank()) LocalMemoryStore.clear(context)
                messages.add(ChatMessage("assistant", "Готово. Осталось записей в локальной памяти: ${if (phrase.isBlank()) 0 else count}."))
                return
            }
            lowerPrompt.contains("что ты помнишь") || lowerPrompt.contains("покажи память") -> {
                val facts = LocalMemoryStore.all(context)
                messages.add(ChatMessage("assistant", if (facts.isEmpty()) "Пока локальная память пустая." else
                    "Вот что храню только на этом телефоне:\n" + facts.mapIndexed { i, item -> "${i + 1}. $item" }.joinToString("\n")))
                return
            }
        }
        busy = true
        error = null
        scope.launch {
            try {
                val memoryContext = LocalMemoryStore.contextForPrompt(context)
                val answer = if (localEngine.isLoaded()) {
                    val generated = StringBuilder()
                    localEngine.stream(prompt + "\n\n" + personalityInstruction(), memoryContext).collect { piece -> generated.append(piece) }
                    generated.toString().trim()
                } else if (apiKey.isNotBlank()) {
                    withContext(Dispatchers.IO) {
                        val cleanBase = endpoint.trim().trimEnd('/')
                        val url = if (cleanBase.endsWith("/chat/completions")) cleanBase else "$cleanBase/chat/completions"
                        val history = JSONArray()
                        if (memoryContext.isNotBlank()) {
                            history.put(JSONObject().put("role", "system").put(
                                "content", "Ты Валера, голосовой помощник. " + personalityInstruction() + "\nЛокальная память о пользователе. Используй только по теме:\n" + memoryContext
                            ))
                        }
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
                } else {
                    throw IllegalStateException("Сначала скачай бесплатную локальную модель в настройках. После этого Валера будет работать без интернета и API-ключа.")
                }
                messages.add(ChatMessage("assistant", answer))
                onSpeak(answer) {
                    if (voiceMode) speechLoop.listenAgain()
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

    DisposableEffect(localEngine) { onDispose { scope.launch { localEngine.close() } } }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Подключение ИИ") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Divider()
                    Text("БЕСПЛАТНЫЙ ЛОКАЛЬНЫЙ ИИ", style = MaterialTheme.typography.titleSmall)
                    Text(modelStatus, style = MaterialTheme.typography.bodySmall)
                    if (downloadingModel) {
                        LinearProgressIndicator(progress = modelProgress / 100f, modifier = Modifier.fillMaxWidth())
                        Text("$modelProgress%")
                    }
                    Button(
                        onClick = {
                            scope.launch {
                                downloadingModel = true
                                modelProgress = 0
                                modelStatus = "Подготовка загрузки модели…"
                                try {
                                    val file = ModelStore.downloadStarterModel(context) { percent ->
                                        modelProgress = percent
                                        modelStatus = "Скачиваю модель: $percent%"
                                    }
                                    modelStatus = "Проверка и запуск модели…"
                                    localEngine.load(file)
                                    localModelReady = true
                                    modelStatus = "Локальная модель готова. Интернет и API-ключ не нужны · ${localEngine.activeBackend}."
                                } catch (e: Exception) {
                                    modelStatus = "Ошибка: ${e.message ?: "не удалось установить модель"}"
                                } finally {
                                    downloadingModel = false
                                }
                            }
                        },
                        enabled = !downloadingModel && !busy
                    ) {
                        Text(if (localModelReady) "Переустановить локальную модель" else "Скачать бесплатную модель · 614 МБ")
                    }
                    Text(
                        "Qwen3 0.6B, официальная LiteRT-LM сборка, около 614 МБ, Apache 2.0. Для загрузки нужен интернет и около 1 ГБ свободного места. После установки ответы генерируются на телефоне. Скажи «Запомни, что…», чтобы добавить факт в локальную память, «Что ты помнишь?» для просмотра или «Забудь всё» для очистки.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Divider()
                    Text("ХАРАКТЕР И ГОЛОС", style = MaterialTheme.typography.titleSmall)
                    Text("Голосовой профиль: Spruce-подобный · русский мужской тембр (зависит от голосов телефона)", style = MaterialTheme.typography.bodySmall)
                    Text("Стиль общения")
                    var styleMenu by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { styleMenu = true }) { Text(style) }
                        DropdownMenu(expanded = styleMenu, onDismissRequest = { styleMenu = false }) {
                            listOf("Циничный", "Дружеский", "Спокойный", "Деловой").forEach { option ->
                                DropdownMenuItem(text = { Text(option) }, onClick = { style = option; styleMenu = false })
                            }
                        }
                    }
                    Text("Дружелюбие · " + (friendliness * 100).toInt() + "%")
                    Slider(value = friendliness, onValueChange = { friendliness = it })
                    Text("Энтузиазм · " + (enthusiasm * 100).toInt() + "%")
                    Slider(value = enthusiasm, onValueChange = { enthusiasm = it })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Заголовки и списки", modifier = Modifier.weight(1f))
                        Switch(checked = useHeadings, onCheckedChange = { useHeadings = it })
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Эмодзи", modifier = Modifier.weight(1f))
                        Switch(checked = useEmoji, onCheckedChange = { useEmoji = it })
                    }
                    Divider()
                    Text("Облачный API (необязательно)", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(endpoint, { endpoint = it }, label = { Text("Адрес API") }, singleLine = true)
                    OutlinedTextField(model, { model = it }, label = { Text("Модель API") }, singleLine = true)
                    OutlinedTextField(apiKey, { apiKey = it }, label = { Text("API-ключ") }, singleLine = true)
                    Text("Если локальная модель установлена, она используется первой. API нужен только как дополнительный вариант.", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onSave(endpoint, model, apiKey)
                    personalityPrefs.edit()
                        .putFloat("friendliness", friendliness)
                        .putFloat("enthusiasm", enthusiasm)
                        .putBoolean("headings", useHeadings)
                        .putBoolean("emoji", useEmoji)
                        .putString("style", style)
                        .apply()
                    showSettings = false
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { showSettings = false }) { Text("Отмена") } }
        )
    }
}