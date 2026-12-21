package com.visorlite.gemini.assistant

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class AssistantMode(val label: String) {
    STOPPED("Остановлен"),
    WAITING_WAKE_WORD("Жду «Хей Мета»..."),
    LISTENING_QUESTION("Слушаю вопрос..."),
    THINKING("Думаю (Gemini)..."),
    CAPTURING_PHOTO("Делаю фото..."),
    SPEAKING("Отвечаю голосом...")
}

data class ChatLogEntry(
    val time: String,
    val sender: String, // "Вы", "Gemini", "Система"
    val text: String
)

data class AssistantUiState(
    val isRunning: Boolean = false,
    val mode: AssistantMode = AssistantMode.STOPPED,
    val lastHeard: String = "",
    val logs: List<ChatLogEntry> = emptyList()
)

object AssistantStateHolder {
    private val _state = MutableStateFlow(AssistantUiState())
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    fun setRunning(running: Boolean) {
        _state.update {
            it.copy(
                isRunning = running,
                mode = if (running) AssistantMode.WAITING_WAKE_WORD else AssistantMode.STOPPED
            )
        }
    }

    fun setMode(mode: AssistantMode) {
        _state.update { it.copy(mode = mode) }
    }

    fun setLastHeard(text: String) {
        _state.update { it.copy(lastHeard = text) }
    }

    fun addLog(sender: String, text: String) {
        val entry = ChatLogEntry(
            time = timeFormat.format(Date()),
            sender = sender,
            text = text
        )
        _state.update { current ->
            current.copy(logs = (current.logs + entry).takeLast(60))
        }
    }

    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }
}
