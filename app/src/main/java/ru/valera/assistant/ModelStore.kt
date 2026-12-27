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
        "https://huggingface.co/cuesetac/gemma-3-1b-it-litertlm/resolve/main/Gemma3-1B-IT_multi-prefill-seq_q4_ekv4096.litertlm"
    private const val MODEL_SHA256 =
        "1325ae366d31950f137c9c357b9fa89448b176d76998180c08ceaca78bba98be"
    private const val MODEL_NAME = "valera-gemma-3-1b-int4.litertlm"

    fun modelFile(context: Context): File =
        File(File(context.filesDir, "models"), MODEL_NAME)

    suspend fun downloadStarterModel(
        context: Context,
        onProgress: suspend (Int) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val target = modelFile(context)
        if (target.isFile && sha256(target) == MODEL_SHA256) return@withContext target

        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "$MODEL_NAME.download")
        temporary.delete()

        val request = Request.Builder().url(MODEL_URL).get().build()
        OkHttpClient().newCall(request).execute().use { response ->
            if (!response.isSuccessful) error("Не удалось скачать модель: HTTP ${response.code}")
            val body = response.body ?: error("Сервер не передал файл модели")
            val total = body.contentLength()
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
                        if (total > 0) {
                            val progress = ((copied * 100) / total).toInt()
                            if (progress != lastProgress) {
                                lastProgress = progress
                                withContext(Dispatchers.Main) { onProgress(progress) }
                            }
                        }
                    }
                    output.fd.sync()
                }
            }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            if (actualHash != MODEL_SHA256) {
                temporary.delete()
                error("Проверка целостности модели не пройдена. Повтори загрузку.")
            }
        }

        if (!temporary.renameTo(target)) {
            temporary.copyTo(target, overwrite = true)
            temporary.delete()
        }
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
