package com.phoshdroid.app.agent

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.util.Log

/**
 * The Android side of the working tone: one short-lived [AudioTrack] on the media stream.
 *
 * The r20 brief asked for a `ToneGenerator`, but its tone table has no single tone in the
 * 600-700 Hz band and it cannot generate a frequency of its own (TONE_PROP_BEEP is 400+1200 Hz,
 * TONE_SUP_DIAL is 425 Hz, TONE_CDMA_ANSWER is 660+1000 Hz, a perfect fifth), so the pulse is
 * rendered here as [WorkingTone.pulseSamples]. The reason is written up in
 * docs/omarchy/r20-working-tone.md.
 *
 * `USAGE_MEDIA` keeps the pulse on the music stream: it follows the user's media volume, takes no
 * audio focus, and cannot leak into the voice-call or assistant usage streams. The track is
 * created on the first pulse, paused as soon as each pulse ends, and released when the tone stops
 * (or with the bridge in `shutdown`), so nothing outlives a working turn.
 */
internal class MediaWorkingToneOutput(
    private val handler: Handler,
) : WorkingToneOutput {
    private val samples = WorkingTone.pulseSamples()
    private var track: AudioTrack? = null

    private val pauseAfterPulse = Runnable { runCatching { track?.pause() } }

    override fun playPulse() {
        val audioTrack = ensureTrack() ?: return
        handler.removeCallbacks(pauseAfterPulse)
        try {
            // Restart from the top: the previous pulse's samples are discarded, this one is
            // buffered while the track is stopped, and playback starts once it is queued.
            audioTrack.stop()
            audioTrack.flush()
            audioTrack.write(samples, 0, samples.size)
            audioTrack.play()
        } catch (e: RuntimeException) {
            Log.w(TAG, "working tone: pulse failed: ${e.message}")
            releaseTrack()
            return
        }
        handler.postDelayed(pauseAfterPulse, WorkingTone.TONE_DURATION_MS + PAUSE_MARGIN_MS)
    }

    override fun stop() = releaseTrack()

    private fun ensureTrack(): AudioTrack? {
        track?.let { return it }
        val format =
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(WorkingTone.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
        val attributes =
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        val dataBytes = samples.size * Short.SIZE_BYTES
        val minimum =
            AudioTrack.getMinBufferSize(
                WorkingTone.SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        val created =
            try {
                AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setBufferSizeInBytes(maxOf(minimum, dataBytes) * 2)
                    .build()
            } catch (e: RuntimeException) {
                Log.w(TAG, "working tone: no audio track: ${e.message}")
                return null
            }
        if (created.state != AudioTrack.STATE_INITIALIZED) {
            Log.w(TAG, "working tone: audio track failed to initialise (state ${created.state})")
            created.release()
            return null
        }
        track = created
        return created
    }

    private fun releaseTrack() {
        handler.removeCallbacks(pauseAfterPulse)
        val current = track ?: return
        track = null
        runCatching { current.pause() }
        runCatching { current.flush() }
        runCatching { current.release() }
    }

    private companion object {
        const val TAG = "Phoshdroid"
        const val PAUSE_MARGIN_MS = 60L
    }
}
