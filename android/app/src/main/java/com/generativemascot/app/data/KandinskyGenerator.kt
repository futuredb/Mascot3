package com.generativemascot.app.data

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.util.AtomicFile
import com.generativemascot.app.BuildConfig
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal class KandinskyDownloadExpired : IOException("Срок скачивания результата Kandinsky истёк. Повторный платный запрос не отправлялся.")

internal class KandinskyTaskPending(cause: IOException? = null) : IOException("Задача Kandinsky ещё обрабатывается", cause)

internal class KandinskyGenerator(context: Context, private val client: OkHttpClient) {
    private val tokenFile = File(context.noBackupFilesDir, "kandinsky-token")

    suspend fun submitImage(prompt: String, reference: File?): String {
        val clothingDirection = """
            If the character wears clothing, make each garment read as a separate piece with its own cut and thickness.
            Show how it is made: distinct hems, seams at panel joins, and small folds where the fabric bends or pulls.
            Match the surface to the material: visible yarn in knitwear, a fine diagonal weave in denim, soft creases in cotton.
            Choose the details that fit this outfit. Keep them legible at full-body scale under soft light.
            Preserve the specified outfit and any reference design, including plain fabrics and areas of bare skin, fur or scales.
        """.trimIndent()
        val params = JSONObject()
            .put("query", "$prompt\n\n$clothingDirection")
            .put("aspect_ratio", "2:3")
            .put("quality", "1.5k")
            .put("alpha_channel", true)
            .put("beautificator", "enabled")
            .put("seed", JSONObject.NULL)
        if (reference != null) {
            require(reference.isFile && reference.length() in 1..(12L * 1024 * 1024)) {
                "Референс недоступен. Выберите изображение ещё раз."
            }
            params.put("image", encode(reference))
        }
        return submit(if (reference == null) "t2i" else "i2i", params)
    }

    suspend fun submitVideo(reference: File, prompt: String, duration: Int): String {
        val frame = encode(reference)
        val task = submit("video", JSONObject()
            .put("query", prompt)
            .put("duration", duration)
            .put("quality", "hd")
            .put("aspect_ratio", "1:1")
            .put("rag", false)
            .put("first_frame", frame)
            .put("last_frame", frame))
        return JOB_PREFIX + duration + ":" + task.removePrefix(JOB_PREFIX)
    }

    suspend fun await(task: String, type: String, savedDownload: AtomicFile? = null): ByteArray {
        val id = task.removePrefix(JOB_PREFIX).substringAfter(':')
        require(TASK_ID.matches(id)) { "Некорректный номер задачи Kandinsky" }
        val video = type == "video/mp4"
        val interval = if (video) 5_000L else 2_000L
        val deadline = SystemClock.elapsedRealtime() + 90_000L
        while (SystemClock.elapsedRealtime() < deadline) {
            val status = JSONObject(request(id, "application/json").decodeToString())
            when (status.optString("status")) {
                "done" -> return request("$id/result", type, savedDownload = savedDownload)
                "failed" -> {
                    val error = status.optString("error")
                    if (error.contains("not picked up", ignoreCase = true)) throw KandinskyDownloadExpired()
                    throw IOException(error.ifBlank { "Kandinsky не завершил генерацию" })
                }
                "new", "queued", "processing" -> delay(interval)
                else -> throw IOException("Неизвестный статус задачи Kandinsky")
            }
        }
        throw KandinskyTaskPending()
    }

    private suspend fun submit(mode: String, params: JSONObject): String {
        val response = JSONObject(request("kandinsky-6.5-$mode", "application/json", params).decodeToString())
        val id = response.optString("task_id")
        if (!TASK_ID.matches(id)) throw IOException("Kandinsky не вернул номер задачи")
        return JOB_PREFIX + id
    }

    private suspend fun request(
        path: String,
        type: String,
        params: JSONObject? = null,
        savedDownload: AtomicFile? = null,
    ): ByteArray =
        withContext(Dispatchers.IO) {
            val token = BuildConfig.KANDINSKY_API_TOKEN.trim().ifBlank {
                tokenFile.takeIf(File::isFile)?.readText()?.trim().orEmpty()
            }
            if (token.isBlank()) throw IOException("На устройстве не настроен токен Kandinsky")
            val request = Request.Builder()
                .url("https://kandinskyapi.sberdevices.ru/v1/tasks/$path")
                .header("Authorization", "Bearer $token")
            if (params != null) {
                val body = JSONObject().put("censor", true).put("params", params)
                request.post(body.toString().toRequestBody("application/json".toMediaType()))
            }
            val readExistingTask = params == null
            val response = try {
                client.newCall(request.build()).execute()
            } catch (error: IOException) {
                if (readExistingTask) throw KandinskyTaskPending(error)
                val message = when (error) {
                    is UnknownHostException -> "Не удалось найти сервер Kandinsky. Проверьте подключение к интернету и DNS."
                    is ConnectException -> "Не удалось подключиться к серверу Kandinsky. Попробуйте другую сеть."
                    is SSLHandshakeException -> "Не удалось установить защищённое соединение с Kandinsky."
                    else -> "Связь с Kandinsky оборвалась при отправке. Сервис мог принять запрос. Проверьте сеть перед повторной попыткой."
                }
                throw IOException(message, error)
            }
            response.use {
                val body = response.body ?: throw IOException("Пустой ответ Kandinsky")
                if (!response.isSuccessful) {
                    if (readExistingTask && (response.code == 408 || response.code == 429 || response.code in 500..599)) {
                        throw KandinskyTaskPending()
                    }
                    val message = when (response.code) {
                        401 -> "Kandinsky отклонил токен"
                        403 -> "У токена Kandinsky нет доступа к этому режиму или задаче"
                        404 -> "Задача Kandinsky или её результат недоступны"
                        422 -> "Kandinsky отклонил параметры генерации"
                        429 -> "Kandinsky ограничил частоту запросов"
                        else -> "Kandinsky HTTP ${response.code}"
                    }
                    throw IOException(message)
                }
                val contentType = body.contentType()
                if (contentType == null || "${contentType.type}/${contentType.subtype}" != type) {
                    throw IOException("Kandinsky вернул неожиданный формат файла")
                }
                val bytes = try {
                    body.bytes()
                } catch (error: IOException) {
                    if (readExistingTask) throw KandinskyTaskPending(error)
                    throw IOException("Связь с Kandinsky оборвалась до получения номера задачи. Сервис мог принять запрос.", error)
                }
                if (bytes.isEmpty()) throw IOException("Пустой результат Kandinsky")
                savedDownload?.let { file ->
                    val output = file.startWrite()
                    try {
                        output.write(bytes)
                        file.finishWrite(output)
                    } catch (error: Exception) {
                        file.failWrite(output)
                        throw error
                    }
                }
                bytes
            }
        }

    private suspend fun encode(file: File): String = withContext(Dispatchers.IO) {
        Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
    }

    companion object {
        const val JOB_PREFIX = "kandinsky:"
        fun videoDuration(action: String, existingJob: String?): Int {
            // Jobs saved before duration was included in the ID were all 10 s.
            if (existingJob != null) {
                return if (existingJob.removePrefix(JOB_PREFIX).startsWith("5:")) 5 else 10
            }
            return when (action) {
                "sleeping", "sleep_loop", "dancing", "signature_move" -> 10
                else -> 5
            }
        }
        private val TASK_ID = Regex("[a-zA-Z0-9_-]{1,128}(\\.[a-zA-Z0-9_-]+)*")
    }
}
