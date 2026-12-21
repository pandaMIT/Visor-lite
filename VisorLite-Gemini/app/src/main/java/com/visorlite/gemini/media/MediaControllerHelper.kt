package com.visorlite.gemini.media

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent

class MediaControllerHelper(context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun execute(action: String): String {
        return when (action.lowercase()) {
            "next" -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                "Переключаю на следующий трек."
            }
            "previous" -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                "Включаю предыдущий трек."
            }
            "play" -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY)
                "Продолжаю воспроизведение."
            }
            "pause" -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
                "Ставлю музыку на паузу."
            }
            "play_pause" -> {
                dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                "Переключаю паузу."
            }
            "volume_up" -> {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_RAISE,
                    AudioManager.FLAG_SHOW_UI
                )
                "Делаю громче."
            }
            "volume_down" -> {
                audioManager.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI
                )
                "Делаю тише."
            }
            else -> "Неизвестная команда плеера: $action"
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0)
        val upEvent = KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0)
        audioManager.dispatchMediaKeyEvent(downEvent)
        audioManager.dispatchMediaKeyEvent(upEvent)
    }
}
