package com.visorlite.gemini.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.visorlite.gemini.MainActivity
import com.visorlite.gemini.ai.GeminiAction
import com.visorlite.gemini.ai.GeminiClient
import com.visorlite.gemini.camera.PhoneCameraCaptureHelper
import com.visorlite.gemini.camera.PhotoCaptureProvider
import com.visorlite.gemini.data.SettingsRepository
import com.visorlite.gemini.media.MediaControllerHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

class VisorAssistantService : LifecycleService(), TextToSpeech.OnInitListener {

    private lateinit var settingsRepo: SettingsRepository
    private lateinit var mediaController: MediaControllerHelper
    private lateinit var photoProvider: PhotoCaptureProvider
    private val geminiClient = GeminiClient()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var isListening = false
    private var isDestroyed = false
    private var activeTaskJob: Job? = null
    private var currentMode: AssistantMode = AssistantMode.WAITING_WAKE_WORD

    override fun onCreate() {
        super.onCreate()
        settingsRepo = SettingsRepository(this)
        mediaController = MediaControllerHelper(this)
        photoProvider = PhoneCameraCaptureHelper(this, this)
        tts = TextToSpeech(this, this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TRIGGER_QUESTION -> {
                startForegroundInternal()
                enterQuestionListeningMode()
                return START_STICKY
            }
            ACTION_TRIGGER_PHOTO -> {
                startForegroundInternal()
                val prompt = intent.getStringExtra(EXTRA_PROMPT)
                    ?: "Опиши кратко, что ты видишь на этом фото."
                runPhotoAnalysis(prompt)
                return START_STICKY
            }
            ACTION_TEXT_QUERY -> {
                startForegroundInternal()
                val query = intent.getStringExtra(EXTRA_PROMPT).orEmpty()
                if (query.isNotBlank()) {
                    handleUserQuestion(query)
                }
                return START_STICKY
            }
            else -> {
                startForegroundInternal()
                AssistantStateHolder.setRunning(true)
                AssistantStateHolder.addLog("Система", "Ассистент запущен. Скажите «Хей Мета».")
                enterWakeWordMode()
                return START_STICKY
            }
        }
    }

