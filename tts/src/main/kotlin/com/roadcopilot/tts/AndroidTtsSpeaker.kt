package com.roadcopilot.tts

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.roadcopilot.audio.AudioFocusManager
import com.roadcopilot.copilot.SpeechRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface TtsState {
    data object Uninitialized : TtsState
    data object Initializing : TtsState
    data class Ready(val defaultLanguage: String, val voiceCount: Int) : TtsState
    data class LanguageUnavailable(val language: String) : TtsState
    data class Error(val message: String) : TtsState
}

sealed interface SpeakResult {
    data class Completed(val utteranceId: String) : SpeakResult
    data class Interrupted(val utteranceId: String) : SpeakResult
    data class Failed(val utteranceId: String, val reason: String) : SpeakResult
}

data class TtsVoice(val name: String, val locale: String, val needsNetwork: Boolean, val quality: Int)

interface SpeechSynthesizer {
    val state: StateFlow<TtsState>
    suspend fun speak(request: SpeechRequest): SpeakResult
    fun stop()
    fun availableVoices(): List<TtsVoice>
    /** True when the platform TTS engine has a voice for the language and locale (e.g. pt-PT). */
    suspend fun isLanguageAvailable(language: String): Boolean
    fun shutdown()
}

/**
 * Android TextToSpeech implementation. Applies the requested language, voice and speech rate,
 * requests transient audio focus per utterance and reports engine/voice availability instead of
 * silently speaking another language. Works the same on phone speakers and projected Android Auto
 * audio because it uses the standard navigation guidance audio usage.
 */
