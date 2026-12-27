package ru.valera.assistant

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Keeps Android's speech recognition session cycling without opening the
 * Google voice-typing UI. The host pauses it while TTS is speaking and
 * calls listenAgain() when playback finishes.
 */
class ContinuousSpeechLoop(
    context: Context,
    private val onFinalText: (String) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onFailure: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var active = false

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { onStatus("Слушаю тебя…") }
        override fun onBeginningOfSpeech() { onStatus("Говори…") }
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() { onStatus("Обрабатываю фразу…") }
        override fun onError(error: Int) {
            if (active) onFailure("Распознавание прервалось (код $error). Повторяю прослушивание.")
        }
        override fun onResults(results: Bundle?) {
            val phrase = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
            if (!phrase.isNullOrBlank() && active) onFinalText(phrase)
        }
        override fun onPartialResults(partialResults: Bundle?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    fun start() {
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            onFailure("На телефоне нет службы распознавания речи.")
            return
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(appContext).also {
                it.setRecognitionListener(listener)
            }
        }
        active = true
        listenAgain()
    }

    fun listenAgain() {
        if (!active) return
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
        }
        try {
            recognizer?.cancel()
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            onFailure(e.message ?: "Не удалось включить микрофон.")
        }
    }

    fun stop() {
        active = false
        recognizer?.cancel()
        onStatus("Голосовой режим выключен")
    }

    fun destroy() {
        stop()
        recognizer?.destroy()
        recognizer = null
    }

    fun isActive(): Boolean = active
}