    private fun startForegroundInternal() {
        val notification = buildNotification("Слушаю «Хей Мета»...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val ruResult = tts?.setLanguage(Locale("ru", "RU"))
            if (ruResult == TextToSpeech.LANG_MISSING_DATA || ruResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale.getDefault())
            }
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    mainHandler.post {
                        if (!isDestroyed) enterWakeWordMode()
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post {
                        if (!isDestroyed) enterWakeWordMode()
                    }
                }
            })
            ttsReady = true
        }
    }

    private fun enterWakeWordMode() {
        if (isDestroyed) return
        currentMode = AssistantMode.WAITING_WAKE_WORD
        AssistantStateHolder.setMode(AssistantMode.WAITING_WAKE_WORD)
        updateNotification("Жду «Хей Мета»...")
        scheduleListening(delayMs = 250L)
    }

    private fun enterQuestionListeningMode() {
        if (isDestroyed) return
        tts?.stop()
        playActivationBeep()
        currentMode = AssistantMode.LISTENING_QUESTION
        AssistantStateHolder.setMode(AssistantMode.LISTENING_QUESTION)
        AssistantStateHolder.addLog("Система", "Активация! Слушаю ваш вопрос...")
        updateNotification("Слушаю вопрос...")
        scheduleListening(delayMs = 150L)
    }

    private fun scheduleListening(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            if (!isDestroyed && (currentMode == AssistantMode.WAITING_WAKE_WORD || currentMode == AssistantMode.LISTENING_QUESTION)) {
                startSpeechRecognition()
            }
        }, delayMs)
    }

    private fun startSpeechRecognition() {
        if (isDestroyed) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            AssistantStateHolder.addLog("Система", "Распознавание речи недоступно на устройстве.")
            return
        }

        stopSpeechRecognition()

        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                }

                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    isListening = false
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    if (partial.isNotBlank()) {
                        AssistantStateHolder.setLastHeard(partial)
                    }
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val text = matches.firstOrNull().orEmpty().trim()
                    if (text.isBlank()) {
                        restartCurrentListeningLoop()
                        return
                    }
                    AssistantStateHolder.setLastHeard(text)
                    onSpeechRecognized(text)
                }

                override fun onError(error: Int) {
                    isListening = false
                    // При таймауте или тишине мягко перезапускаем прослушивание
                    if (currentMode == AssistantMode.LISTENING_QUESTION &&
                        (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                    ) {
                        AssistantStateHolder.addLog("Система", "Вопрос не услышан, возвращаюсь в режим ожидания.")
                        enterWakeWordMode()
                    } else {
                        scheduleListening(delayMs = 500L)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
        }

        val recognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            if (currentMode == AssistantMode.LISTENING_QUESTION) {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            } else {
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            }
        }

        runCatching {
            speechRecognizer?.startListening(recognizerIntent)
        }.onFailure {
            scheduleListening(delayMs = 800L)
        }
    }

    private fun stopSpeechRecognition() {
        isListening = false
        runCatching {
            speechRecognizer?.stopListening()
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    private fun restartCurrentListeningLoop() {
        if (currentMode == AssistantMode.WAITING_WAKE_WORD || currentMode == AssistantMode.LISTENING_QUESTION) {
            scheduleListening(delayMs = 300L)
        }
    }

    private fun onSpeechRecognized(text: String) {
        if (currentMode == AssistantMode.WAITING_WAKE_WORD) {
            val settings = settingsRepo.load()
            val normalized = text.lowercase()
            val matchedWake = settings.wakePhrases.firstOrNull { normalized.contains(it) }
            if (matchedWake != null) {
                // Если пользователь сказал «Хей Мета, переключи трек» одной фразой — сразу выполняем!
                val idx = normalized.indexOf(matchedWake)
                val remainder = text.substring(idx + matchedWake.length)
                    .trim()
                    .trimStart(',', '.', ':', '-', ' ')
                if (remainder.length >= 3) {
                    playActivationBeep()
                    handleUserQuestion(remainder)
                } else {
                    enterQuestionListeningMode()
                }
            } else {
                scheduleListening(delayMs = 250L)
            }
        } else if (currentMode == AssistantMode.LISTENING_QUESTION) {
            handleUserQuestion(text)
        }
    }

    private fun handleUserQuestion(question: String) {
        stopSpeechRecognition()
        activeTaskJob?.cancel()
        activeTaskJob = lifecycleScope.launch {
            val settings = settingsRepo.load()
            AssistantStateHolder.addLog("Вы", question)

            if (settings.alwaysAttachPhoto) {
                runPhotoAnalysisInternal(question)
                return@launch
            }

            currentMode = AssistantMode.THINKING
            AssistantStateHolder.setMode(AssistantMode.THINKING)
            updateNotification("Запрос к Gemini...")

            when (val result = geminiClient.askWithTools(
                apiKey = settings.apiKey,
                model = settings.model,
                systemPrompt = settings.systemPrompt,
                userText = question
            )) {
                is GeminiAction.SpeakText -> {
                    AssistantStateHolder.addLog("Gemini", result.text)
                    speak(result.text)
                }
                is GeminiAction.TakePhoto -> {
                    AssistantStateHolder.addLog("Система", "Gemini запросил фото: «${result.question}»")
                    runPhotoAnalysisInternal(result.question)
                }
                is GeminiAction.ControlMusic -> {
                    val reply = mediaController.execute(result.action)
                    AssistantStateHolder.addLog("Плеер", "$reply (${result.action})")
                    speak(result.spokenConfirmation ?: reply)
                }
                is GeminiAction.Error -> {
                    AssistantStateHolder.addLog("Ошибка", result.message)
                    speak(result.message)
                }
            }
        }
    }

    private fun runPhotoAnalysis(prompt: String) {
        stopSpeechRecognition()
        activeTaskJob?.cancel()
        activeTaskJob = lifecycleScope.launch {
            AssistantStateHolder.addLog("Вы", "[Фото] $prompt")
            runPhotoAnalysisInternal(prompt)
        }
    }

    private suspend fun runPhotoAnalysisInternal(prompt: String) {
        val settings = settingsRepo.load()
        currentMode = AssistantMode.CAPTURING_PHOTO
        AssistantStateHolder.setMode(AssistantMode.CAPTURING_PHOTO)
        updateNotification("Делаю снимок...")

        val jpegBytes = photoProvider.captureJpeg()
        if (jpegBytes == null) {
            val msg = "Не удалось сделать фотографию. Проверьте разрешение камеры."
            AssistantStateHolder.addLog("Ошибка", msg)
            speak(msg)
            return
        }

        currentMode = AssistantMode.THINKING
        AssistantStateHolder.setMode(AssistantMode.THINKING)
        updateNotification("Анализирую фото в Gemini...")

        when (val result = geminiClient.analyzePhoto(
            apiKey = settings.apiKey,
            model = settings.model,
            systemPrompt = settings.systemPrompt,
            userQuestion = prompt,
            jpegBytes = jpegBytes
        )) {
            is GeminiAction.SpeakText -> {
                AssistantStateHolder.addLog("Gemini (фото)", result.text)
                speak(result.text)
            }
            is GeminiAction.Error -> {
                AssistantStateHolder.addLog("Ошибка", result.message)
                speak(result.message)
            }
            else -> enterWakeWordMode()
        }
    }

    private fun speak(text: String) {
        currentMode = AssistantMode.SPEAKING
        AssistantStateHolder.setMode(AssistantMode.SPEAKING)
        updateNotification("Отвечаю...")

        if (ttsReady && tts != null) {
            val utteranceId = UUID.randomUUID().toString()
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        } else {
            lifecycleScope.launch {
                delay(1000L)
                enterWakeWordMode()
            }
        }
    }

    private fun playActivationBeep() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 130)
            mainHandler.postDelayed({ tone.release() }, 250L)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "VisorLite Gemini Ассистент",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, VisorAssistantService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("VisorLite Gemini")
            .setContentText(statusText)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Стоп", stopIntent)
            .build()
    }

    private fun updateNotification(statusText: String) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    override fun onDestroy() {
        isDestroyed = true
        activeTaskJob?.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        stopSpeechRecognition()
        tts?.stop()
        tts?.shutdown()
        (photoProvider as? PhoneCameraCaptureHelper)?.shutdown()
        AssistantStateHolder.setRunning(false)
        AssistantStateHolder.addLog("Система", "Ассистент остановлен.")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "visor_gemini_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.visorlite.gemini.START"
        const val ACTION_STOP = "com.visorlite.gemini.STOP"
        const val ACTION_TRIGGER_QUESTION = "com.visorlite.gemini.TRIGGER_QUESTION"
        const val ACTION_TRIGGER_PHOTO = "com.visorlite.gemini.TRIGGER_PHOTO"
        const val ACTION_TEXT_QUERY = "com.visorlite.gemini.TEXT_QUERY"
        const val EXTRA_PROMPT = "extra_prompt"

        fun start(context: Context) {
            val intent = Intent(context, VisorAssistantService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, VisorAssistantService::class.java))
        }

        fun triggerQuestion(context: Context) {
            val intent = Intent(context, VisorAssistantService::class.java).setAction(ACTION_TRIGGER_QUESTION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun triggerPhoto(context: Context, prompt: String = "Опиши кратко, что ты видишь на фото.") {
            val intent = Intent(context, VisorAssistantService::class.java)
                .setAction(ACTION_TRIGGER_PHOTO)
                .putExtra(EXTRA_PROMPT, prompt)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun sendTextQuery(context: Context, text: String) {
            val intent = Intent(context, VisorAssistantService::class.java)
                .setAction(ACTION_TEXT_QUERY)
                .putExtra(EXTRA_PROMPT, text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
