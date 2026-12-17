package com.roadcopilot.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages transient audio focus for navigation guidance using USAGE_ASSISTANCE_NAVIGATION_GUIDANCE.
 * Requests MAY_DUCK so music is lowered instead of stopped; handles transient loss (e.g. phone call)
 * by reporting focus loss so the caller can resume queued guidance afterwards.
 */
class AudioFocusManager(context: Context) {
    enum class FocusState { NONE, GAINED, LOST_TRANSIENT, LOST_PERMANENT }

    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val _state = MutableStateFlow(FocusState.NONE)
    val state: StateFlow<FocusState> = _state.asStateFlow()
    private var request: AudioFocusRequest? = null

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        _state.value = when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> FocusState.GAINED
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> FocusState.LOST_TRANSIENT
            AudioManager.AUDIOFOCUS_LOSS -> FocusState.LOST_PERMANENT
            else -> _state.value
        }
    }

    fun audioAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    fun requestFocus(): Boolean {
        val attrs = audioAttributes()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(listener, Handler(Looper.getMainLooper()))
            .build()
        request = req
        val result = try {
            audioManager.requestAudioFocus(req)
        } catch (e: SecurityException) {
            AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        _state.value = if (granted) FocusState.GAINED else FocusState.NONE
        return granted
    }

    fun abandonFocus() {
        request?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        request = null
        _state.value = FocusState.NONE
    }
}
