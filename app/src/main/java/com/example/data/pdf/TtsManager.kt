package com.example.data.pdf

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

class TtsManager(context: Context) : TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = TextToSpeech(context.applicationContext, this)
    @Volatile
    private var isInitialized = false
    @Volatile
    private var pendingUtterance: String? = null

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val _currentSentence = MutableStateFlow("")
    val currentSentence: StateFlow<String> = _currentSentence.asStateFlow()

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val engine = tts ?: return
            val langResult = engine.setLanguage(Locale.getDefault())
            if (langResult == TextToSpeech.LANG_MISSING_DATA || langResult == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.US)
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    _isPlaying.value = true
                }

                override fun onDone(utteranceId: String?) {
                    _isPlaying.value = false
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    _isPlaying.value = false
                }

                override fun onError(utteranceId: String?, errorCode: Int) {
                    _isPlaying.value = false
                }
            })
            isInitialized = true
            val queued = pendingUtterance
            pendingUtterance = null
            if (!queued.isNullOrBlank()) {
                speak(queued)
            }
        }
    }

    fun speak(text: String) {
        if (text.isBlank()) return
        if (!isInitialized) {
            pendingUtterance = text
            _currentSentence.value = text.take(120)
            return
        }
        pendingUtterance = null
        _currentSentence.value = text.take(120)
        tts?.setSpeechRate(_playbackSpeed.value)
        val res = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "PDF_READ_ALOUD")
        _isPlaying.value = (res == TextToSpeech.SUCCESS)
    }

    fun stop() {
        pendingUtterance = null
        tts?.stop()
        _isPlaying.value = false
        _currentSentence.value = ""
    }

    fun setSpeed(speed: Float) {
        _playbackSpeed.value = speed
        tts?.setSpeechRate(speed)
    }

    fun shutdown() {
        pendingUtterance = null
        isInitialized = false
        _isPlaying.value = false
        _currentSentence.value = ""
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
