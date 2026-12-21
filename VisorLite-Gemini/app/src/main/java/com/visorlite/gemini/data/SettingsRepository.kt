package com.visorlite.gemini.data

import android.content.Context

data class AssistantSettings(
    val apiKey: String = "",
    val model: String = DEFAULT_MODEL,
    val wakePhrasesRaw: String = DEFAULT_WAKE_PHRASES,
    val alwaysAttachPhoto: Boolean = false,
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT
) {
    val wakePhrases: List<String>
        get() = wakePhrasesRaw
            .split(",")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }

    companion object {
        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_WAKE_PHRASES = "хей мета, эй мета, hey meta, привет мета"
        const val DEFAULT_SYSTEM_PROMPT =
            "Ты голосовой ассистент VisorLite на базе Gemini. " +
            "Отвечай кратко, естественно и по делу на русском языке (обычно 1-3 предложения), " +
            "потому что твой ответ будет зачитан вслух в наушники/очки. " +
            "Если пользователь просит посмотреть, описать что-то вокруг, прочитать текст, " +
            "перевести вывеску или проанализировать картинку — обязательно вызывай инструмент take_photo. " +
            "Если пользователь просит переключить трек, поставить на паузу, включить музыку или " +
            "изменить громкость — обязательно вызывай инструмент control_music."
    }
}

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("visor_gemini_prefs", Context.MODE_PRIVATE)

    fun load(): AssistantSettings {
        return AssistantSettings(
            apiKey = prefs.getString(KEY_API_KEY, "") ?: "",
            model = prefs.getString(KEY_MODEL, AssistantSettings.DEFAULT_MODEL)
                ?: AssistantSettings.DEFAULT_MODEL,
            wakePhrasesRaw = prefs.getString(KEY_WAKE_PHRASES, AssistantSettings.DEFAULT_WAKE_PHRASES)
                ?: AssistantSettings.DEFAULT_WAKE_PHRASES,
            alwaysAttachPhoto = prefs.getBoolean(KEY_ALWAYS_PHOTO, false),
            systemPrompt = prefs.getString(KEY_SYSTEM_PROMPT, AssistantSettings.DEFAULT_SYSTEM_PROMPT)
                ?: AssistantSettings.DEFAULT_SYSTEM_PROMPT
        )
    }

    fun save(settings: AssistantSettings) {
        prefs.edit()
            .putString(KEY_API_KEY, settings.apiKey.trim())
            .putString(KEY_MODEL, settings.model.trim().ifEmpty { AssistantSettings.DEFAULT_MODEL })
            .putString(KEY_WAKE_PHRASES, settings.wakePhrasesRaw)
            .putBoolean(KEY_ALWAYS_PHOTO, settings.alwaysAttachPhoto)
            .putString(KEY_SYSTEM_PROMPT, settings.systemPrompt)
            .apply()
    }

    companion object {
        private const val KEY_API_KEY = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_WAKE_PHRASES = "wake_phrases"
        private const val KEY_ALWAYS_PHOTO = "always_photo"
        private const val KEY_SYSTEM_PROMPT = "system_prompt"
    }
}
