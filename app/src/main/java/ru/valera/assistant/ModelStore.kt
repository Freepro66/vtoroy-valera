package ru.valera.assistant

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

object ModelStore {
    private const val MODEL_URL =
        "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm"
    private const val MODEL_SHA256 =
        "c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108"
    private const val MODEL_NAME = "qwen3-0.6b-litertlm.litertlm"
    private const val MIN_MODEL_BYTES = 500L * 1024L * 1024L

    fun modelFile(context: Context): File =
        File(File(context.filesDir, "models"), MODEL_NAME)

    suspend fun downloadStarterModel(
        context: Context,
        onProgress: suspend (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val target = modelFile(context)
        if (target.isFile && target.length() >= MIN_MODEL_BYTES && sha256(target) == MODEL_SHA256) {
            return@withContext target
        }

        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "$MODEL_NAME.download")
        temporary.delete()

        val request = Request.Builder().url(MODEL_URL).get().build()
        OkHttpClient().newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Не удалось скачать модель: HTTP ${response.code}")
            val body = response.body ?: error("Сервер не передал файл модели")
            val total = body.contentLength().takeIf { it > 0 } ?: 614L * 1024L * 1024L
            val digest = MessageDigest.getInstance("SHA-256")
            body.byteStream().use { input ->
                FileOutputStream(temporary).use { output ->
                    val buffer = ByteArray(1024 * 256)
                    var copied = 0L
                    var lastProgress = -1
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        copied += count
                        val progress = ((copied * 100) / total).toInt().coerceIn(0, 99)
                        if (progress != lastProgress) {
                            lastProgress = progress
                            withContext(Dispatchers.Main) { onProgress(progress) }
                        }
                    }
                    output.fd.sync()
                    if (copied < MIN_MODEL_BYTES) error("Файл модели скачался не полностью")
                }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (actualHash != MODEL_SHA256) {
                temporary.delete()
                error("Проверка SHA-256 не пройдена. Повреждённая модель удалена.")
            }
        }

        if (!temporary.renameTo(target)) {
            temporary.copyTo(target, overwrite = true)
            temporary.delete()
        }
        withContext(Dispatchers.Main) { onProgress(100) }
        target
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 256)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
