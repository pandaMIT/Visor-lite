package com.visorlite.gemini.ai

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

sealed class GeminiAction {
    data class SpeakText(val text: String) : GeminiAction()
    data class TakePhoto(val question: String) : GeminiAction()
    data class ControlMusic(val action: String, val spokenConfirmation: String?) : GeminiAction()
    data class Error(val message: String) : GeminiAction()
}

data class ConversationTurn(
    val role: String, // "user" or "model"
    val text: String
)

class GeminiClient {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val history = mutableListOf<ConversationTurn>()
    private val maxHistoryTurns = 10

    fun clearHistory() {
        history.clear()
    }

    suspend fun askWithTools(
        apiKey: String,
        model: String,
        systemPrompt: String,
        userText: String
    ): GeminiAction = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext GeminiAction.Error("Не указан Gemini API ключ в настройках.")
        }

        try {
            val contents = JSONArray()
            history.takeLast(maxHistoryTurns).forEach { turn ->
                contents.put(
                    JSONObject()
                        .put("role", turn.role)
                        .put("parts", JSONArray().put(JSONObject().put("text", turn.text)))
                )
            }
            contents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", userText)))
            )

            val payload = JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                )
                .put("contents", contents)
                .put("tools", buildToolsSchema())
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.5)
                        .put("maxOutputTokens", 512)
                )

            val responseJson = executeGenerateContent(apiKey, model, payload)
            val candidate = responseJson.optJSONArray("candidates")?.optJSONObject(0)
                ?: return@withContext GeminiAction.Error("Пустой ответ от Gemini.")

            val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
                ?: return@withContext GeminiAction.Error("Нет данных в ответе Gemini.")

            // Сначала проверяем, вызвала ли модель инструмент (functionCall)
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                val fnCall = part.optJSONObject("functionCall")
                if (fnCall != null) {
                    val fnName = fnCall.optString("name")
                    val args = fnCall.optJSONObject("args") ?: JSONObject()
                    return@withContext when (fnName) {
                        "take_photo" -> {
                            val question = args.optString("question").ifBlank { userText }
                            GeminiAction.TakePhoto(question)
                        }
                        "control_music" -> {
                            val action = args.optString("action", "next")
                            GeminiAction.ControlMusic(action, null)
                        }
                        else -> GeminiAction.Error("Неизвестный инструмент: $fnName")
                    }
                }
            }

            // Иначе собираем текстовый ответ
            val textReply = buildString {
                for (i in 0 until parts.length()) {
                    val text = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                    if (text.isNotBlank()) {
                        if (isNotEmpty()) append(" ")
                        append(text.trim())
                    }
                }
            }

            if (textReply.isBlank()) {
                return@withContext GeminiAction.Error("Gemini не вернул текст.")
            }

            appendHistory(userText, textReply)
            GeminiAction.SpeakText(textReply)
        } catch (e: Exception) {
            GeminiAction.Error("Ошибка Gemini: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    suspend fun analyzePhoto(
        apiKey: String,
        model: String,
        systemPrompt: String,
        userQuestion: String,
        jpegBytes: ByteArray
    ): GeminiAction = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext GeminiAction.Error("Не указан Gemini API ключ в настройках.")
        }

        try {
            val base64Image = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
            val userParts = JSONArray()
                .put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", base64Image)
                    )
                )
                .put(JSONObject().put("text", userQuestion))

            val contents = JSONArray().put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", userParts)
            )

            val payload = JSONObject()
                .put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                )
                .put("contents", contents)
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.4)
                        .put("maxOutputTokens", 512)
                )

            val responseJson = executeGenerateContent(apiKey, model, payload)
            val parts = responseJson.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?: return@withContext GeminiAction.Error("Не удалось получить описание фото.")

            val reply = buildString {
                for (i in 0 until parts.length()) {
                    val t = parts.optJSONObject(i)?.optString("text", "").orEmpty()
                    if (t.isNotBlank()) {
                        if (isNotEmpty()) append(" ")
                        append(t.trim())
                    }
                }
            }

            if (reply.isBlank()) {
                GeminiAction.Error("Gemini вернул пустое описание фото.")
            } else {
                appendHistory("[Фото] $userQuestion", reply)
                GeminiAction.SpeakText(reply)
            }
        } catch (e: Exception) {
            GeminiAction.Error("Ошибка анализа фото: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun executeGenerateContent(
        apiKey: String,
        model: String,
        payload: JSONObject
    ): JSONObject {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(url)
            .post(body)
            .build()

        httpClient.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val errMsg = runCatching {
                    JSONObject(raw).optJSONObject("error")?.optString("message")
                }.getOrNull()
                throw IllegalStateException("HTTP ${response.code}: ${errMsg ?: raw.take(200)}")
            }
            return JSONObject(raw)
        }
    }

    private fun buildToolsSchema(): JSONArray {
        val takePhotoDecl = JSONObject()
            .put("name", "take_photo")
            .put(
                "description",
                "Делает фото с камеры, чтобы увидеть что перед пользователем, проанализировать картинку, прочитать или перевести текст."
            )
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject().put(
                            "question",
                            JSONObject()
                                .put("type", "STRING")
                                .put("description", "Вопрос пользователя относительно фотографии")
                        )
                    )
                    .put("required", JSONArray().put("question"))
            )

        val controlMusicDecl = JSONObject()
            .put("name", "control_music")
            .put(
                "description",
                "Управляет воспроизведением музыки на устройстве: переключение треков, пауза, воспроизведение, громкость."
            )
            .put(
                "parameters",
                JSONObject()
                    .put("type", "OBJECT")
                    .put(
                        "properties",
                        JSONObject().put(
                            "action",
                            JSONObject()
                                .put("type", "STRING")
                                .put(
                                    "enum",
                                    JSONArray()
                                        .put("next")
                                        .put("previous")
                                        .put("play_pause")
                                        .put("play")
                                        .put("pause")
                                        .put("volume_up")
                                        .put("volume_down")
                                )
                                .put("description", "Действие управления плеером")
                        )
                    )
                    .put("required", JSONArray().put("action"))
            )

        val declarations = JSONArray()
            .put(takePhotoDecl)
            .put(controlMusicDecl)

        return JSONArray().put(JSONObject().put("functionDeclarations", declarations))
    }

    private fun appendHistory(userText: String, modelText: String) {
        history.add(ConversationTurn("user", userText))
        history.add(ConversationTurn("model", modelText))
        while (history.size > maxHistoryTurns) {
            history.removeAt(0)
        }
    }
}