class AndroidTtsSpeaker(
    context: Context,
    private val audioFocusManager: AudioFocusManager,
) : SpeechSynthesizer {
    private val appContext = context.applicationContext
    private val _state = MutableStateFlow<TtsState>(TtsState.Uninitialized)
    override val state: StateFlow<TtsState> = _state.asStateFlow()
    private val mutex = Mutex()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<SpeakResult>>()
    private var tts: TextToSpeech? = null
    private var initDeferred: CompletableDeferred<Boolean>? = null
    private var released = false

    private val initListener = TextToSpeech.OnInitListener { status ->
        if (status == TextToSpeech.SUCCESS) {
            val engine = tts
            if (engine != null) {
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { complete(utteranceId, SpeakResult.Completed(utteranceId ?: "")) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { complete(utteranceId, SpeakResult.Failed(utteranceId ?: "", "tts_error")) }
                    override fun onError(utteranceId: String?, errorCode: Int) { complete(utteranceId, SpeakResult.Failed(utteranceId ?: "", "tts_error_$errorCode")) }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        complete(utteranceId, SpeakResult.Interrupted(utteranceId ?: ""))
                    }
                })
                val voices = runCatching { engine.voices }.getOrNull().orEmpty()
                _state.value = TtsState.Ready(engine.defaultEngine?.let { "engine" } ?: "tts", voices.size)
                initDeferred?.complete(true)
            } else {
                _state.value = TtsState.Error("engine_null")
                initDeferred?.complete(false)
            }
        } else {
            _state.value = TtsState.Error("tts_init_failed_$status")
            initDeferred?.complete(false)
        }
    }

    private fun complete(utteranceId: String?, result: SpeakResult) {
        if (utteranceId == null) return
        pending.remove(utteranceId)?.complete(result)
    }

    private suspend fun ensureInitialized(): Boolean {
        if (released) return false
        tts?.let { if (_state.value is TtsState.Ready) return true }
        _state.value = TtsState.Initializing
        val deferred = CompletableDeferred<Boolean>()
        initDeferred = deferred
        val engine = withContext(Dispatchers.Main) { TextToSpeech(appContext, initListener) }
        tts = engine
        val ok = withTimeoutOrNull(10_000L) { deferred.await() } ?: false
        if (!ok && _state.value !is TtsState.Error) _state.value = TtsState.Error("tts_init_timeout")
        return ok
    }

    private fun localeFor(language: String): Locale = when {
        language.lowercase(Locale.ROOT).startsWith("pt") -> Locale.forLanguageTag("pt-PT")
        language.lowercase(Locale.ROOT).startsWith("en") -> Locale.forLanguageTag("en-GB")
        else -> Locale.forLanguageTag(language)
    }

    override suspend fun isLanguageAvailable(language: String): Boolean {
        if (!ensureInitialized()) return false
        val engine = tts ?: return false
        val locale = localeFor(language)
        val available = runCatching { engine.isLanguageAvailable(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        return available >= TextToSpeech.LANG_AVAILABLE
    }

    override fun availableVoices(): List<TtsVoice> {
        val engine = tts ?: return emptyList()
        return runCatching {
            engine.voices.orEmpty().map { v: Voice ->
                TtsVoice(v.name, v.locale.toLanguageTag(), v.isNetworkConnectionRequired, v.quality)
            }.sortedWith(compareBy<TtsVoice>({ it.needsNetwork }, { -it.quality }, { it.locale }))
        }.getOrDefault(emptyList())
    }

    private fun pickVoice(engine: TextToSpeech, language: String, preferredName: String?): Voice? {
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        if (preferredName != null) voices.firstOrNull { it.name == preferredName }?.let { return it }
        val locale = localeFor(language)
        val exact = voices.filter { it.locale.language == locale.language && it.locale.country == locale.country }
        val languageOnly = voices.filter { it.locale.language == locale.language }
        return (exact.ifEmpty { languageOnly }).sortedWith(compareBy<Voice>({ it.isNetworkConnectionRequired }, { -it.quality }, { it.name })).firstOrNull()
    }

    override suspend fun speak(request: SpeechRequest): SpeakResult = mutex.withLock {
        val utteranceId = "rc-" + UUID.randomUUID()
        if (!ensureInitialized()) return@withLock SpeakResult.Failed(utteranceId, "tts_not_initialized")
        val engine = tts ?: return@withLock SpeakResult.Failed(utteranceId, "tts_not_initialized")
        val locale = localeFor(request.language)
        val languageResult = runCatching { engine.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        if (languageResult < TextToSpeech.LANG_AVAILABLE) {
            _state.value = TtsState.LanguageUnavailable(request.language)
            return@withLock SpeakResult.Failed(utteranceId, "language_unavailable_${request.language}")
        }
        val voice = pickVoice(engine, request.language, request.voiceName)
        if (voice != null) {
            runCatching { engine.voice = voice }
            // A network-required voice without connectivity fails in the engine; report availability honestly.
            if (voice.isNetworkConnectionRequired && request.voiceName != null) {
                // The user explicitly selected this voice; let the engine decide and surface errors via onError.
            }
        }
        runCatching { engine.setSpeechRate(request.speechRate.coerceIn(0.5f, 2.0f)) }
        runCatching { engine.setAudioAttributes(audioFocusManager.audioAttributes()) }
        if (!audioFocusManager.requestFocus()) {
            // Focus may be delayed (e.g. during a phone call); do not speak over the call.
            return@withLock SpeakResult.Failed(utteranceId, "audio_focus_unavailable")
        }
        val deferred = CompletableDeferred<SpeakResult>()
        pending[utteranceId] = deferred
        val params = Bundle()
        val result = engine.speak(request.text, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        if (result != TextToSpeech.SUCCESS) {
            pending.remove(utteranceId)
            audioFocusManager.abandonFocus()
            return@withLock SpeakResult.Failed(utteranceId, "tts_speak_failed_$result")
        }
        val outcome = withTimeoutOrNull(estimateTimeoutMs(request.text)) { deferred.await() }
            ?: run {
                pending.remove(utteranceId)
                runCatching { engine.stop() }
                SpeakResult.Failed(utteranceId, "tts_timeout")
            }
        audioFocusManager.abandonFocus()
        outcome
    }

    private fun estimateTimeoutMs(text: String): Long = (6_000L + text.length * 80L).coerceAtMost(60_000L)

    override fun stop() {
        runCatching { tts?.stop() }
        pending.values.forEach { it.complete(SpeakResult.Interrupted("stopped")) }
        pending.clear()
        audioFocusManager.abandonFocus()
    }

    override fun shutdown() {
        released = true
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        _state.value = TtsState.Uninitialized
    }
}
