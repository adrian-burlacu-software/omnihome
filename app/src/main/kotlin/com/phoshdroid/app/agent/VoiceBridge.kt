package com.phoshdroid.app.agent

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.core.content.ContextCompat
import java.util.ArrayDeque
import java.util.LinkedHashSet
import java.util.Locale

/**
 * Native half of the Omdroid Agent voice loop: Android speech recognition and text-to-speech
 * exposed to the chat page as `window.OmdroidVoice` (see docs/briefs/r20-COMMON.md).
 *
 * The page never captures audio itself. It calls [available], [start], [stop], [speak] and
 * [stopSpeaking]; every result comes back through one function it defines,
 * `window.__omdroidVoiceEmit("<json>")`, built by [VoiceEvents]. Recogniser callbacks and TTS
 * progress arrive on the main thread, so every page event is posted there.
 *
 * Barge-in: opening the microphone calls `stopSpeaking()` before listening starts, so the
 * assistant never talks over the user. Streamed answers are spoken sentence by sentence as tokens
 * arrive; `speakDone` fires only after the TTS queue has drained and no new text has arrived for a
 * grace period.
 */
class VoiceBridge(
    private val activity: Activity,
    private val webView: WebView,
    private val requestMicPermission: () -> Unit,
) : TextToSpeech.OnInitListener {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val chunker = SentenceChunker()
    private val queuedForSpeech = ArrayDeque<String>()
    private val activeUtterances = LinkedHashSet<String>()

    @Volatile
    private var destroyed = false

    @Volatile
    private var paused = false

    @Volatile
    private var permissionDenied = false

    @Volatile
    private var ttsFailed = false

    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var retriedThisUtterance = false
    private var recreateScheduled = false
    private var endEmitted = false
    private var stoppedByUser = false

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var speakStarted = false
    private var lastReceivedText = ""
    private var utteranceSeq = 0
    private var audioFocusRequest: AudioFocusRequest? = null

    init {
        // TextToSpeech binds asynchronously; onInit() flushes anything the page queued early.
        mainHandler.post {
            if (!destroyed) tts = TextToSpeech(activity.applicationContext, this)
        }
    }

    // ---------------------------------------------------------------------------------------
    // The page-facing contract. Methods run on the WebView's JavaScript thread, so each one
    // hops to the main thread before touching recogniser or TTS state.
    // ---------------------------------------------------------------------------------------

    /** `"1"` when recognition and speech are usable here, `"0"` otherwise. */
    @JavascriptInterface
    fun available(): String {
        if (destroyed || permissionDenied || ttsFailed) return "0"
        return if (SpeechRecognizer.isRecognitionAvailable(activity)) "1" else "0"
    }

    /** Begins one utterance, requesting the microphone permission on first use. */
    @JavascriptInterface
    fun start() {
        if (destroyed || paused) return
        mainHandler.post { startListening() }
    }

    /** Ends listening early; the page still receives `end`. */
    @JavascriptInterface
    fun stop() {
        if (destroyed) return
        mainHandler.post { stopListening() }
    }

    /**
     * Queues assistant text for speech. Each call is either the next streamed fragment or the
     * answer so far (the accumulated-prefix shape is detected); only the new text is spoken.
     */
    @JavascriptInterface
    fun speak(text: String?) {
        if (destroyed) return
        val value = text.orEmpty()
        mainHandler.post { onSpeakText(value) }
    }

    /** Stops speech and clears everything queued, e.g. when a new turn starts. */
    @JavascriptInterface
    fun stopSpeaking() {
        if (destroyed) return
        mainHandler.post { stopSpeakingInternal(notifyPage = true) }
    }

    // ---------------------------------------------------------------------------------------
    // Lifecycle, driven by TensorFoldActivity. Nothing survives onDestroy and no callback
    // reaches the page afterwards.
    // ---------------------------------------------------------------------------------------

    fun onMicPermissionResult(granted: Boolean) {
        if (destroyed) return
        if (granted) {
            permissionDenied = false
            startListening()
        } else {
            permissionDenied = true
            emitError(ERROR_PERMISSION_DENIED, "Microphone permission denied")
        }
    }

    fun onResume() {
        paused = false
    }

    fun onPause() {
        paused = true
        stopListening()
        stopSpeakingInternal(notifyPage = true)
    }

    fun shutdown() {
        destroyed = true
        mainHandler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        chunker.clear()
        queuedForSpeech.clear()
        activeUtterances.clear()
        lastReceivedText = ""
        speakStarted = false
        tts?.stop()
        tts?.shutdown()
        tts = null
        ttsReady = false
        abandonAudioFocus()
    }

    // ---------------------------------------------------------------------------------------
    // Recognition
    // ---------------------------------------------------------------------------------------

    private fun startListening() {
        if (destroyed) return
        if (!micGranted()) {
            if (permissionDenied) {
                emitError(ERROR_PERMISSION_DENIED, "Microphone permission denied")
                return
            }
            requestMicPermission()
            return
        }
        // Barge-in: never let the assistant talk over the user.
        stopSpeakingInternal(notifyPage = true)
        beginUtterance(retried = false)
    }

    // The microphone permission is checked by startListening() before this runs; the callers that
    // skip it are the permission-result path (granted) and the recreation retry (re-checked).
    @SuppressLint("MissingPermission")
    private fun beginUtterance(retried: Boolean) {
        if (destroyed) return
        val engine = ensureRecognizer() ?: return
        if (listening) {
            runCatching { engine.cancel() }
            listening = false
        }
        endEmitted = false
        retriedThisUtterance = retried
        stoppedByUser = false
        try {
            engine.startListening(recognizerIntent())
            listening = true
        } catch (e: RuntimeException) {
            android.util.Log.w(TAG, "voice: startListening failed: ${e.message}")
            retryAfterRecreate(e.message)
        }
    }

    private fun stopListening() {
        // A cancelled recogniser can still deliver an error on some implementations; remember
        // that this end was asked for so that error never recreates the recogniser.
        stoppedByUser = true
        if (!listening) return
        listening = false
        runCatching { recognizer?.cancel() }
        emitEndOnce()
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        recognizer?.let { return it }
        val created =
            try {
                // On-device recognition (public since API 31, our minSdk) keeps audio on the
                // phone; the platform recogniser is the fallback when no pack is installed.
                if (SpeechRecognizer.isOnDeviceRecognitionAvailable(activity)) {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(activity)
                } else {
                    SpeechRecognizer.createSpeechRecognizer(activity)
                }
            } catch (e: RuntimeException) {
                android.util.Log.w(TAG, "voice: recogniser unavailable: ${e.message}")
                emitError(ERROR_UNAVAILABLE, "Speech recognition is unavailable on this device")
                null
            }
        created?.setRecognitionListener(recognitionListener)
        recognizer = created
        return created
    }

    private fun destroyRecognizer() {
        val engine = recognizer ?: return
        recognizer = null
        listening = false
        runCatching { engine.setRecognitionListener(null) }
        runCatching { engine.destroy() }
    }

    /**
     * One recreation per utterance: a recogniser that reports busy/client is destroyed and a fresh
     * one starts the same utterance; a second failure surfaces as an error instead of looping.
     */
    private fun retryAfterRecreate(reason: String?) {
        if (retriedThisUtterance || recreateScheduled) {
            emitError(ERROR_INTERNAL, reason ?: "Speech recognition failed")
            emitEndOnce()
            return
        }
        recreateScheduled = true
        destroyRecognizer()
        mainHandler.postDelayed(
            {
                recreateScheduled = false
                if (!destroyed && !paused && micGranted()) beginUtterance(retried = true)
            },
            RECREATE_DELAY_MS,
        )
    }

    private fun recognizerIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.packageName)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

    private val recognitionListener =
        object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) = Unit

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                listening = false
                emitEndOnce()
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val text = firstResult(partialResults) ?: return
                emit(VoiceEvents.partial(text))
            }

            override fun onResults(results: Bundle?) {
                listening = false
                val text = firstResult(results)
                if (text == null) {
                    emitError(SpeechRecognizer.ERROR_NO_MATCH, "No speech recognised")
                } else {
                    emit(VoiceEvents.final(text))
                }
                emitEndOnce()
            }

            override fun onError(error: Int) {
                listening = false
                android.util.Log.w(TAG, "voice: recognition error $error (${errorMessage(error)})")
                if (stoppedByUser) {
                    // The page (or a pause) already ended this utterance.
                    stoppedByUser = false
                    return
                }
                if ((error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_CLIENT) &&
                    !retriedThisUtterance
                ) {
                    retryAfterRecreate(errorMessage(error))
                    return
                }
                emitError(error, errorMessage(error))
                emitEndOnce()
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        }

    private fun firstResult(results: Bundle?): String? =
        results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun errorMessage(error: Int): String =
        when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
            SpeechRecognizer.ERROR_CLIENT -> "Speech recogniser client error"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission denied"
            SpeechRecognizer.ERROR_NETWORK -> "Network error"
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
            SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognised"
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recogniser is busy"
            SpeechRecognizer.ERROR_SERVER -> "Speech recogniser server error"
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech detected"
            else -> "Speech recognition failed ($error)"
        }

    // ---------------------------------------------------------------------------------------
    // Speech
    // ---------------------------------------------------------------------------------------

    private fun onSpeakText(value: String) {
        if (destroyed) return
        if (value.isBlank()) {
            flushPendingSpeech()
            return
        }
        val delta =
            when {
                value == lastReceivedText -> return
                value.startsWith(lastReceivedText) -> value.substring(lastReceivedText.length)
                else -> value
            }
        lastReceivedText =
            if (value.startsWith(lastReceivedText)) value else lastReceivedText + value
        chunker.append(delta).forEach(::enqueueSentence)
        mainHandler.removeCallbacks(idleFlush)
        mainHandler.postDelayed(idleFlush, IDLE_FLUSH_MS)
    }

    private val idleFlush =
        Runnable {
            if (destroyed) return@Runnable
            flushPendingSpeech()
        }

    private fun flushPendingSpeech() {
        mainHandler.removeCallbacks(idleFlush)
        chunker.flush().forEach(::enqueueSentence)
        if (activeUtterances.isEmpty() && queuedForSpeech.isEmpty() && speakStarted) {
            scheduleSpeakDone()
        }
    }

    private fun enqueueSentence(sentence: String) {
        val clean = sentence.trim()
        if (clean.isBlank()) return
        mainHandler.removeCallbacks(speakDone)
        if (ttsFailed) return
        if (!ttsReady) {
            queuedForSpeech.addLast(clean)
            return
        }
        val engine = tts ?: return
        if (!speakStarted) {
            speakStarted = true
            requestAudioFocus()
            emit(VoiceEvents.speakStart())
        }
        val utteranceId = "omdroid-voice-${utteranceSeq++}"
        activeUtterances.add(utteranceId)
        val queued = engine.speak(clean, TextToSpeech.QUEUE_ADD, null, utteranceId)
        if (queued != TextToSpeech.SUCCESS) {
            activeUtterances.remove(utteranceId)
            android.util.Log.w(TAG, "voice: TextToSpeech.speak returned $queued")
        }
        if (activeUtterances.isEmpty()) scheduleSpeakDone()
    }

    private val speakDone =
        Runnable {
            if (destroyed) return@Runnable
            if (activeUtterances.isEmpty() && queuedForSpeech.isEmpty() && chunker.pending.isBlank()) {
                val wasSpeaking = speakStarted
                speakStarted = false
                abandonAudioFocus()
                if (wasSpeaking) emit(VoiceEvents.speakDone())
            }
        }

    /** Gives a mid-answer stream pause a chance to arrive before declaring the answer spoken. */
    private fun scheduleSpeakDone() {
        mainHandler.removeCallbacks(speakDone)
        mainHandler.postDelayed(speakDone, SPEAK_DONE_GRACE_MS)
    }

    private fun stopSpeakingInternal(notifyPage: Boolean) {
        mainHandler.removeCallbacks(idleFlush)
        mainHandler.removeCallbacks(speakDone)
        chunker.clear()
        queuedForSpeech.clear()
        activeUtterances.clear()
        lastReceivedText = ""
        runCatching { tts?.stop() }
        val wasSpeaking = speakStarted
        speakStarted = false
        abandonAudioFocus()
        if (notifyPage && wasSpeaking) emit(VoiceEvents.speakDone())
    }

    private val progressListener =
        object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                postUtteranceFinished(utteranceId)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                postUtteranceFinished(utteranceId)
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                postUtteranceFinished(utteranceId)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                postUtteranceFinished(utteranceId)
            }
        }

    private fun postUtteranceFinished(utteranceId: String?) {
        mainHandler.post {
            if (destroyed) return@post
            if (utteranceId == null) return@post
            activeUtterances.remove(utteranceId)
            if (activeUtterances.isEmpty() && queuedForSpeech.isEmpty()) scheduleSpeakDone()
        }
    }

    override fun onInit(status: Int) {
        mainHandler.post {
            if (destroyed) return@post
            val engine = tts ?: return@post
            if (status != TextToSpeech.SUCCESS) {
                ttsFailed = true
                queuedForSpeech.clear()
                android.util.Log.w(TAG, "voice: TextToSpeech init failed ($status)")
                return@post
            }
            if (!applyLanguage(engine, Locale.getDefault()) && !applyLanguage(engine, Locale.US)) {
                ttsFailed = true
                queuedForSpeech.clear()
                android.util.Log.w(TAG, "voice: no usable TextToSpeech language")
                return@post
            }
            engine.setSpeechRate(1.0f)
            engine.setOnUtteranceProgressListener(progressListener)
            ttsReady = true
            while (queuedForSpeech.isNotEmpty()) enqueueSentence(queuedForSpeech.removeFirst())
        }
    }

    private fun applyLanguage(engine: TextToSpeech, locale: Locale): Boolean =
        when (engine.setLanguage(locale)) {
            TextToSpeech.LANG_MISSING_DATA, TextToSpeech.LANG_NOT_SUPPORTED -> false
            else -> true
        }

    // ---------------------------------------------------------------------------------------
    // Audio focus
    // ---------------------------------------------------------------------------------------

    private fun requestAudioFocus() {
        if (audioFocusRequest != null) return
        val manager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val request =
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { change ->
                    if (change == AudioManager.AUDIOFOCUS_LOSS ||
                        change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                    ) {
                        mainHandler.post { stopSpeakingInternal(notifyPage = true) }
                    }
                }
                .build()
        if (manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            audioFocusRequest = request
        }
    }

    private fun abandonAudioFocus() {
        val request = audioFocusRequest ?: return
        audioFocusRequest = null
        val manager = activity.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        manager.abandonAudioFocusRequest(request)
    }

    // ---------------------------------------------------------------------------------------
    // Event delivery
    // ---------------------------------------------------------------------------------------

    private fun emitError(code: Int, message: String) = emit(VoiceEvents.error(code, message))

    private fun emitEndOnce() {
        if (endEmitted) return
        endEmitted = true
        emit(VoiceEvents.end())
    }

    private fun emit(payload: String) {
        if (destroyed) return
        mainHandler.post {
            if (destroyed) return@post
            try {
                webView.evaluateJavascript(VoiceEvents.invocation(payload), null)
            } catch (e: RuntimeException) {
                android.util.Log.w(TAG, "voice: event delivery failed: ${e.message}")
            }
        }
    }

    private fun micGranted(): Boolean =
        ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        const val JS_NAME = "OmdroidVoice"

        /** The page was not granted the microphone. */
        const val ERROR_PERMISSION_DENIED = 1001

        /** No speech recognition service can run on this device. */
        const val ERROR_UNAVAILABLE = 1002

        /** Internal recogniser failure after the single allowed recreation. */
        const val ERROR_INTERNAL = 1003

        private const val TAG = "Phoshdroid"
        private const val IDLE_FLUSH_MS = 700L
        private const val SPEAK_DONE_GRACE_MS = 900L
        private const val RECREATE_DELAY_MS = 60L
    }
}
